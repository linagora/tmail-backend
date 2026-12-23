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

import java.util.{Set => JavaSet}

import com.google.common.collect.ImmutableSet
import com.linagora.tmail.team.TeamMailbox.TEAM_MAILBOX_ADMIN_LOCAL_PART
import com.linagora.tmail.team.TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE
import com.linagora.tmail.team.TeamMailboxRepositoryImpl.{LOGGER, BASIC_TEAM_MAILBOX_RIGHTS, TEAM_MAILBOX_EXTRA_SENDER_RIGHTS, TEAM_MAILBOX_MANAGER_RIGHTS, TEAM_MAILBOX_MEMBER_RIGHTS, TEAM_MAILBOX_MEMBER_RIGHTS_DELETE, TEAM_MAILBOX_QUERY, TEAM_MAILBOX_READER_RIGHTS, rightsOf}
import com.linagora.tmail.team.TeamMailboxUserEntityValidator.TEAM_MAILBOX
import com.linagora.tmail.team.TeamMemberRole.{ManagerRole, MemberRole, ReaderRole}
import jakarta.inject.Inject
import org.apache.james.UserEntityValidator
import org.apache.james.core.{Domain, Username}
import org.apache.james.mailbox.MailboxManager.{MailboxRenamedResult, RenameOption}
import org.apache.james.mailbox.exception.{MailboxExistsException, MailboxNotFoundException}
import org.apache.james.mailbox.model.MailboxACL.{EntryKey, NameType, Right}
import org.apache.james.mailbox.model.search.{MailboxQuery, PrefixedWildcard}
import org.apache.james.mailbox.model.{Mailbox, MailboxACL, MailboxPath}
import org.apache.james.mailbox.store.MailboxSessionMapperFactory
import org.apache.james.mailbox.{MailboxManager, MailboxSession, SubscriptionManager}
import org.apache.james.util.ReactorUtils
import org.reactivestreams.Publisher
import org.slf4j.{Logger, LoggerFactory}
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._
import scala.jdk.OptionConverters._

trait TeamMailboxRepository {

  def createTeamMailbox(teamMailbox: TeamMailbox): Publisher[Void]

  def deleteTeamMailbox(teamMailbox: TeamMailbox): Publisher[Void]

  // Within a domain: folders, messages, members and rights are kept. The quota and the JMAP identities are not handled here.
  def renameTeamMailbox(from: TeamMailbox, to: TeamMailbox): Publisher[Void]

  def listTeamMailboxes(domain: Domain): Publisher[TeamMailbox]

  def listTeamMailboxes(username: Username): Publisher[TeamMailbox]

  def listTeamMailboxes(): Publisher[TeamMailbox]

  def addMember(teamMailbox: TeamMailbox, addTeamMailboxMember: TeamMailboxMember): Publisher[Void]

  def removeMember(teamMailbox: TeamMailbox, removeUser: Username): Publisher[Void]

  /** The members with the role they were given, whatever the negative entries of the ACL. */
  def listMembers(teamMailbox: TeamMailbox): Publisher[TeamMailboxMember]

  /**
   * The users holding rights on the team mailbox folder that removing them would revoke, members or not, but its admin and
   * its own address: an extra sender holding only the Post right, which a removal keeps, is left out.
   */
  def listUsersWithRights(teamMailbox: TeamMailbox): Publisher[Username]

  /** The role left to the user once the rights of its negative entry are taken off. Empty when it is not a member. */
  def memberRole(teamMailbox: TeamMailbox, username: Username): Publisher[TeamMemberRole]

  def exists(teamMailbox: TeamMailbox): Publisher[Boolean]

}

object TeamMailboxRepositoryImpl {
  private val LOGGER: Logger = LoggerFactory.getLogger(classOf[TeamMailboxRepositoryImpl])

  val TEAM_MAILBOX_QUERY: MailboxQuery = MailboxQuery.builder
    .namespace(TEAM_MAILBOX_NAMESPACE)
    .matchesAllMailboxNames
    .build

  val BASIC_TEAM_MAILBOX_RIGHTS: java.util.Collection[Right] =
    ImmutableSet.of(Right.Lookup,
      Right.Post,
      Right.Read,
      Right.WriteSeenFlag,
      Right.DeleteMessages,
      Right.Insert,
      Right.Write,
      Right.CreateMailbox,
      Right.PerformExpunge)

  // The rights every role has on the team mailbox folders: a user having them on the team mailbox root folder is a member.
  // The other rights granted on that root folder are the Post right of the extra senders and of anyone (sub addressing).
  val TEAM_MAILBOX_READER_RIGHTS: MailboxACL.Rfc4314Rights =
    new MailboxACL.Rfc4314Rights(Right.Lookup, Right.Read)

  val TEAM_MAILBOX_EXTRA_SENDER_RIGHTS: MailboxACL.Rfc4314Rights =
    new MailboxACL.Rfc4314Rights(Right.Post)

  val TEAM_MAILBOX_MEMBER_RIGHTS: MailboxACL.Rfc4314Rights =
    new MailboxACL.Rfc4314Rights(BASIC_TEAM_MAILBOX_RIGHTS)

  val TEAM_MAILBOX_MANAGER_RIGHTS: MailboxACL.Rfc4314Rights = TEAM_MAILBOX_MEMBER_RIGHTS
    .union(new MailboxACL.Rfc4314Rights(Right.Administer))

  val TEAM_MAILBOX_MEMBER_RIGHTS_DELETE: MailboxACL.Rfc4314Rights =
    TEAM_MAILBOX_MANAGER_RIGHTS.union(new MailboxACL.Rfc4314Rights(Right.DeleteMailbox))

  // The rights of the positive entry of a user, less the ones of its negative entry
  def rightsOf(mailboxACL: MailboxACL, username: Username): MailboxACL.Rfc4314Rights =
    rightsOf(mailboxACL, username.asString)

  def rightsOf(mailboxACL: MailboxACL, name: String): MailboxACL.Rfc4314Rights =
    mailboxACL.getEntries.getOrDefault(EntryKey.createUserEntryKey(name), MailboxACL.NO_RIGHTS)
      .except(mailboxACL.getEntries.getOrDefault(EntryKey.createUserEntryKey(name, true), MailboxACL.NO_RIGHTS))

  // A bare name prefix also matches the folders of `teamX` when listing `team`
  def belongsTo(path: MailboxPath, teamMailbox: TeamMailbox): Boolean =
    path.getUser.equals(teamMailbox.owner) && TeamMailbox.from(path).contains(teamMailbox)
}

class TeamMailboxRepositoryImpl @Inject()(mailboxManager: MailboxManager,
                                          subscriptionManager: SubscriptionManager,
                                          mailboxSessionMapperFactory: MailboxSessionMapperFactory,
                                          teamMailboxCallbackSetJava: JavaSet[TeamMailboxCallback]) extends TeamMailboxRepository {
  private val teamMailboxCallbackSetScala: Set[TeamMailboxCallback] = teamMailboxCallbackSetJava.asScala.toSet

  private var teamMailboxEntityValidator: UserEntityValidator = new TeamMailboxUserEntityValidator(this)

  @Inject
  def setValidator(teamMailboxEntityValidator: UserEntityValidator): Unit =
    this.teamMailboxEntityValidator = teamMailboxEntityValidator

  override def createTeamMailbox(teamMailbox: TeamMailbox): Publisher[Void] = {
    val session: MailboxSession = createSession(teamMailbox)
    val username = Username.fromMailAddress(teamMailbox.asMailAddress)

    SMono.fromCallable(() => teamMailboxEntityValidator.canCreate(username, ImmutableSet.of(TEAM_MAILBOX)))
      .subscribeOn(ReactorUtils.BLOCKING_CALL_WRAPPER)
      .flatMap[Unit](maybeValidationFailure => maybeValidationFailure.toScala match {
        case Some(validationFailure) => SMono.error(TeamMailboxNameConflictException(validationFailure.errorMessage))
        case None => createDefaultMailboxReliably(teamMailbox, session)
      })
      .`then`(SFlux.fromIterable(teamMailboxCallbackSetScala)
        .flatMap(_.teamMailboxAdded(teamMailbox), ReactorUtils.DEFAULT_CONCURRENCY)
        .collectSeq()
        .`then`(SMono.empty))
  }

  private def createDefaultMailboxReliably(teamMailbox: TeamMailbox, session: MailboxSession) =
    SFlux.fromIterable(teamMailbox.defaultMailboxPaths)
      .flatMap(mailboxPath => createMailboxReliably(mailboxPath, teamMailbox, session), ReactorUtils.DEFAULT_CONCURRENCY)
      .`then`()

  private def createMailboxReliably(path: MailboxPath, teamMailbox: TeamMailbox, session: MailboxSession) =
    SMono(mailboxManager.createMailboxReactive(path, session))
      .onErrorResume {
        case _: MailboxExistsException => SMono.empty
        case e => SMono.error(e)
      }
      .`then`(SMono(mailboxManager.applyRightsCommandReactive(path, MailboxACL.command.key(EntryKey.createUserEntryKey(teamMailbox.admin, false)).rights(MailboxACL.FULL_RIGHTS).asAddition(), session)))
      .`then`(SMono(mailboxManager.applyRightsCommandReactive(path, MailboxACL.command.key(EntryKey.createUserEntryKey(teamMailbox.self, false)).rights(MailboxACL.FULL_RIGHTS).asAddition(), session)))

  override def deleteTeamMailbox(teamMailbox: TeamMailbox): Publisher[Void] =
    deleteTeamMailboxFoldersReliably(teamMailbox, createSession(teamMailbox))
      .`then`(SFlux.fromIterable(teamMailboxCallbackSetScala)
        .flatMap(_.teamMailboxRemoved(teamMailbox), ReactorUtils.DEFAULT_CONCURRENCY)
        .collectSeq()
        .`then`(SMono.empty))

  private def deleteTeamMailboxFoldersReliably(teamMailbox: TeamMailbox, session: MailboxSession) =
    listMailboxPaths(teamMailbox)
      .flatMap(mailboxPath => deleteReliably(mailboxPath, session), ReactorUtils.DEFAULT_CONCURRENCY)
      .`then`()

  private def deleteReliably(path: MailboxPath, session: MailboxSession) =
    SMono(mailboxManager.deleteMailboxReactive(path, session))
      .onErrorResume {
        case _: MailboxNotFoundException => SMono.empty
        case e => SMono.error(e)
      }

  // Not transactional: the folders are renamed first, as their ids are kept nothing is lost if a following step fails.
  override def renameTeamMailbox(from: TeamMailbox, to: TeamMailbox): Publisher[Void] = {
    val session = createSession(from)
    assertExists(from)
      .`then`(assertCanBeRenamedTo(to))
      .`then`(SMono.fromCallable(() => mailboxManager.renameMailbox(from.mailboxPath, to.mailboxPath, RenameOption.NONE, session).asScala.toSeq)
        .subscribeOn(ReactorUtils.BLOCKING_CALL_WRAPPER))
      .flatMap(renamedFolders => replaceSelfRights(from, to, renamedFolders, session)
        .`then`(moveSubscriptions(from, to, renamedFolders, session)))
      .`then`(moveRightsOnOtherMailboxes(from, to))
      .`then`(SFlux.fromIterable(teamMailboxCallbackSetScala)
        .flatMap(_.teamMailboxRenamed(from, to), ReactorUtils.DEFAULT_CONCURRENCY)
        .`then`())
      .`then`(SMono.empty)
  }

  private def assertExists(teamMailbox: TeamMailbox): SMono[Unit] =
    exists(teamMailbox)
      .filter(teamMailboxExists => teamMailboxExists)
      .switchIfEmpty(SMono.error(TeamMailboxNotFoundException(teamMailbox)))
      .`then`()

  private def assertCanBeRenamedTo(to: TeamMailbox): SMono[Unit] =
    exists(to)
      .flatMap {
        case true => SMono.error(TeamMailboxNameConflictException(s"'${to.asString()}' team-mailbox already exists"))
        case false => SMono.fromCallable(() => teamMailboxEntityValidator.canCreate(to.self, ImmutableSet.of(TEAM_MAILBOX)))
          .subscribeOn(ReactorUtils.BLOCKING_CALL_WRAPPER)
          .flatMap(maybeValidationFailure => maybeValidationFailure.toScala
            .fold(SMono.empty[Unit])(validationFailure => SMono.error(TeamMailboxNameConflictException(validationFailure.errorMessage))))
      }

  // The rights of the team address on its folders are named after it
  private def replaceSelfRights(from: TeamMailbox, to: TeamMailbox, renamedFolders: Seq[MailboxRenamedResult], session: MailboxSession): SMono[Unit] =
    SFlux.fromIterable(renamedFolders)
      .map(_.getDestinationPath)
      .concatMap(path => SMono(mailboxManager.applyRightsCommandReactive(path, MailboxACL.command.forUser(to.self).rights(MailboxACL.FULL_RIGHTS).asAddition(), session))
        .`then`(SMono(mailboxManager.applyRightsCommandReactive(path, MailboxACL.command.forUser(from.self).rights(MailboxACL.FULL_RIGHTS).asRemoval(), session))))
      .`then`()

  // Mailboxes of users or of other teams can be shared with the team address. The entries naming it follow the team mailbox:
  // left behind, they would grant their rights to the next holder of the old address.
  private def moveRightsOnOtherMailboxes(from: TeamMailbox, to: TeamMailbox): SMono[Unit] = {
    val mailboxMapper = mailboxSessionMapperFactory.getMailboxMapper(mailboxManager.createSystemSession(from.self))
    // Every right is looked up: a right without Lookup still grants access
    SFlux.fromIterable(Right.values().toSeq)
      .concatMap(right => SFlux(mailboxMapper.findNonPersonalMailboxes(from.self, right)))
      .concatWith(SFlux(mailboxMapper.findNonPersonalMailboxesDenyingRights(from.self)))
      .distinct(_.getMailboxId)
      .concatMap(mailbox => moveRights(from, to, mailbox))
      .`then`()
  }

  // The negative entry first: a right denied to the old address is never granted to the new one, even meanwhile.
  // The ACL already held these rights: they are restored under the new address, the rules on new grants (cross-domain
  // sharing) do not apply. By id, as the mailbox may be renamed meanwhile.
  private def moveRights(from: TeamMailbox, to: TeamMailbox, mailbox: Mailbox): SMono[Unit] =
    SMono.fromCallable(() => {
      val ownerSession = mailboxManager.createSystemSession(mailbox.getUser)
      Seq(true, false).foreach(negative => Option(mailbox.getACL.getEntries.get(EntryKey.createUserEntryKey(from.self, negative)))
        .foreach(rights => {
          mailboxManager.restoreRights(mailbox.getMailboxId,
            MailboxACL.command.key(EntryKey.createUserEntryKey(to.self, negative)).rights(rights).asAddition(), ownerSession)
          mailboxManager.applyRightsCommand(mailbox.getMailboxId,
            MailboxACL.command.key(EntryKey.createUserEntryKey(from.self, negative)).rights(rights).asRemoval(), ownerSession)
        }))
    }).subscribeOn(ReactorUtils.BLOCKING_CALL_WRAPPER)
      .onErrorResume {
        // Deleted meanwhile
        case _: MailboxNotFoundException => SMono.empty
        // The folders are already renamed: failing would skip the other mailboxes and the steps of the renaming that follow
        case e =>
          LOGGER.error("Failed to move the rights of {} on the mailbox {} to {}: they are left to the holder of the former address",
            from.asString(), mailbox.getMailboxId.serialize(), to.asString(), e)
          SMono.empty
      }

  // Members, extra senders and extra ACL users keep their subscriptions, under the new name
  private def moveSubscriptions(from: TeamMailbox, to: TeamMailbox, renamedFolders: Seq[MailboxRenamedResult], session: MailboxSession): SMono[Unit] = {
    val newPathByOldPath: Map[MailboxPath, MailboxPath] = renamedFolders.map(folder => folder.getOriginPath -> folder.getDestinationPath).toMap
    val systemUsers = Set(to.owner, to.admin, from.self, to.self)
    SFlux.fromIterable(newPathByOldPath.values)
      .flatMap(path => SMono(mailboxManager.listRightsReactive(path, session)), ReactorUtils.DEFAULT_CONCURRENCY)
      .flatMapIterable(_.getEntries.keySet().asScala)
      .filter(entryKey => !entryKey.isNegative && NameType.user.equals(entryKey.getNameType))
      .map(entryKey => Username.of(entryKey.getName))
      .filter(user => !systemUsers.contains(user))
      .distinct()
      .flatMap(user => moveSubscriptions(mailboxManager.createSystemSession(user), newPathByOldPath), ReactorUtils.DEFAULT_CONCURRENCY)
      .`then`()
  }

  private def moveSubscriptions(userSession: MailboxSession, newPathByOldPath: Map[MailboxPath, MailboxPath]): SMono[Unit] =
    SFlux(subscriptionManager.subscriptionsReactive(userSession))
      .filter(newPathByOldPath.contains)
      .concatMap(oldPath => subscribeForMember(newPathByOldPath(oldPath), userSession)
        .`then`(unSubscribeForMember(oldPath, userSession)))
      .`then`()

  private def createSession(teamMailbox: TeamMailbox): MailboxSession =
    mailboxManager.createSystemSession(teamMailbox.owner)

  override def listTeamMailboxes(domain: Domain): Publisher[TeamMailbox] = {
    val session = mailboxManager.createSystemSession(Username.fromLocalPartWithDomain(TEAM_MAILBOX_ADMIN_LOCAL_PART, domain))
    SFlux.fromPublisher(mailboxManager.search(TEAM_MAILBOX_QUERY, session))
      .flatMapIterable(mailboxMetaData => TeamMailbox.from(mailboxMetaData.getPath))
      .distinct()
  }

  override def listTeamMailboxes(username: Username): Publisher[TeamMailbox] = {
    val userKey = EntryKey.createUserEntryKey(username)
    SFlux.fromPublisher(mailboxManager.search(TEAM_MAILBOX_QUERY, mailboxManager.createSystemSession(username)))
      .flatMapIterable(mailboxMetaData => TeamMailbox.from(mailboxMetaData.getPath))
      .distinct()
      .filterWhen(teamMailbox => SMono.fromPublisher(mailboxManager.listRightsReactive(teamMailbox.mailboxPath, createSession(teamMailbox)))
        .map(acl => Option(acl.getEntries.get(userKey))
          .exists(isMember))
        // A folder left behind by a deleted team mailbox (eg: member added while deleting it) is not a membership
        .onErrorResume {
          case _: MailboxNotFoundException => SMono.just(false)
          case e => SMono.error(e)
        })
  }

  // One folder at a time, the deepest first, the root last: membership is read on the root, so until an addition
  // completes the user is not a member with that role yet, and adding it again finishes the job.
  override def addMember(teamMailbox: TeamMailbox, teamMailboxMember: TeamMailboxMember): Publisher[Void] = {
    val session = createSession(teamMailbox)
    val memberSession = mailboxManager.createSystemSession(teamMailboxMember.username)
    SMono.fromPublisher(exists(teamMailbox))
      .filter(teamMailboxExist => teamMailboxExist)
      .switchIfEmpty(SMono.error(TeamMailboxNotFoundException(teamMailbox)))
      .flatMapMany(_ => listMailboxPaths(teamMailbox)
        .collectSeq()
        .flatMapIterable(mailboxPaths => deepestFirst(mailboxPaths, session.getPathDelimiter)))
      .concatMap(mailboxPath => addRightForMember(teamMailbox, mailboxPath, teamMailboxMember.username, session, teamMailboxMember.role)
        .`then`(subscribeForMember(mailboxPath, memberSession)))
      .thenMany(SMono.empty)
  }

  // The folders of a team are the folders of the team mailbox tree named after it. Listing what the team address can see
  // would also return the folders of other teams shared with that address, and act on them.
  private def listMailboxPaths(teamMailbox: TeamMailbox): SFlux[MailboxPath] = {
    val session = createSession(teamMailbox)
    SFlux(mailboxSessionMapperFactory.getMailboxMapper(session)
      .findMailboxWithPathLike(MailboxQuery.builder
        .namespace(TEAM_MAILBOX_NAMESPACE)
        .user(teamMailbox.owner)
        .expression(new PrefixedWildcard(teamMailbox.mailboxName.asString()))
        .build
        .asUserBound))
      .map(_.generateAssociatedPath())
      .filter(path => TeamMailboxRepositoryImpl.belongsTo(path, teamMailbox))
  }

  private def addRightForMember(teamMailbox: TeamMailbox, path: MailboxPath, user: Username, session: MailboxSession, teamMailboxRole: TeamMemberRole): SMono[Unit] =
    SMono(mailboxManager.applyRightsCommandReactive(path,
      MailboxACL.command
        .forUser(user)
        .rights(rightsToAdd(teamMailbox, path, teamMailboxRole))
        .asReplacement(),
      session))
      .`then`()

  // Members and managers may delete the folders of the team, but the ones every team mailbox has. Granted here rather than
  // left to PropagateDeleteRightTeamMailboxListener: the root, which tells the membership it reads, is granted last.
  private def rightsToAdd(teamMailbox: TeamMailbox, path: MailboxPath, teamMailboxRole: TeamMemberRole): MailboxACL.Rfc4314Rights = {
    val deleteMailbox = if (teamMailbox.defaultMailboxPaths.contains(path)) {
      MailboxACL.NO_RIGHTS
    } else {
      new MailboxACL.Rfc4314Rights(Right.DeleteMailbox)
    }
    teamMailboxRole.value match {
      case MemberRole => TEAM_MAILBOX_MEMBER_RIGHTS.union(deleteMailbox)
      case ManagerRole => TEAM_MAILBOX_MANAGER_RIGHTS.union(deleteMailbox)
      case ReaderRole => TEAM_MAILBOX_READER_RIGHTS
    }
  }

  private def subscribeForMember(path: MailboxPath, memberSession: MailboxSession): SMono[Unit] =
    SMono(subscriptionManager.subscribeReactive(path, memberSession)).`then`()

  private def removeRightForMember(path: MailboxPath, user: Username, rights: MailboxACL.Rfc4314Rights, session: MailboxSession): SMono[Unit] =
    SMono(mailboxManager.applyRightsCommandReactive(
      path,
      MailboxACL.command
        .forUser(user)
        .rights(rights)
        .asRemoval(),
      session))
      .`then`()

  private def unSubscribeForMember(path: MailboxPath, memberSession: MailboxSession): SMono[Unit] =
    SMono(subscriptionManager.unsubscribeReactive(path, memberSession)).`then`()

  // Every folder is visited, member or not: rights left on sub folders by a removal that failed half way, once the root
  // rights were gone, are revoked by the next one. On the root folder an extra sender keeps its Post right, its other
  // rights are revoked: the root folder is left as is when it holds no other.
  // One folder at a time, the deepest first, the root last: until a removal completes the user is still a member, and
  // removing it again finishes the job.
  override def removeMember(teamMailbox: TeamMailbox, user: Username): Publisher[Void] = {
    val session = createSession(teamMailbox)
    val memberSession = mailboxManager.createSystemSession(user)
    SMono.fromPublisher(exists(teamMailbox))
      .filter(mailboxExists => mailboxExists)
      .switchIfEmpty(SMono.error(TeamMailboxNotFoundException(teamMailbox)))
      .flatMapMany(_ => listMailboxPaths(teamMailbox)
        .collectSeq()
        .flatMapIterable(mailboxPaths => deepestFirst(mailboxPaths, session.getPathDelimiter)))
      .concatMap(mailboxPath => rightsToRevoke(teamMailbox, mailboxPath, user)
        .flatMap(rights => removeRightForMember(mailboxPath, user, rights, session)
          .`then`(unSubscribeForMember(mailboxPath, memberSession))))
      .thenMany(SMono.empty)
  }

  // The root entry is read when the root folder is reached, last: what an extra sender keeps there follows its rights at
  // that time, not before the other folders were visited. Empty to leave the root folder as is.
  private def rightsToRevoke(teamMailbox: TeamMailbox, mailboxPath: MailboxPath, user: Username): SMono[MailboxACL.Rfc4314Rights] =
    if (mailboxPath.equals(teamMailbox.mailboxPath)) {
      rightsToRevokeOnRoot(teamMailbox, user).filter(rights => !rights.isEmpty)
    } else {
      SMono.just(TEAM_MAILBOX_MEMBER_RIGHTS_DELETE)
    }

  private def deepestFirst(mailboxPaths: Seq[MailboxPath], delimiter: Char): Seq[MailboxPath] =
    mailboxPaths.sortBy(mailboxPath => (-mailboxPath.getName.count(_ == delimiter), mailboxPath.getName))

  override def listTeamMailboxes(): SFlux[TeamMailbox] = {
    val session = mailboxManager.createSystemSession(Username.of("team-mailboxes"))
    SFlux.fromIterable(mailboxManager.list(session)
      .asScala
      .flatMap(TeamMailbox.from)
      .distinct
      .toSeq)
  }

  override def listMembers(teamMailbox: TeamMailbox): Publisher[TeamMailboxMember] = {
    val session: MailboxSession = createSession(teamMailbox)
    SMono.fromPublisher(exists(teamMailbox))
      .filter(b => b)
      .switchIfEmpty(SMono.error(TeamMailboxNotFoundException(teamMailbox)))
      .flatMap(_ => SMono(mailboxManager.listRightsReactive(teamMailbox.mailboxPath, session)))
      .flatMapIterable(mailboxACL => mailboxACL.getEntries.asScala)
      .filter(entryKeyAndRights => NameType.user.equals(entryKeyAndRights._1.getNameType) && !entryKeyAndRights._1.isNegative)
      .map(entryKeyAndRights => Username.of(entryKeyAndRights._1.getName) -> entryKeyAndRights._2)
      .distinct(usernameAndRights => usernameAndRights._1)
      .filter(usernameAndRights => !usernameAndRights._1.equals(teamMailbox.admin))
      .filter(usernameAndRights => !usernameAndRights._1.equals(teamMailbox.self))
      .filter(usernameAndRights => isMember(usernameAndRights._2))
      .map(usernameAndRights => TeamMailboxMember(username = usernameAndRights._1, role = getTeamMemberRole(usernameAndRights._2)))
  }

  // A manager deprived of the Lookup or Read right is no member any more, but still holds its other rights. An extra sender
  // is listed when it holds rights besides Post.
  override def listUsersWithRights(teamMailbox: TeamMailbox): Publisher[Username] = {
    val session: MailboxSession = createSession(teamMailbox)
    SMono.fromPublisher(exists(teamMailbox))
      .filter(b => b)
      .switchIfEmpty(SMono.error(TeamMailboxNotFoundException(teamMailbox)))
      .flatMap(_ => SMono(mailboxManager.listRightsReactive(teamMailbox.mailboxPath, session)))
      .flatMapIterable(mailboxACL => mailboxACL.getEntries.asScala)
      .filter(entryKeyAndRights => NameType.user.equals(entryKeyAndRights._1.getNameType) && !entryKeyAndRights._1.isNegative)
      .filter(entryKeyAndRights => !entryKeyAndRights._2.except(rightsKeptOnRoot(entryKeyAndRights._2)).isEmpty)
      .map(entryKeyAndRights => Username.of(entryKeyAndRights._1.getName))
      .filter(username => !username.equals(teamMailbox.admin) && !username.equals(teamMailbox.self))
  }

  override def memberRole(teamMailbox: TeamMailbox, username: Username): Publisher[TeamMemberRole] =
    rootACL(teamMailbox)
      .filter(_ => !username.equals(teamMailbox.admin) && !username.equals(teamMailbox.self))
      .map(mailboxACL => rightsOf(mailboxACL, username))
      .filter(isMember)
      .map(getTeamMemberRole)

  // Empty when the team mailbox was deleted meanwhile
  private def rootACL(teamMailbox: TeamMailbox): SMono[MailboxACL] =
    SMono(mailboxManager.listRightsReactive(teamMailbox.mailboxPath, createSession(teamMailbox)))
      .onErrorResume {
        case _: MailboxNotFoundException => SMono.empty
        case e => SMono.error(e)
      }

  private def isMember(rights: MailboxACL.Rfc4314Rights): Boolean =
    rights.list().containsAll(TEAM_MAILBOX_READER_RIGHTS.list())

  private def getTeamMemberRole(rights: MailboxACL.Rfc4314Rights): TeamMemberRole =
    if (rights.contains(Right.Administer)) {
      TeamMemberRole(ManagerRole)
    } else if (rights.list().containsAll(BASIC_TEAM_MAILBOX_RIGHTS)) {
      TeamMemberRole(MemberRole)
    } else {
      TeamMemberRole(ReaderRole)
    }

  // A user holding the Post right on the team mailbox folder without being a member, and no other right than Lookup or
  // Read, is an extra sender: removing it keeps that Post right. A member deprived of the Lookup or Read right still holds
  // the other rights of its role, the Post right among them: removing it revokes them all.
  private def rightsKeptOnRoot(rights: MailboxACL.Rfc4314Rights): MailboxACL.Rfc4314Rights =
    if (!isMember(rights) && rights.except(TEAM_MAILBOX_READER_RIGHTS).equals(TEAM_MAILBOX_EXTRA_SENDER_RIGHTS)) {
      TEAM_MAILBOX_EXTRA_SENDER_RIGHTS
    } else {
      MailboxACL.NO_RIGHTS
    }

  // Reads the positive entry of the user only: its rights are revoked whatever its negative entry. Empty when the root
  // folder is to be left as is.
  private def rightsToRevokeOnRoot(teamMailbox: TeamMailbox, user: Username): SMono[MailboxACL.Rfc4314Rights] =
    rootACL(teamMailbox)
      .map(mailboxACL => Option(mailboxACL.getEntries.get(EntryKey.createUserEntryKey(user)))
        .filter(rights => !rights.except(rightsKeptOnRoot(rights)).isEmpty)
        .map(rights => TEAM_MAILBOX_MEMBER_RIGHTS_DELETE.except(rightsKeptOnRoot(rights)))
        .getOrElse(MailboxACL.NO_RIGHTS))
      .defaultIfEmpty(MailboxACL.NO_RIGHTS)

  def exists(teamMailbox: TeamMailbox): SMono[Boolean] =
    SMono.fromPublisher(mailboxManager.mailboxExists(teamMailbox.mailboxPath, createSession(teamMailbox)))
      .map(b => b)
}
