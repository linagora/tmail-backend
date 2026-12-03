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

import com.linagora.tmail.team.TeamMailboxMailReception.{AuthenticatedSender, RemoteSender}
import com.linagora.tmail.team.TeamMailboxNameLiterals.given
import eu.timepit.refined.auto._
import org.apache.james.core.{Domain, Username}
import org.apache.james.mailbox.MailboxManager
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources
import org.apache.james.mailbox.model.MailboxACL
import org.apache.james.mailbox.model.MailboxACL.{EntryKey, Right}
import org.apache.james.mailbox.store.StoreSubscriptionManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.{BeforeEach, Test}
import reactor.core.scala.publisher.SMono

object TeamMailboxMailReceptionTest {
  val DOMAIN: Domain = Domain.of("linagora.com")
  val TEAM_MAILBOX: TeamMailbox = TeamMailbox(DOMAIN, TeamMailboxName("sales"))
  val BOB: Username = Username.of("bob@linagora.com")
}

class TeamMailboxMailReceptionTest {
  import TeamMailboxMailReceptionTest._

  var mailboxManager: MailboxManager = _
  var teamMailboxRepository: TeamMailboxRepository = _
  var testee: TeamMailboxMailReception = _

  @BeforeEach
  def setUp(): Unit = {
    val resources = InMemoryIntegrationResources.defaultResources()
    mailboxManager = resources.getMailboxManager
    val subscriptionManager = new StoreSubscriptionManager(resources.getMailboxManager.getMapperFactory, resources.getMailboxManager.getMapperFactory, resources.getMailboxManager.getEventBus)
    teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager, subscriptionManager, resources.getMailboxManager.getMapperFactory, TeamMailboxCallbackNoop.asSet)
    testee = new TeamMailboxMailReception(mailboxManager)

    SMono(teamMailboxRepository.createTeamMailbox(TEAM_MAILBOX)).block()
    SMono(teamMailboxRepository.addMember(TEAM_MAILBOX, TeamMailboxMember.asMember(BOB))).block()
  }

  private def inboxAcl: MailboxACL =
    mailboxManager.listRights(TEAM_MAILBOX.inboxPath, mailboxManager.createSystemSession(TEAM_MAILBOX.owner))

  @Test
  def mailReceptionShouldBeEnabledByDefault(): Unit = {
    assertThat(SMono(testee.isMailReceptionEnabled(TEAM_MAILBOX)).block()).isTrue
    assertThat(SMono(testee.isRemoteMailReceptionEnabled(TEAM_MAILBOX)).block()).isTrue
  }

  @Test
  def mailReceptionShouldBeEnabledForAnAddressThatIsNotATeamMailbox(): Unit = {
    val notATeamMailbox = TeamMailbox(DOMAIN, TeamMailboxName("notfound"))

    assertThat(SMono(testee.acceptsMail(notATeamMailbox, RemoteSender)).block()).isTrue
  }

  @Test
  def disablingMailReceptionShouldAddANegativeAnyonePostEntry(): Unit = {
    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, false)).block()

    assertThat(inboxAcl.getEntries.get(MailboxACL.ANYONE_NEGATIVE_KEY)).isEqualTo(new MailboxACL.Rfc4314Rights(Right.Post))
  }

  // The cross domain ACL check (on by default) would reject a group entry without domain
  @Test
  def disablingRemoteMailReceptionShouldAddANegativeRemoteGroupPostEntry(): Unit = {
    SMono(testee.setRemoteMailReceptionEnabled(TEAM_MAILBOX, false)).block()

    assertThat(inboxAcl.getEntries.get(EntryKey.deserialize("-$remote@linagora.com"))).isEqualTo(new MailboxACL.Rfc4314Rights(Right.Post))
  }

  @Test
  def disablingMailReceptionShouldRefuseEverySender(): Unit = {
    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, false)).block()

    assertThat(SMono(testee.isMailReceptionEnabled(TEAM_MAILBOX)).block()).isFalse
    assertThat(SMono(testee.isRemoteMailReceptionEnabled(TEAM_MAILBOX)).block()).isTrue
    assertThat(SMono(testee.acceptsMail(TEAM_MAILBOX, AuthenticatedSender)).block()).isFalse
    assertThat(SMono(testee.acceptsMail(TEAM_MAILBOX, RemoteSender)).block()).isFalse
  }

  @Test
  def disablingRemoteMailReceptionShouldRefuseOnlyRemoteSenders(): Unit = {
    SMono(testee.setRemoteMailReceptionEnabled(TEAM_MAILBOX, false)).block()

    assertThat(SMono(testee.isMailReceptionEnabled(TEAM_MAILBOX)).block()).isTrue
    assertThat(SMono(testee.isRemoteMailReceptionEnabled(TEAM_MAILBOX)).block()).isFalse
    assertThat(SMono(testee.acceptsMail(TEAM_MAILBOX, AuthenticatedSender)).block()).isTrue
    assertThat(SMono(testee.acceptsMail(TEAM_MAILBOX, RemoteSender)).block()).isFalse
  }

  @Test
  def enablingMailReceptionAgainShouldRemoveTheEntries(): Unit = {
    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, false)).block()
    SMono(testee.setRemoteMailReceptionEnabled(TEAM_MAILBOX, false)).block()

    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, true)).block()
    SMono(testee.setRemoteMailReceptionEnabled(TEAM_MAILBOX, true)).block()

    assertThat(inboxAcl.getEntries.keySet()).noneMatch(key => key.isNegative)
    assertThat(SMono(testee.acceptsMail(TEAM_MAILBOX, RemoteSender)).block()).isTrue
  }

  @Test
  def settingMailReceptionShouldBeIdempotent(): Unit = {
    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, false)).block()
    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, false)).block()
    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, true)).block()
    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, true)).block()

    assertThat(SMono(testee.isMailReceptionEnabled(TEAM_MAILBOX)).block()).isTrue
  }

  @Test
  def disablingRemoteMailReceptionShouldNotChangeMemberRights(): Unit = {
    val rightsBefore = mailboxManager.myRights(TEAM_MAILBOX.inboxPath, mailboxManager.createSystemSession(BOB))

    SMono(testee.setRemoteMailReceptionEnabled(TEAM_MAILBOX, false)).block()

    assertThat(mailboxManager.myRights(TEAM_MAILBOX.inboxPath, mailboxManager.createSystemSession(BOB))).isEqualTo(rightsBefore)
  }

  @Test
  def disablingMailReceptionShouldNotChangeMembership(): Unit = {
    SMono(testee.setMailReceptionEnabled(TEAM_MAILBOX, false)).block()
    SMono(testee.setRemoteMailReceptionEnabled(TEAM_MAILBOX, false)).block()

    assertThat(reactor.core.publisher.Flux.from(teamMailboxRepository.listMembers(TEAM_MAILBOX)).collectList().block())
      .containsOnly(TeamMailboxMember.asMember(BOB))
  }
}
