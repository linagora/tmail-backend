/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package com.linagora.tmail.team

import java.util

import jakarta.inject.Inject
import org.apache.james.core.Username
import org.apache.james.events.EventBus
import org.apache.james.mailbox.MailboxSession
import org.apache.james.mailbox.acl.MailboxACLResolver
import org.apache.james.mailbox.events.MailboxIdRegistrationKey
import org.apache.james.mailbox.exception.{DifferentDomainException, InsufficientRightsException, MailboxNotFoundException}
import org.apache.james.mailbox.model.MailboxACL.{ACLCommand, EntryKey, NameType, Rfc4314Rights, Right}
import org.apache.james.mailbox.model.{Mailbox, MailboxACL, MailboxId, MailboxPath}
import org.apache.james.mailbox.store.event.EventFactory
import org.apache.james.mailbox.store.{ImplicitRightsProviderAggregate, MailboxSessionMapperFactory, StoreRightManager}
import reactor.core.publisher.Mono
import reactor.core.scala.publisher.SMono

import scala.jdk.CollectionConverters._

/**
 * The mail reception entries of a team mailbox INBOX (see [[TeamMailboxMailReception]]) are an administrator setting, written
 * by the webadmin with the team mailbox owner session. Managers hold the Administer right on INBOX: their ACL writes must
 * not change these entries.
 *
 * The check is done upon writing rather than by reverting afterward: a revert, done from the event of an earlier write,
 * could not tell the order of concurrent writes and would restore a stale state.
 *
 *  - A command on a mail reception entry, from any other session than the owner's, is refused.
 *  - A whole ACL set by any other session than the owner's is checked as a whole, as StoreRightManager does, then written
 *    entry by entry, leaving the mail reception entries in place.
 *
 * The folders every team mailbox has, INBOX among them, are not deleted nor renamed but by the owner: the DeleteMailbox
 * right is never granted on them to the members. Any other session than the owner's cannot grant it there either: a
 * manager granting it to themselves could move the INBOX away, then create a new one without the mail reception entries.
 */
object TMailStoreRightManager {
  // As StoreRightManager reads it
  private val CROSS_DOMAIN_ACCESS_ALLOWED: Boolean = System.getProperty("james.rights.crossdomain.allow", "false").toBoolean
}

class TMailStoreRightManager @Inject()(mailboxSessionMapperFactory: MailboxSessionMapperFactory,
                                       aclResolver: MailboxACLResolver,
                                       eventBus: EventBus,
                                       rightsProviders: ImplicitRightsProviderAggregate)
  extends StoreRightManager(mailboxSessionMapperFactory, aclResolver, eventBus, rightsProviders) {

  def this(mailboxSessionMapperFactory: MailboxSessionMapperFactory, aclResolver: MailboxACLResolver, eventBus: EventBus) =
    this(mailboxSessionMapperFactory, aclResolver, eventBus, ImplicitRightsProviderAggregate.withDefaults(aclResolver))

  override def applyRightsCommandReactive(mailboxPath: MailboxPath, command: ACLCommand, session: MailboxSession): Mono[Void] =
    if (isReceptionPolicyChangeByAnotherUser(mailboxPath, command.getEntryKey, session)) {
      Mono.error(mailReceptionPolicyChangeRefused(mailboxPath))
    } else if (isDefaultFolderWrittenByAnotherUser(mailboxPath, session) && mayGrantDeleteMailbox(command)) {
      SMono(mailboxSessionMapperFactory.getMailboxMapper(session).findMailboxByPath(mailboxPath))
        .flatMap(mailbox => if (grantsDeleteMailbox(command, mailbox.getACL)) {
          SMono.error(deleteMailboxGrantRefused(mailboxPath))
        } else {
          SMono.empty
        })
        .`then`(SMono(super.applyRightsCommandReactive(mailboxPath, command, session)))
        .asJava()
    } else {
      super.applyRightsCommandReactive(mailboxPath, command, session)
    }

  override def restoreRights(mailboxId: MailboxId, command: ACLCommand, session: MailboxSession): Unit = {
    // The DeleteMailbox right is not checked: the restored rights are the ones the entry held before, granted by the owner
    val mailboxPath: Option[MailboxPath] = SMono(mailboxSessionMapperFactory.getMailboxMapper(session).findMailboxById(mailboxId))
      .blockOption()
      .map(_.generateAssociatedPath())
    mailboxPath match {
      case Some(path) if isReceptionPolicyChangeByAnotherUser(path, command.getEntryKey, session) =>
        throw mailReceptionPolicyChangeRefused(path)
      case _ => super.restoreRights(mailboxId, command, session)
    }
  }

  override def setRights(mailboxPath: MailboxPath, mailboxACL: MailboxACL, session: MailboxSession): Unit = {
    assertNoDeleteMailboxGrantOnDefaultFolder(mailboxPath, mailboxACL, session)
    protectedReceptionKeys(mailboxPath, session) match {
      case Some(receptionKeys) => setRightsKeepingReceptionEntries(mailboxPath, mailboxACL, receptionKeys, session)
      case None => super.setRights(mailboxPath, mailboxACL, session)
    }
  }

  // Checked against the stored ACL: an entry already holding DeleteMailbox, granted by the owner, may be written back.
  private def assertNoDeleteMailboxGrantOnDefaultFolder(mailboxPath: MailboxPath, requestedACL: MailboxACL, session: MailboxSession): Unit =
    if (isDefaultFolderWrittenByAnotherUser(mailboxPath, session)) {
      SMono(mailboxSessionMapperFactory.getMailboxMapper(session).findMailboxByPath(mailboxPath)).blockOption()
        .filter(mailbox => requestedACL.getEntries.asScala.exists { case (key, rights) => grantsDeleteMailbox(key, rights, mailbox.getACL) })
        .foreach(_ => throw deleteMailboxGrantRefused(mailboxPath))
    }

  // Writing back the whole ACL would also write back the mail reception entries as read beforehand, undoing a concurrent
  // change of the administrator. The other entries are written one by one instead, as commands applied atomically by the
  // mappers: the mail reception entries are never written.
  //
  // The whole request is checked before the first write, as StoreRightManager does for a whole ACL: a refused request writes
  // nothing. The commands are then written without checking again the rights of the writer, that the request may change.
  private def setRightsKeepingReceptionEntries(mailboxPath: MailboxPath, requestedACL: MailboxACL, receptionKeys: Set[EntryKey], session: MailboxSession): Unit = {
    val mapper = mailboxSessionMapperFactory.getMailboxMapper(session)
    val mailbox: Mailbox = SMono(mapper.findMailboxByPath(mailboxPath)).blockOption()
      .getOrElse(throw new MailboxNotFoundException(mailboxPath))
    assertCanAdminister(mailbox, session)
    // The entry keys are names chosen by the writer: they are looked up in Java maps, whose buckets are ordered
    val requested = new util.HashMap[EntryKey, Rfc4314Rights](requestedACL.getEntries)
    receptionKeys.foreach(requested.remove)
    val stored = new util.HashMap[EntryKey, Rfc4314Rights](mailbox.getACL.getEntries)
    assertGrantsAllowed(mailboxPath.getUser, requested, stored)

    val current = new util.HashMap[EntryKey, Rfc4314Rights](stored)
    receptionKeys.foreach(current.remove)
    val updates = requested.asScala.iterator
      .filter { case (key, rights) => !rights.equals(current.get(key)) }
      .map { case (key, rights) => MailboxACL.command().key(key).rights(rights).asReplacement() }
      .toList
    val removals = current.keySet.asScala.iterator
      .filter(key => !requested.containsKey(key))
      .map(key => MailboxACL.command().key(key).noRights().asReplacement())
      .toList
    // Read again for each command, as StoreRightManager does: the ACL diff of the event is computed from it
    (updates ++ removals).foreach(command => SMono(mapper.findMailboxById(mailbox.getMailboxId))
      .flatMap(currentMailbox => SMono(mapper.updateACL(currentMailbox, command))
        .flatMap(aclDiff => SMono(eventBus.dispatch(EventFactory.aclUpdated()
            .randomEventId()
            .mailboxSession(session)
            .mailbox(currentMailbox)
            .aclDiff(aclDiff)
            .build(),
          new MailboxIdRegistrationKey(currentMailbox.getMailboxId)))))
      .block())
  }

  // As StoreRightManager does before setting an ACL, from the effective rights of the writer
  private def assertCanAdminister(mailbox: Mailbox, session: MailboxSession): Unit = {
    val rights: Rfc4314Rights = myRights(mailbox, session)
    if (rights.isEmpty) {
      throw new MailboxNotFoundException(mailbox.getMailboxId)
    }
    if (!rights.contains(Right.Administer)) {
      throw new InsufficientRightsException("Setting ACL is only permitted to the owner and admins of the mailbox")
    }
  }

  // The rules of StoreRightManager on the rights an ACL write grants over the stored ACL: a user of the domain of the
  // mailbox owner only, and only Post to anyone and authenticated.
  private def assertGrantsAllowed(owner: Username, requested: util.Map[EntryKey, Rfc4314Rights], stored: util.Map[EntryKey, Rfc4314Rights]): Unit =
    if (!TMailStoreRightManager.CROSS_DOMAIN_ACCESS_ALLOWED) {
      val grants: List[(EntryKey, Rfc4314Rights)] = requested.asScala.iterator
        .map { case (key, rights) => key -> rights.except(stored.getOrDefault(key, MailboxACL.NO_RIGHTS)) }
        .filter { case (_, rights) => !rights.isEmpty }
        .toList
      if (grants.map(_._1).exists(key => !key.getNameType.equals(NameType.special) && !Username.of(key.getName).getDomainPart.equals(owner.getDomainPart))) {
        throw new DifferentDomainException()
      }
      if (grants.exists { case (key, rights) => isAnyoneOrAuthenticated(key) && rights.list().asScala.exists(right => right != Right.Post) }) {
        throw new DifferentDomainException()
      }
    }

  private def isAnyoneOrAuthenticated(key: EntryKey): Boolean =
    !key.isNegative && key.getNameType.equals(NameType.special) && !key.getName.equals(MailboxACL.SpecialName.owner.name())

  private def isReceptionPolicyChangeByAnotherUser(mailboxPath: MailboxPath, key: EntryKey, session: MailboxSession): Boolean =
    protectedReceptionKeys(mailboxPath, session).exists(_.contains(key))

  // The mail reception keys of the mailbox when it is the INBOX of a team mailbox written by another session than the owner's
  private def protectedReceptionKeys(mailboxPath: MailboxPath, session: MailboxSession): Option[Set[EntryKey]] =
    TeamMailbox.from(mailboxPath)
      .filter(teamMailbox => teamMailbox.inboxPath.equals(mailboxPath))
      .filter(_ => !mailboxPath.belongsTo(session))
      .map(TeamMailboxMailReception.receptionKeys)

  private def isDefaultFolderWrittenByAnotherUser(mailboxPath: MailboxPath, session: MailboxSession): Boolean =
    !mailboxPath.belongsTo(session) && TeamMailbox.from(mailboxPath).exists(_.defaultMailboxPaths.contains(mailboxPath))

  private def mayGrantDeleteMailbox(command: ACLCommand): Boolean =
    command.getEditMode != MailboxACL.EditMode.REMOVE && command.getRights.contains(Right.DeleteMailbox)

  private def grantsDeleteMailbox(command: ACLCommand, storedACL: MailboxACL): Boolean =
    mayGrantDeleteMailbox(command) && grantsDeleteMailbox(command.getEntryKey, command.getRights, storedACL)

  // A negative entry denies the right rather than granting it
  private def grantsDeleteMailbox(key: EntryKey, rights: Rfc4314Rights, storedACL: MailboxACL): Boolean =
    !key.isNegative && rights.contains(Right.DeleteMailbox) &&
      !Option(storedACL.getEntries.get(key)).exists(_.contains(Right.DeleteMailbox))

  private def deleteMailboxGrantRefused(mailboxPath: MailboxPath): InsufficientRightsException =
    new InsufficientRightsException(s"Only the administrator can grant the right to delete or rename ${mailboxPath.asString()}")

  private def mailReceptionPolicyChangeRefused(mailboxPath: MailboxPath): InsufficientRightsException =
    new InsufficientRightsException(s"Only the administrator can change the mail reception policy of ${mailboxPath.asString()}")
}
