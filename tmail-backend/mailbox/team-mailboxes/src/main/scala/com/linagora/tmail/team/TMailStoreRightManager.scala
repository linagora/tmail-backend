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

import jakarta.inject.Inject
import org.apache.james.events.EventBus
import org.apache.james.mailbox.MailboxSession
import org.apache.james.mailbox.acl.MailboxACLResolver
import org.apache.james.mailbox.exception.{InsufficientRightsException, MailboxNotFoundException}
import org.apache.james.mailbox.model.MailboxACL.{ACLCommand, EntryKey, Rfc4314Rights, Right}
import org.apache.james.mailbox.model.{MailboxACL, MailboxId, MailboxPath}
import org.apache.james.mailbox.store.{MailboxSessionMapperFactory, StoreRightManager}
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
 *  - A whole ACL set by any other session than the owner's is applied entry by entry, leaving the mail reception entries
 *    in place.
 */
class TMailStoreRightManager @Inject()(mailboxSessionMapperFactory: MailboxSessionMapperFactory,
                                       aclResolver: MailboxACLResolver,
                                       eventBus: EventBus) extends StoreRightManager(mailboxSessionMapperFactory, aclResolver, eventBus) {

  override def applyRightsCommandReactive(mailboxPath: MailboxPath, command: ACLCommand, session: MailboxSession): Mono[Void] =
    if (isReceptionPolicyChangeByAnotherUser(mailboxPath, command.getEntryKey, session)) {
      Mono.error(mailReceptionPolicyChangeRefused(mailboxPath))
    } else {
      super.applyRightsCommandReactive(mailboxPath, command, session)
    }

  override def restoreRights(mailboxId: MailboxId, command: ACLCommand, session: MailboxSession): Unit = {
    val mailboxPath: Option[MailboxPath] = SMono(mailboxSessionMapperFactory.getMailboxMapper(session).findMailboxById(mailboxId))
      .blockOption()
      .map(_.generateAssociatedPath())
    mailboxPath match {
      case Some(path) if isReceptionPolicyChangeByAnotherUser(path, command.getEntryKey, session) =>
        throw mailReceptionPolicyChangeRefused(path)
      case _ => super.restoreRights(mailboxId, command, session)
    }
  }

  override def setRights(mailboxPath: MailboxPath, mailboxACL: MailboxACL, session: MailboxSession): Unit =
    protectedReceptionKeys(mailboxPath, session) match {
      case Some(receptionKeys) => setRightsKeepingReceptionEntries(mailboxPath, mailboxACL, receptionKeys, session)
      case None => super.setRights(mailboxPath, mailboxACL, session)
    }

  // Writing back the whole ACL would also write back the mail reception entries as read beforehand, undoing a concurrent
  // change of the administrator. The other entries are written one by one instead, as commands applied atomically by the
  // mappers: the mail reception entries are never written.
  private def setRightsKeepingReceptionEntries(mailboxPath: MailboxPath, requestedACL: MailboxACL, receptionKeys: Set[EntryKey], session: MailboxSession): Unit = {
    assertCanAdminister(mailboxPath, session)
    val requested = requestedACL.getEntries.asScala.view.filterKeys(key => !receptionKeys.contains(key)).toMap
    val current = listRights(mailboxPath, session).getEntries.asScala.view.filterKeys(key => !receptionKeys.contains(key)).toMap
    val updates = requested
      .filter { case (key, rights) => !current.get(key).contains(rights) }
      .map { case (key, rights) => MailboxACL.command().key(key).rights(rights).asReplacement() }
    val removals = current.keySet.diff(requested.keySet)
      .map(key => MailboxACL.command().key(key).noRights().asReplacement())
    // The entry of the writer goes last: once it loses the Administer right, it could not write the other entries
    val (ownEntryCommands, otherCommands) = (updates ++ removals).toSeq
      .partition(command => command.getEntryKey.equals(EntryKey.createUserEntryKey(session.getUser)))
    (otherCommands ++ ownEntryCommands).foreach(command => super.applyRightsCommand(mailboxPath, command, session))
  }

  // As StoreRightManager does before setting an ACL, even when no entry changes
  private def assertCanAdminister(mailboxPath: MailboxPath, session: MailboxSession): Unit = {
    val rights: Rfc4314Rights = myRights(mailboxPath, session)
    if (rights.isEmpty) {
      throw new MailboxNotFoundException(mailboxPath)
    }
    if (!rights.contains(Right.Administer)) {
      throw new InsufficientRightsException("Setting ACL is only permitted to the owner and admins of the mailbox")
    }
  }

  private def isReceptionPolicyChangeByAnotherUser(mailboxPath: MailboxPath, key: EntryKey, session: MailboxSession): Boolean =
    protectedReceptionKeys(mailboxPath, session).exists(_.contains(key))

  // The mail reception keys of the mailbox when it is the INBOX of a team mailbox written by another session than the owner's
  private def protectedReceptionKeys(mailboxPath: MailboxPath, session: MailboxSession): Option[Set[EntryKey]] =
    TeamMailbox.from(mailboxPath)
      .filter(teamMailbox => teamMailbox.inboxPath.equals(mailboxPath))
      .filter(_ => !mailboxPath.belongsTo(session))
      .map(TeamMailboxMailReception.receptionKeys)

  private def mailReceptionPolicyChangeRefused(mailboxPath: MailboxPath): InsufficientRightsException =
    new InsufficientRightsException(s"Only the administrator can change the mail reception policy of ${mailboxPath.asString()}")
}
