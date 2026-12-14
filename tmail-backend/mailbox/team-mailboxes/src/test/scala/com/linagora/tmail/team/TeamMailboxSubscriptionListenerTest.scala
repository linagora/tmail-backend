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

import com.linagora.tmail.team.TeamMailboxNameLiterals.given
import com.linagora.tmail.team.TeamMailboxSubscriptionListenerTest._
import eu.timepit.refined.auto._
import org.apache.commons.lang3.tuple.Pair
import org.apache.james.core.{Domain, Username}
import org.apache.james.events.Event
import org.apache.james.mailbox.MailboxSession
import org.apache.james.mailbox.SubscriptionManager
import org.apache.james.mailbox.acl.ACLDiff
import org.apache.james.mailbox.events.MailboxEvents.{MailboxACLUpdated, MailboxAdded}
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources
import org.apache.james.mailbox.model.MailboxACL.{EntryKey, Right}
import org.apache.james.mailbox.model.{MailboxACL, MailboxConstants, MailboxPath}
import org.apache.james.mailbox.store.StoreSubscriptionManager
import org.assertj.core.api.Assertions.{assertThat, assertThatCode}
import org.junit.jupiter.api.{BeforeEach, Test}
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._

object TeamMailboxSubscriptionListenerTest {
  val DOMAIN: Domain = Domain.of("linagora.com")
  val MARKETING: TeamMailbox = TeamMailbox(DOMAIN, TeamMailboxName("marketing"))
  val SALE: TeamMailbox = TeamMailbox(DOMAIN, TeamMailboxName("sale"))
  val BOB: Username = Username.of("bob@linagora.com")
  val ALICE: Username = Username.of("alice@linagora.com")
  val EXTRA_USER: Username = Username.of("extra@linagora.com")
}

class TeamMailboxSubscriptionListenerTest {

  var mailboxManager: InMemoryMailboxManager = _
  var subscriptionManager: SubscriptionManager = _
  var teamMailboxRepository: TeamMailboxRepositoryImpl = _
  var listener: TeamMailboxSubscriptionListener = _

  @BeforeEach
  def setUp(): Unit = {
    val resources: InMemoryIntegrationResources = InMemoryIntegrationResources.defaultResources()
    mailboxManager = resources.getMailboxManager
    subscriptionManager = new StoreSubscriptionManager(
      resources.getMailboxManager.getMapperFactory,
      resources.getMailboxManager.getMapperFactory,
      resources.getMailboxManager.getEventBus)
    teamMailboxRepository = new TeamMailboxRepositoryImpl(
      mailboxManager,
      subscriptionManager,
      resources.getMailboxManager.getMapperFactory,
      TeamMailboxCallbackNoop.asSet)

    listener = new TeamMailboxSubscriptionListener(teamMailboxRepository, mailboxManager, subscriptionManager)
    resources.getEventBus.register(listener)
  }

  @Test
  def newFolderShouldNotSubscribeMembersWhenTeamMailboxHasNone(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)

    val bobSession = mailboxManager.createSystemSession(BOB)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(bobSession)).collectSeq().block().asJava)
      .doesNotContain(MARKETING.mailboxPath("custom"))
  }

  @Test
  def newFolderShouldSubscribeMember(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)

    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)

    val bobSession = mailboxManager.createSystemSession(BOB)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(bobSession)).collectSeq().block().asJava)
      .contains(MARKETING.mailboxPath("custom"))
  }

  @Test
  def newFolderShouldSubscribeAllMembers(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asMember(ALICE))).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)

    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)

    val bobSession = mailboxManager.createSystemSession(BOB)
    val aliceSession = mailboxManager.createSystemSession(ALICE)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(bobSession)).collectSeq().block().asJava)
      .contains(MARKETING.mailboxPath("custom"))
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(aliceSession)).collectSeq().block().asJava)
      .contains(MARKETING.mailboxPath("custom"))
  }

  @Test
  def newFolderShouldNotSubscribeMembersOfAnotherTeamMailbox(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(SALE)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(SALE, TeamMailboxMember.asMember(BOB))).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)

    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)

    val bobSession = mailboxManager.createSystemSession(BOB)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(bobSession)).collectSeq().block().asJava)
      .doesNotContain(MARKETING.mailboxPath("custom"))
  }

  @Test
  def newFolderShouldNotAffectNonTeamMailboxPaths(): Unit = {
    val bobSession = mailboxManager.createSystemSession(BOB)
    mailboxManager.createMailbox(MailboxPath.forUser(BOB, "xyz"), bobSession)

    assertThat(SFlux(subscriptionManager.subscriptionsReactive(bobSession)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def newFolderWithExistingExtraAclShouldSubscribeExtraUser(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)

    // Grant rights to extra user – this fires ACLUpdated and subscribes them
    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(EXTRA_USER).rights(MailboxACL.FULL_RIGHTS).asReplacement(),
      ownerSession)

    mailboxManager.createMailbox(MARKETING.mailboxPath("custom.abc"), ownerSession)
    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .contains(MARKETING.mailboxPath("custom.abc"))
  }

  @Test
  def grantingRightsToNonMemberShouldSubscribeThemToFolder(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)

    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(EXTRA_USER).rights(MailboxACL.FULL_RIGHTS).asReplacement(),
      ownerSession)

    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .contains(MARKETING.mailboxPath("custom"))
  }

  @Test
  def grantingRightsToMultipleNonMembersShouldSubscribeAllOfThem(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)

    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(EXTRA_USER).rights(MailboxACL.FULL_RIGHTS).asReplacement(),
      ownerSession)
    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(ALICE).rights(MailboxACL.FULL_RIGHTS).asReplacement(),
      ownerSession)

    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    val aliceSession = mailboxManager.createSystemSession(ALICE)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .contains(MARKETING.mailboxPath("custom"))
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(aliceSession)).collectSeq().block().asJava)
      .contains(MARKETING.mailboxPath("custom"))
  }

  @Test
  def removingRightsShouldUnsubscribe(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)
    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(EXTRA_USER).rights(MailboxACL.FULL_RIGHTS).asReplacement(),
      ownerSession)

    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(EXTRA_USER).rights(MailboxACL.FULL_RIGHTS).asRemoval(),
      ownerSession)

    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .doesNotContain(MARKETING.mailboxPath("custom"))
  }

  @Test
  def removingTheLookupRightShouldUnsubscribe(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    mailboxManager.createMailbox(MARKETING.mailboxPath("custom"), ownerSession)
    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.Read, Right.Post).asReplacement(),
      ownerSession)

    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.Read).asRemoval(),
      ownerSession)

    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .doesNotContain(MARKETING.mailboxPath("custom"))
  }

  // As seen on 1.0.23.1: the team mailbox stays in the folders an IMAP client lists (LSUB) once the extra sender is removed
  @Test
  def removingAnExtraSenderShouldUnsubscribeThemFromTheRoot(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val adminSession = mailboxManager.createSystemSession(MARKETING.admin)
    mailboxManager.applyRightsCommand(MARKETING.mailboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Post).asAddition(),
      adminSession)

    mailboxManager.applyRightsCommand(MARKETING.mailboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Post).asRemoval(),
      adminSession)

    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .doesNotContain(MARKETING.mailboxPath)
  }

  @Test
  def changingTheRightsOfAMemberShouldKeepTheSubscription(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asMember(ALICE))).block()

    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asReader(ALICE))).block()

    val aliceSession = mailboxManager.createSystemSession(ALICE)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(aliceSession)).collectSeq().block().asJava)
      .contains(MARKETING.mailboxPath, MARKETING.inboxPath)
  }

  private def inboxChild(teamMailbox: TeamMailbox): MailboxPath =
    teamMailbox.mailboxPath(s"INBOX${MailboxConstants.FOLDER_DELIMITER}Archive")

  @Test
  def newInboxChildShouldNotInheritTheMailReceptionEntries(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val mailReception = new TeamMailboxMailReception(mailboxManager)
    SMono(mailReception.setMailReceptionEnabled(MARKETING, false)).block()
    SMono(mailReception.setRemoteMailReceptionEnabled(MARKETING, false)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)

    mailboxManager.createMailbox(inboxChild(MARKETING), ownerSession)

    assertThat(mailboxManager.listRights(inboxChild(MARKETING), ownerSession).getEntries.keySet())
      .noneMatch(key => key.isNegative)
  }

  @Test
  def newInboxChildShouldInheritTheMemberRightsWhenMailReceptionIsDisabled(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val mailReception = new TeamMailboxMailReception(mailboxManager)
    SMono(mailReception.setMailReceptionEnabled(MARKETING, false)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)

    mailboxManager.createMailbox(inboxChild(MARKETING), ownerSession)

    assertThat(mailboxManager.myRights(inboxChild(MARKETING), mailboxManager.createSystemSession(BOB)).contains(Right.Post))
      .isTrue
  }

  @Test
  def disablingMailReceptionShouldKeepTheEntriesOnInbox(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val mailReception = new TeamMailboxMailReception(mailboxManager)
    SMono(mailReception.setMailReceptionEnabled(MARKETING, false)).block()
    SMono(mailReception.setRemoteMailReceptionEnabled(MARKETING, false)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)

    mailboxManager.createMailbox(inboxChild(MARKETING), ownerSession)

    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
    assertThat(SMono(mailReception.isRemoteMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  private def managedTeamMailboxWithMailReceptionDisabled(): (TeamMailboxMailReception, MailboxSession) = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asManager(BOB))).block()
    val mailReception = new TeamMailboxMailReception(mailboxManager)
    SMono(mailReception.setMailReceptionEnabled(MARKETING, false)).block()
    SMono(mailReception.setRemoteMailReceptionEnabled(MARKETING, false)).block()
    (mailReception, mailboxManager.createSystemSession(BOB))
  }

  @Test
  def managerResettingTheInboxAclShouldNotEnableMailReception(): Unit = {
    val (mailReception, bobSession) = managedTeamMailboxWithMailReceptionDisabled()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    val aclWithoutReceptionEntries = new MailboxACL(mailboxManager.listRights(MARKETING.inboxPath, ownerSession).getEntries.asScala
      .filter(entry => !entry._1.isNegative)
      .asJava)

    mailboxManager.setRights(MARKETING.inboxPath, aclWithoutReceptionEntries, bobSession)

    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
    assertThat(SMono(mailReception.isRemoteMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def managerDeletingAMailReceptionEntryShouldNotEnableMailReception(): Unit = {
    val (mailReception, bobSession) = managedTeamMailboxWithMailReceptionDisabled()

    mailboxManager.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(MailboxACL.ANYONE_NEGATIVE_KEY).noRights().asReplacement(), bobSession)

    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def managerAddingAMailReceptionEntryShouldNotDisableMailReception(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asManager(BOB))).block()
    val mailReception = new TeamMailboxMailReception(mailboxManager)

    mailboxManager.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().key(TeamMailboxMailReception.remoteSendersRefusedKey(MARKETING)).rights(Right.Post).asAddition(),
      mailboxManager.createSystemSession(BOB))

    assertThat(SMono(mailReception.isRemoteMailReceptionEnabled(MARKETING)).block()).isTrue
  }

  @Test
  def managerSharingTheInboxShouldKeepTheSharing(): Unit = {
    val (mailReception, bobSession) = managedTeamMailboxWithMailReceptionDisabled()

    mailboxManager.applyRightsCommand(MARKETING.inboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.Read).asAddition(), bobSession)

    assertThat(mailboxManager.listRights(MARKETING.inboxPath, mailboxManager.createSystemSession(MARKETING.owner))
      .getEntries.get(EntryKey.createUserEntryKey(EXTRA_USER)))
      .isEqualTo(new MailboxACL.Rfc4314Rights(Right.Lookup, Right.Read))
    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isFalse
  }

  @Test
  def ownerShouldStillEnableMailReception(): Unit = {
    val (mailReception, _) = managedTeamMailboxWithMailReceptionDisabled()

    SMono(mailReception.setMailReceptionEnabled(MARKETING, true)).block()
    SMono(mailReception.setRemoteMailReceptionEnabled(MARKETING, true)).block()

    assertThat(SMono(mailReception.isMailReceptionEnabled(MARKETING)).block()).isTrue
    assertThat(SMono(mailReception.isRemoteMailReceptionEnabled(MARKETING)).block()).isTrue
  }

  @Test
  def newFolderShouldNotInheritTheRightsOfAnExtraSender(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val adminSession = mailboxManager.createSystemSession(MARKETING.admin)
    mailboxManager.applyRightsCommand(MARKETING.mailboxPath,
      MailboxACL.command().forUser(EXTRA_USER).rights(Right.Lookup, Right.Post).asAddition(),
      adminSession)

    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    mailboxManager.createMailbox(MARKETING.mailboxPath("Fresh"), ownerSession)
    mailboxManager.createMailbox(MARKETING.mailboxPath("Proj.Sub.Deep"), ownerSession)

    Seq(MARKETING.mailboxPath("Fresh"), MARKETING.mailboxPath("Proj"), MARKETING.mailboxPath("Proj.Sub"), MARKETING.mailboxPath("Proj.Sub.Deep"))
      .foreach(path => assertThat(mailboxManager.listRights(path, ownerSession).getEntries)
        .doesNotContainKey(EntryKey.createUserEntryKey(EXTRA_USER)))
    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .doesNotContain(MARKETING.mailboxPath("Fresh"))
  }

  @Test
  def newFolderShouldStillInheritTheRightsOfAMember(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono.fromPublisher(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asMember(BOB))).block()

    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    mailboxManager.createMailbox(MARKETING.mailboxPath("Fresh"), ownerSession)

    assertThat(mailboxManager.listRights(MARKETING.mailboxPath("Fresh"), ownerSession).getEntries)
      .containsKey(EntryKey.createUserEntryKey(BOB))
  }

  @Test
  def eventsOfADeletedTeamMailboxShouldBeIgnored(): Unit = {
    SMono.fromPublisher(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(MARKETING.owner)
    val folderId = mailboxManager.createMailbox(MARKETING.mailboxPath("A"), ownerSession).get()
    SMono.fromPublisher(teamMailboxRepository.deleteTeamMailbox(MARKETING)).block()

    val aclUpdated = new MailboxACLUpdated(MailboxSession.SessionId.of(42), MARKETING.owner, MARKETING.mailboxPath("A"),
      ACLDiff.computeDiff(new MailboxACL(), new MailboxACL(Pair.of(EntryKey.createUserEntryKey(EXTRA_USER), new MailboxACL.Rfc4314Rights(Right.Lookup)))),
      folderId, Event.EventId.random())
    val mailboxAdded = new MailboxAdded(MailboxSession.SessionId.of(42), MARKETING.owner, MARKETING.mailboxPath("A"), folderId, Event.EventId.random())

    assertThatCode(() => SMono(listener.reactiveEvent(aclUpdated)).block()).doesNotThrowAnyException()
    assertThatCode(() => SMono(listener.reactiveEvent(mailboxAdded)).block()).doesNotThrowAnyException()
    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .doesNotContain(MARKETING.mailboxPath("A"))
  }

  @Test
  def aclUpdatedForNonTeamMailboxPathShouldBeIgnored(): Unit = {
    val bobSession = mailboxManager.createSystemSession(BOB)
    mailboxManager.createMailbox(MailboxPath.forUser(BOB, "custom"), bobSession)

    // No subscription should be triggered for a non-team-mailbox path
    val subsBefore = SFlux(subscriptionManager.subscriptionsReactive(bobSession)).collectSeq().block()
    mailboxManager.applyRightsCommand(MARKETING.mailboxPath("custom"),
      MailboxACL.command().forUser(EXTRA_USER).rights(MailboxACL.FULL_RIGHTS).asReplacement(),
      bobSession)

    val extraSession = mailboxManager.createSystemSession(EXTRA_USER)
    assertThat(SFlux(subscriptionManager.subscriptionsReactive(extraSession)).collectSeq().block().asJava)
      .doesNotContain(MARKETING.mailboxPath("custom"))
  }
}
