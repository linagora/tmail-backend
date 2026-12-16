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

import com.linagora.tmail.team.TMailStoreRightManagerTest._
import com.linagora.tmail.team.TeamMailboxNameLiterals.given
import eu.timepit.refined.auto._
import org.apache.james.core.{Domain, Username}
import org.apache.james.mailbox.MailboxSession
import org.apache.james.mailbox.acl.UnionMailboxACLResolver
import org.apache.james.mailbox.exception.{DifferentDomainException, InsufficientRightsException}
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources
import org.apache.james.mailbox.model.MailboxACL.{EntryKey, Rfc4314Rights, Right}
import org.apache.james.mailbox.model.{Mailbox, MailboxACL, MailboxPath}
import org.apache.james.mailbox.store.StoreSubscriptionManager
import org.assertj.core.api.Assertions.{assertThat, assertThatThrownBy}
import org.junit.jupiter.api.{BeforeEach, Test}
import reactor.core.scala.publisher.SMono

import scala.jdk.CollectionConverters._

object TMailStoreRightManagerTest {
  val DOMAIN: Domain = Domain.of("linagora.com")
  val MARKETING: TeamMailbox = TeamMailbox(DOMAIN, TeamMailboxName("marketing"))
  val BOB: Username = Username.of("bob@linagora.com")
  val EXTRA_USER: Username = Username.of("extra@linagora.com")
  val OTHER_DOMAIN_USER: Username = Username.of("alice@other.org")
}

class TMailStoreRightManagerTest {
  var mailboxManager: InMemoryMailboxManager = _
  var teamMailboxRepository: TeamMailboxRepositoryImpl = _
  var mailReception: TeamMailboxMailReception = _
  var testee: TMailStoreRightManager = _
  var bobSession: MailboxSession = _

  @BeforeEach
  def setUp(): Unit = {
    val resources: InMemoryIntegrationResources = InMemoryIntegrationResources.defaultResources()
    mailboxManager = resources.getMailboxManager
    val mapperFactory = mailboxManager.getMapperFactory
    teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager,
      new StoreSubscriptionManager(mapperFactory, mapperFactory, resources.getEventBus),
      mapperFactory,
      TeamMailboxCallbackNoop.asSet)
    mailReception = new TeamMailboxMailReception(mailboxManager)
    testee = new TMailStoreRightManager(mapperFactory, new UnionMailboxACLResolver(), resources.getEventBus)

    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asManager(BOB))).block()
    bobSession = mailboxManager.createSystemSession(BOB)
  }

  private def disableMailReception(): Unit = {
    SMono(mailReception.setMailReceptionEnabled(MARKETING, false)).block()
    SMono(mailReception.setRemoteMailReceptionEnabled(MARKETING, false)).block()
  }

  private def inboxAcl: MailboxACL =
    mailboxManager.listRights(MARKETING.inboxPath, mailboxManager.createSystemSession(MARKETING.owner))

  private def inboxMailboxId =
    mailboxManager.getMailbox(MARKETING.inboxPath, mailboxManager.createSystemSession(MARKETING.owner)).getId

  @Test
  def managerResettingTheInboxAclShouldNotEnableMailReception(): Unit = {
    disableMailReception()
    val aclWithoutReceptionEntries = new MailboxACL(inboxAcl.getEntries.asScala
      .filter(entry => !entry._1.isNegative)
      .asJava)

    testee.setRights(MARKETING.inboxPath, aclWithoutReceptionEntries, bobSession)

    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
    assertThat(SMono(mailReception.isRemoteMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def managerResettingTheInboxAclShouldApplyTheOtherChanges(): Unit = {
    disableMailReception()
    val aclWithoutReceptionEntries = new MailboxACL((inboxAcl.getEntries.asScala
      .filter(entry => !entry._1.isNegative)
      + (EntryKey.createUserEntryKey(EXTRA_USER) -> new Rfc4314Rights(Right.Lookup, Right.Read)))
      .asJava)

    testee.setRights(MARKETING.inboxPath, aclWithoutReceptionEntries, bobSession)

    assertThat(inboxAcl.getEntries.get(EntryKey.createUserEntryKey(EXTRA_USER)))
      .isEqualTo(new Rfc4314Rights(Right.Lookup, Right.Read))
    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def managerResettingTheInboxAclShouldNotUndoAConcurrentAdministratorChange(): Unit = {
    val mapperFactory = mailboxManager.getMapperFactory
    // The administrator disables the mail reception right after the manager write read the ACL
    val racingTestee = new TMailStoreRightManager(mapperFactory, new UnionMailboxACLResolver(), mailboxManager.getEventBus) {
      override def myRights(mailbox: Mailbox, session: MailboxSession): MailboxACL.Rfc4314Rights = {
        val rights = super.myRights(mailbox, session)
        disableMailReception()
        rights
      }
    }
    val aclWithExtraUser = new MailboxACL((inboxAcl.getEntries.asScala
      + (EntryKey.createUserEntryKey(EXTRA_USER) -> new Rfc4314Rights(Right.Lookup, Right.Read)))
      .asJava)

    racingTestee.setRights(MARKETING.inboxPath, aclWithExtraUser, bobSession)

    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
    assertThat(SMono(mailReception.isRemoteMailReceptionEnabled(MARKETING)).block()).isFalse
    assertThat(inboxAcl.getEntries.get(EntryKey.createUserEntryKey(EXTRA_USER)))
      .isEqualTo(new Rfc4314Rights(Right.Lookup, Right.Read))
  }

  @Test
  def managerResettingTheInboxAclShouldRemoveTheEntriesItOmits(): Unit = {
    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.Read).asAddition(), bobSession)
    val aclWithoutExtraUser = new MailboxACL(inboxAcl.getEntries.asScala
      .filter(entry => !entry._1.equals(EntryKey.createUserEntryKey(EXTRA_USER)))
      .asJava)

    testee.setRights(MARKETING.inboxPath, aclWithoutExtraUser, bobSession)

    assertThat(inboxAcl.getEntries.containsKey(EntryKey.createUserEntryKey(EXTRA_USER))).isFalse
  }

  @Test
  def managerResettingTheInboxAclWithoutItsOwnEntryShouldApplyTheOtherChanges(): Unit = {
    val aclWithoutBob = new MailboxACL((inboxAcl.getEntries.asScala
      .filter(entry => !entry._1.equals(EntryKey.createUserEntryKey(BOB)))
      + (EntryKey.createUserEntryKey(EXTRA_USER) -> new Rfc4314Rights(Right.Lookup, Right.Read)))
      .asJava)

    testee.setRights(MARKETING.inboxPath, aclWithoutBob, bobSession)

    assertThat(inboxAcl.getEntries.get(EntryKey.createUserEntryKey(EXTRA_USER)))
      .isEqualTo(new Rfc4314Rights(Right.Lookup, Right.Read))
    assertThat(inboxAcl.getEntries.containsKey(EntryKey.createUserEntryKey(BOB))).isFalse
  }

  @Test
  def managerResettingTheInboxAclWithAForbiddenGrantShouldApplyNothing(): Unit = {
    disableMailReception()
    val aclWithAForbiddenGrant = new MailboxACL((inboxAcl.getEntries.asScala
      + (EntryKey.createUserEntryKey(EXTRA_USER) -> new Rfc4314Rights(Right.Lookup, Right.Read))
      + (EntryKey.createUserEntryKey(OTHER_DOMAIN_USER) -> new Rfc4314Rights(Right.Lookup, Right.Read)))
      .asJava)
    val aclBefore = inboxAcl

    assertThatThrownBy(() => testee.setRights(MARKETING.inboxPath, aclWithAForbiddenGrant, bobSession))
      .isInstanceOf(classOf[DifferentDomainException])
    assertThat(inboxAcl).isEqualTo(aclBefore)
  }

  @Test
  def managerResettingTheInboxAclGrantingMoreThanPostToAnyoneShouldApplyNothing(): Unit = {
    val aclGrantingReadToAnyone = new MailboxACL((inboxAcl.getEntries.asScala
      + (EntryKey.createUserEntryKey(EXTRA_USER) -> new Rfc4314Rights(Right.Lookup, Right.Read))
      + (MailboxACL.ANYONE_KEY -> new Rfc4314Rights(Right.Post, Right.Read)))
      .asJava)
    val aclBefore = inboxAcl

    assertThatThrownBy(() => testee.setRights(MARKETING.inboxPath, aclGrantingReadToAnyone, bobSession))
      .isInstanceOf(classOf[DifferentDomainException])
    assertThat(inboxAcl).isEqualTo(aclBefore)
  }

  @Test
  def managerResettingTheInboxAclShouldKeepTheEntriesItDoesNotChange(): Unit = {
    val unchangedAcl = inboxAcl

    testee.setRights(MARKETING.inboxPath, unchangedAcl, bobSession)

    assertThat(inboxAcl).isEqualTo(unchangedAcl)
  }

  @Test
  def managerResettingTheInboxAclWithANegativeEntryOnItselfShouldApplyTheWholeAcl(): Unit = {
    val aclDenyingBobAdminister = new MailboxACL((inboxAcl.getEntries.asScala
      .filter(entry => !entry._1.equals(EntryKey.createUserEntryKey(BOB)))
      + (EntryKey.createUserEntryKey(BOB, true) -> new Rfc4314Rights(Right.Administer))
      + (EntryKey.createUserEntryKey(EXTRA_USER) -> new Rfc4314Rights(Right.Lookup, Right.Read)))
      .asJava)

    testee.setRights(MARKETING.inboxPath, aclDenyingBobAdminister, bobSession)

    assertThat(inboxAcl.getEntries.containsKey(EntryKey.createUserEntryKey(BOB))).isFalse
    assertThat(inboxAcl.getEntries.get(EntryKey.createUserEntryKey(BOB, true)))
      .isEqualTo(new Rfc4314Rights(Right.Administer))
    assertThat(inboxAcl.getEntries.get(EntryKey.createUserEntryKey(EXTRA_USER)))
      .isEqualTo(new Rfc4314Rights(Right.Lookup, Right.Read))
  }

  @Test
  def userWithoutAdministerRightShouldNotResetTheInboxAcl(): Unit = {
    assertThatThrownBy(() => testee.setRights(MARKETING.inboxPath, inboxAcl, mailboxManager.createSystemSession(EXTRA_USER)))
      .isInstanceOf(classOf[org.apache.james.mailbox.exception.MailboxNotFoundException])
  }

  @Test
  def managerSettingTheInboxAclShouldNotDisableMailReception(): Unit = {
    val aclWithReceptionEntries = new MailboxACL((inboxAcl.getEntries.asScala
      + (MailboxACL.ANYONE_NEGATIVE_KEY -> new Rfc4314Rights(Right.Post)))
      .asJava)

    testee.setRights(MARKETING.inboxPath, aclWithReceptionEntries, bobSession)

    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isTrue
  }

  @Test
  def managerDeletingAMailReceptionEntryShouldBeRefused(): Unit = {
    disableMailReception()

    assertThatThrownBy(() => testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(MailboxACL.ANYONE_NEGATIVE_KEY).noRights().asReplacement(), bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])
    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def managerAddingAMailReceptionEntryShouldBeRefused(): Unit = {
    assertThatThrownBy(() => testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(TeamMailboxMailReception.remoteSendersRefusedKey(MARKETING)).rights(Right.Post).asAddition(), bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])
    assertThat(SMono(mailReception.isRemoteMailReceptionEnabled(MARKETING)).block()).isTrue
  }

  // A revert of the listener, done from the event snapshots, re-enabled the mail reception on this sequence
  @Test
  def managerDeletingThenAddingBackAMailReceptionEntryShouldNotEnableMailReception(): Unit = {
    disableMailReception()

    assertThatThrownBy(() => testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(MailboxACL.ANYONE_NEGATIVE_KEY).rights(Right.Post).asRemoval(), bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])
    assertThatThrownBy(() => testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(MailboxACL.ANYONE_NEGATIVE_KEY).rights(Right.Post).asAddition(), bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])

    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def managerRestoringAMailReceptionEntryShouldBeRefused(): Unit = {
    disableMailReception()

    assertThatThrownBy(() => testee.restoreRights(inboxMailboxId,
      MailboxACL.command().key(MailboxACL.ANYONE_NEGATIVE_KEY).noRights().asReplacement(), bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])
    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def managerSharingTheInboxShouldKeepTheSharing(): Unit = {
    disableMailReception()

    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.Read).asAddition(), bobSession)

    assertThat(inboxAcl.getEntries.get(EntryKey.createUserEntryKey(EXTRA_USER)))
      .isEqualTo(new Rfc4314Rights(Right.Lookup, Right.Read))
    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def ownerShouldChangeTheMailReceptionPolicy(): Unit = {
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)

    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(MailboxACL.ANYONE_NEGATIVE_KEY).rights(Right.Post).asAddition(), ownerSession)
    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse

    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(MailboxACL.ANYONE_NEGATIVE_KEY).rights(Right.Post).asRemoval(), ownerSession)
    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isTrue
  }

  @Test
  def managerShouldChangeNegativeEntriesOfOtherTeamMailboxFolders(): Unit = {
    val folder: MailboxPath = MARKETING.mailboxPath("custom")
    mailboxManager.createMailbox(folder, mailboxManager.createSystemSession(MARKETING.owner))
    mailboxManager.applyRightsCommand(folder,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.FULL_RIGHTS).asAddition(), mailboxManager.createSystemSession(MARKETING.owner))

    testee.applyRightsCommand(folder,
      MailboxACL.command().key(MailboxACL.ANYONE_NEGATIVE_KEY).rights(Right.Post).asAddition(), bobSession)

    assertThat(mailboxManager.listRights(folder, mailboxManager.createSystemSession(MARKETING.owner))
      .getEntries.get(MailboxACL.ANYONE_NEGATIVE_KEY))
      .isEqualTo(new Rfc4314Rights(Right.Post))
  }

  private def ownerSession: MailboxSession = mailboxManager.createSystemSession(MARKETING.owner)

  private def rightsOf(path: MailboxPath, user: Username): Rfc4314Rights =
    mailboxManager.listRights(path, ownerSession).getEntries.get(EntryKey.createUserEntryKey(user))

  @Test
  def managerGrantingThemselvesDeleteMailboxOnTheInboxShouldBeRefused(): Unit = {
    assertThatThrownBy(() => testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(BOB).rights(Right.DeleteMailbox).asAddition(), bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])

    assertThat(rightsOf(MARKETING.inboxPath, BOB).contains(Right.DeleteMailbox)).isFalse
  }

  @Test
  def managerGrantingDeleteMailboxOnEveryDefaultFolderShouldBeRefused(): Unit =
    MARKETING.defaultMailboxPaths.foreach(path => {
      assertThatThrownBy(() => testee.applyRightsCommand(path,
        MailboxACL.command().forUser(BOB).rights(Right.DeleteMailbox).asAddition(), bobSession))
        .isInstanceOf(classOf[InsufficientRightsException])
      assertThat(rightsOf(path, BOB).contains(Right.DeleteMailbox)).isFalse
    })

  @Test
  def managerReplacingTheirRightsWithDeleteMailboxOnTheInboxShouldBeRefused(): Unit = {
    val rights = rightsOf(MARKETING.inboxPath, BOB).union(new Rfc4314Rights(Right.DeleteMailbox))

    assertThatThrownBy(() => testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(BOB).rights(rights).asReplacement(), bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])

    assertThat(rightsOf(MARKETING.inboxPath, BOB).contains(Right.DeleteMailbox)).isFalse
  }

  @Test
  def managerGrantingDeleteMailboxOnTheInboxToAnotherUserShouldBeRefused(): Unit = {
    assertThatThrownBy(() => testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.DeleteMailbox).asAddition(), bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])

    assertThat(rightsOf(MARKETING.inboxPath, EXTRA_USER)).isNull()
  }

  @Test
  def managerSettingAnInboxAclGrantingDeleteMailboxShouldBeRefused(): Unit = {
    val aclGrantingDeleteMailbox = new MailboxACL((inboxAcl.getEntries.asScala
      + (EntryKey.createUserEntryKey(BOB) -> rightsOf(MARKETING.inboxPath, BOB).union(new Rfc4314Rights(Right.DeleteMailbox)))
      + (EntryKey.createUserEntryKey(EXTRA_USER) -> new Rfc4314Rights(Right.Lookup, Right.Read)))
      .asJava)

    assertThatThrownBy(() => testee.setRights(MARKETING.inboxPath, aclGrantingDeleteMailbox, bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])

    assertThat(rightsOf(MARKETING.inboxPath, BOB).contains(Right.DeleteMailbox)).isFalse
    assertThat(rightsOf(MARKETING.inboxPath, EXTRA_USER)).isNull()
  }

  @Test
  def managerSettingASentAclGrantingDeleteMailboxShouldBeRefused(): Unit = {
    val sentAcl = mailboxManager.listRights(MARKETING.sentPath, ownerSession)
    val aclGrantingDeleteMailbox = new MailboxACL((sentAcl.getEntries.asScala
      + (EntryKey.createUserEntryKey(BOB) -> rightsOf(MARKETING.sentPath, BOB).union(new Rfc4314Rights(Right.DeleteMailbox))))
      .asJava)

    assertThatThrownBy(() => testee.setRights(MARKETING.sentPath, aclGrantingDeleteMailbox, bobSession))
      .isInstanceOf(classOf[InsufficientRightsException])

    assertThat(rightsOf(MARKETING.sentPath, BOB).contains(Right.DeleteMailbox)).isFalse
  }

  @Test
  def managerRestoringADeleteMailboxRightGrantedByTheOwnerShouldBeAllowed(): Unit = {
    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.DeleteMailbox).asAddition(), ownerSession)
    // A failed JMAP update reverts its sharedWith change by restoring the rights held before
    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup).asReplacement(), bobSession)

    testee.restoreRights(inboxMailboxId,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.DeleteMailbox).asReplacement(), bobSession)

    assertThat(rightsOf(MARKETING.inboxPath, EXTRA_USER)).isEqualTo(new Rfc4314Rights(Right.Lookup, Right.DeleteMailbox))
  }

  @Test
  def managerDenyingDeleteMailboxOnTheInboxShouldBeAllowed(): Unit = {
    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(EntryKey.createUserEntryKey(EXTRA_USER, true)).rights(Right.DeleteMailbox).asAddition(), bobSession)

    assertThat(mailboxManager.listRights(MARKETING.inboxPath, ownerSession).getEntries
      .get(EntryKey.createUserEntryKey(EXTRA_USER, true)))
      .isEqualTo(new Rfc4314Rights(Right.DeleteMailbox))
  }

  @Test
  def managerKeepingADeleteMailboxRightGrantedByTheOwnerShouldBeAllowed(): Unit = {
    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.DeleteMailbox).asAddition(), ownerSession)

    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.Read, Right.DeleteMailbox).asReplacement(), bobSession)

    assertThat(rightsOf(MARKETING.inboxPath, EXTRA_USER))
      .isEqualTo(new Rfc4314Rights(Right.Lookup, Right.Read, Right.DeleteMailbox))
  }

  @Test
  def managerRemovingDeleteMailboxOnTheInboxShouldBeAllowed(): Unit = {
    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.DeleteMailbox).asAddition(), ownerSession)

    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.DeleteMailbox).asRemoval(), bobSession)

    assertThat(rightsOf(MARKETING.inboxPath, EXTRA_USER)).isEqualTo(new Rfc4314Rights(Right.Lookup))
  }

  @Test
  def ownerShouldGrantDeleteMailboxOnTheInbox(): Unit = {
    testee.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(BOB).rights(Right.DeleteMailbox).asAddition(), ownerSession)

    assertThat(rightsOf(MARKETING.inboxPath, BOB).contains(Right.DeleteMailbox)).isTrue
  }

  @Test
  def managerShouldGrantDeleteMailboxOnOtherTeamMailboxFolders(): Unit = {
    val folder: MailboxPath = MARKETING.mailboxPath("custom")
    mailboxManager.createMailbox(folder, ownerSession)
    mailboxManager.applyRightsCommand(folder,
      MailboxACL.command().forUser(BOB).rights(TeamMailboxRepositoryImpl.TEAM_MAILBOX_MANAGER_RIGHTS).asReplacement(), ownerSession)

    testee.applyRightsCommand(folder,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.DeleteMailbox).asAddition(), bobSession)

    assertThat(rightsOf(folder, EXTRA_USER)).isEqualTo(new Rfc4314Rights(Right.Lookup, Right.DeleteMailbox))
  }
}
