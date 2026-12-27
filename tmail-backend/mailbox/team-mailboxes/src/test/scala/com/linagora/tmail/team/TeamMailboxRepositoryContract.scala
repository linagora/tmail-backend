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

import java.util.{Map => JavaMap, Set => JavaSet}

import com.linagora.tmail.team.TeamMailboxNameLiterals.given
import com.linagora.tmail.team.TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE
import com.linagora.tmail.team.TeamMailboxRepositoryContract.{ANDRE, BOB, DOMAIN_1, DOMAIN_2, TEAM_MAILBOX_DOMAIN_1, TEAM_MAILBOX_DOMAIN_2, TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_SALES}
import eu.timepit.refined.auto._
import org.apache.james.adapter.mailbox.{ACLUsernameChangeTaskStep, MailboxUsernameChangeTaskStep}
import org.apache.james.core.{Domain, Username}
import org.apache.james.mailbox.exception.MailboxException
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources
import org.apache.james.mailbox.model.MailboxACL.EntryKey
import org.apache.james.mailbox.model.search.MailboxQuery
import org.apache.james.mailbox.model.{MailboxACL, MailboxPath}
import org.apache.james.mailbox.store.StoreSubscriptionManager
import org.apache.james.mailbox.{DefaultMailboxes, MailboxManager, MailboxSession, SubscriptionManager}
import org.assertj.core.api.Assertions.{assertThat, assertThatCode, assertThatThrownBy}
import org.assertj.core.api.SoftAssertions
import org.junit.jupiter.api.{BeforeEach, Test}
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.{CsvSource, ValueSource}
import org.reactivestreams.Publisher
import reactor.core.scala.publisher.{SFlux, SMono}
import reactor.core.scheduler.Schedulers

import scala.jdk.CollectionConverters._

object TeamMailboxRepositoryContract {
  val DOMAIN_1: Domain = Domain.of("linagora.com")
  val DOMAIN_2: Domain = Domain.of("linagora2.com")
  val TEAM_MAILBOX_DOMAIN_1: Username = Username.fromLocalPartWithDomain("team-mailbox", DOMAIN_1)
  val TEAM_MAILBOX_DOMAIN_2: Username = Username.fromLocalPartWithDomain("team-mailbox", DOMAIN_2)
  val TEAM_MAILBOX_MARKETING: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("marketing"))
  val TEAM_MAILBOX_SALES: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("sale"))
  val BOB: Username = Username.of("bob@linagora.com")
  val ANDRE: Username = Username.of("andre@linagora.com")
}

trait TeamMailboxRepositoryContract {

  def testee: TeamMailboxRepository

  def mailboxManager: MailboxManager

  def subscriptionManager: SubscriptionManager

  @Test
  def createTeamMailboxShouldStoreDefaultAssignMailboxes(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session: MailboxSession = mailboxManager.createSystemSession(TEAM_MAILBOX_DOMAIN_1)

    assertThat(mailboxManager.list(session))
      .containsExactlyInAnyOrder(
        new MailboxPath(TEAM_MAILBOX_NAMESPACE, TEAM_MAILBOX_DOMAIN_1, s"marketing.INBOX"),
        new MailboxPath(TEAM_MAILBOX_NAMESPACE, TEAM_MAILBOX_DOMAIN_1, s"marketing.Outbox"),
        new MailboxPath(TEAM_MAILBOX_NAMESPACE, TEAM_MAILBOX_DOMAIN_1, s"marketing.Sent"),
        new MailboxPath(TEAM_MAILBOX_NAMESPACE, TEAM_MAILBOX_DOMAIN_1, s"marketing.Trash"),
        new MailboxPath(TEAM_MAILBOX_NAMESPACE, TEAM_MAILBOX_DOMAIN_1, s"marketing.Drafts"),
        new MailboxPath(TEAM_MAILBOX_NAMESPACE, TEAM_MAILBOX_DOMAIN_1, s"marketing.Templates"),
        new MailboxPath(TEAM_MAILBOX_NAMESPACE, TEAM_MAILBOX_DOMAIN_1, s"marketing"))
  }

  @Test
  def existsShouldReturnTrueAfterCreate(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    assertThat(SMono.fromPublisher(testee.exists(TEAM_MAILBOX_MARKETING)).block())
      .isTrue
  }

  @Test
  def existsShouldReturnFalseByDefault(): Unit = {
    assertThat(SMono.fromPublisher(testee.exists(TEAM_MAILBOX_MARKETING)).block())
      .isFalse
  }

  @Test
  def createTeamMailboxShouldNotThrowWhenAssignMailboxExists(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    assertThatCode(() => SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block())
      .doesNotThrowAnyException()
  }

  @Test
  def createMailboxWithSamePathShouldFailWhenTeamMailboxExists(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session: MailboxSession = mailboxManager.createSystemSession(TEAM_MAILBOX_DOMAIN_1)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThatThrownBy(() => mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.mailboxPath, session))
        .hasMessageContaining(s"${TEAM_MAILBOX_MARKETING.mailboxPath.toString} already exists.")

      softly.assertThatThrownBy(() => mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.inboxPath, session))
        .hasMessageContaining(s"${TEAM_MAILBOX_MARKETING.inboxPath.toString} already exists.")

      softly.assertThatThrownBy(() => mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.sentPath, session))
        .hasMessageContaining(s"${TEAM_MAILBOX_MARKETING.sentPath.toString} already exists.")
    })
  }

  @Test
  def deleteTeamMailboxShouldRemoveAllDefaultMailboxes(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.deleteTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session: MailboxSession = mailboxManager.createSystemSession(TEAM_MAILBOX_DOMAIN_1)

    assertThat(SFlux.fromIterable(TEAM_MAILBOX_MARKETING.defaultMailboxPaths)
      .flatMap(mailboxPath => mailboxManager.mailboxExists(mailboxPath, session))
      .filter(exists => exists)
      .count()
      .block())
      .isEqualTo(0)
  }

  @Test
  def deleteTeamMailboxShouldNotImpactOtherTeamMailboxWhenPrefixes(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val teamMailbox2 = TeamMailbox(DOMAIN_1, TeamMailboxName("marketing2"))
    SMono.fromPublisher(testee.createTeamMailbox(teamMailbox2)).block()

    SMono.fromPublisher(testee.deleteTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    assertThat(SMono(testee.exists(teamMailbox2)).block()).isTrue
  }

  @Test
  def deleteTeamMailboxShouldRemoveCustomFoldersFromListing(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session: MailboxSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.mailboxPath("custom"), session)

    SMono.fromPublisher(testee.deleteTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(DOMAIN_1)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def deleteTeamMailboxShouldRemoveCustomFolders(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session: MailboxSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.mailboxPath("custom"), session)

    SMono.fromPublisher(testee.deleteTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    assertThat(mailboxManager.list(session)).doesNotContain(TEAM_MAILBOX_MARKETING.mailboxPath("custom"));
  }

  @Test
  def deleteTeamMailboxShouldNotRemoveOtherTeamMailboxes(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_SALES)).block()
    SMono.fromPublisher(testee.deleteTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session: MailboxSession = mailboxManager.createSystemSession(TEAM_MAILBOX_DOMAIN_2)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SMono.fromPublisher(mailboxManager.mailboxExists(TEAM_MAILBOX_SALES.mailboxPath, session))
        .block())
        .isTrue
      softly.assertThat(SMono.fromPublisher(mailboxManager.mailboxExists(TEAM_MAILBOX_SALES.inboxPath, session))
        .block())
        .isTrue
      softly.assertThat(SMono.fromPublisher(mailboxManager.mailboxExists(TEAM_MAILBOX_SALES.sentPath, session))
        .block())
        .isTrue
    })
  }

  @Test
  def deleteTeamMailboxShouldNotThrowWhenAssignMailboxDoesNotExists(): Unit = {
    assertThatCode(() => SMono.fromPublisher(testee.deleteTeamMailbox(TEAM_MAILBOX_MARKETING)).block())
      .doesNotThrowAnyException()
  }

  @Test
  def addMemberShouldThrowWhenTeamMailboxDoesNotExists(): Unit = {
    assertThatThrownBy(() => SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block())
      .isInstanceOf(classOf[TeamMailboxNotFoundException])
  }

  @Test
  def addMemberShouldAddImplicitRights(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)
    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, bobSession).getEntries, TEAM_MAILBOX_MARKETING)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(entriesRights)
        .hasSize(1)
      softly.assertThat(entriesRights.asScala.head._2.toString)
        .isEqualTo("eiklprstw")
    })
  }

  @Test
  def addMemberShouldNotAddAdministerRight(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, mailboxManager.createSystemSession(BOB)).getEntries, TEAM_MAILBOX_MARKETING)

    assertThat(entriesRights.asScala.head._2.contains(MailboxACL.Right.Administer))
      .isFalse
  }

  @Test
  def addMemberShouldBeIdempotence(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, mailboxManager.createSystemSession(BOB)).getEntries, TEAM_MAILBOX_MARKETING)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .containsOnly(TeamMailboxMember.asMember(BOB))
      softly.assertThat(entriesRights.asScala.head._2.toString)
        .isEqualTo("eiklprstw")
    })
  }

  @Test
  def promoteMemberToManagerShouldSucceed(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()

    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, mailboxManager.createSystemSession(BOB)).getEntries

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .containsOnly(TeamMailboxMember.asManager(BOB))
      softly.assertThat(entriesRights.asScala.head._2.contains(MailboxACL.Right.Administer))
        .isTrue
    })
  }

  @Test
  def addManagerShouldAddAdministerRight(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)
    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, bobSession).getEntries, TEAM_MAILBOX_MARKETING)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(entriesRights)
        .hasSize(1)
      softly.assertThat(entriesRights.asScala.head._2.contains(MailboxACL.Right.Administer))
        .isTrue
      softly.assertThat(entriesRights.asScala.head._2.toString)
        .isEqualTo("aeiklprstw")
    })
  }

  def sanitizeACL(acl: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights], teamMailbox: TeamMailbox): JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = {
    acl.asScala
      .filter(entry => !entry._1.getName.contains("team-mailbox-admin"))
      .filter(entry => !entry._1.getName.equals(teamMailbox.self.asString()))
      .asJava
  }

  @Test
  def addManagerShouldBeIdempotence(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()

    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()

    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, mailboxManager.createSystemSession(BOB)).getEntries, TEAM_MAILBOX_MARKETING)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .containsOnly(TeamMailboxMember.asManager(BOB))
      softly.assertThat(entriesRights.asScala.head._2.toString)
        .isEqualTo("aeiklprstw")
    })
  }

  @Test
  def demoteManagerToMemberShouldSucceed(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()

    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, mailboxManager.createSystemSession(BOB)).getEntries, TEAM_MAILBOX_MARKETING)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .containsOnly(TeamMailboxMember.asMember(BOB))
      softly.assertThat(entriesRights.asScala.head._2.contains(MailboxACL.Right.Administer))
        .isFalse
    })
  }

  @Test
  def addMemberShouldAddImplicitRightsToTeamMailboxSubfolders(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)
    val inboxEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.inboxPath, bobSession).getEntries, TEAM_MAILBOX_MARKETING)
    val sentEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.sentPath, bobSession).getEntries, TEAM_MAILBOX_MARKETING)
    val outboxEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Outbox"), bobSession).getEntries, TEAM_MAILBOX_MARKETING)
    val draftsEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Drafts"), bobSession).getEntries, TEAM_MAILBOX_MARKETING)
    val trashEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Trash"), bobSession).getEntries, TEAM_MAILBOX_MARKETING)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(inboxEntriesRights)
        .hasSize(1)
      softly.assertThat(inboxEntriesRights.asScala.head._2.toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(sentEntriesRights)
        .hasSize(1)
      softly.assertThat(sentEntriesRights.asScala.head._2.toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(outboxEntriesRights)
        .hasSize(1)
      softly.assertThat(outboxEntriesRights.asScala.head._2.toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(draftsEntriesRights)
        .hasSize(1)
      softly.assertThat(draftsEntriesRights.asScala.head._2.toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(trashEntriesRights)
        .hasSize(1)
      softly.assertThat(trashEntriesRights.asScala.head._2.toString)
        .isEqualTo("eiklprstw")
    })
  }

  @Test
  def shouldAddCorrectRightsForNewMemberWhenAfterCreatedSubfolder(): Unit = {
    // Given marketing team mailbox & member Bob
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    // When Bob creates a subfolder of the team mailbox
    val subFolder1: MailboxPath = TEAM_MAILBOX_MARKETING.mailboxPath("SubFolder1")
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)
    mailboxManager.createMailbox(subFolder1, bobSession)

    // Add Andre as a member
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()
    val andreSession: MailboxSession = mailboxManager.createSystemSession(ANDRE)

    // Then Andre should have the correct rights
    val subFolder1EntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(subFolder1, andreSession).getEntries
    val inboxEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.inboxPath, andreSession).getEntries
    val sentEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.sentPath, andreSession).getEntries
    val outboxEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Outbox"), andreSession).getEntries
    val draftsEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Drafts"), andreSession).getEntries
    val trashEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Trash"), andreSession).getEntries

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(subFolder1EntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstwx")

      softly.assertThat(inboxEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(sentEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(outboxEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(draftsEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(trashEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")
    })
  }

  @Test
  def shouldAddCorrectRightsForNewMemberWhenBeforeCreatedSubfolder(): Unit = {
    // Given marketing team mailbox & member Bob, Andre
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()

    // When Bob creates a subfolder of the team mailbox
    val subFolder1: MailboxPath = TEAM_MAILBOX_MARKETING.mailboxPath("SubFolder1")
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)
    mailboxManager.createMailbox(subFolder1, bobSession)

    val andreSession: MailboxSession = mailboxManager.createSystemSession(ANDRE)

    // Then Andre should have the correct rights
    val subFolder1EntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(subFolder1, andreSession).getEntries
    val inboxEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.inboxPath, andreSession).getEntries
    val sentEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.sentPath, andreSession).getEntries
    val outboxEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Outbox"), andreSession).getEntries
    val draftsEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Drafts"), andreSession).getEntries
    val trashEntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("Trash"), andreSession).getEntries

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(subFolder1EntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(inboxEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(sentEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(outboxEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(draftsEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")

      softly.assertThat(trashEntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")
    })
  }

  @Test
  def shouldAddCorrectRightsForMailboxHasChildWhenBeforeCreatedSubfolder(): Unit = {
    // Given marketing team mailbox & member Bob, Andre
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()

    // When Bob creates a subfolder of the team mailbox
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)
    mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2.sub3"), bobSession)

    val andreSession: MailboxSession = mailboxManager.createSystemSession(ANDRE)

    // Then Andre should have the correct rights
    val subFolder1EntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("sub1"), andreSession).getEntries
    val subFolder2EntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2"), andreSession).getEntries
    val subFolder3EntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2.sub3"), andreSession).getEntries

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(subFolder1EntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")
      softly.assertThat(subFolder2EntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")
      softly.assertThat(subFolder3EntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")
    })
  }

  @Test
  def shouldAddCorrectRightsForMailboxHasChildWhenAfterCreatedSubfolder(): Unit = {
    // Given marketing team mailbox & member Bob
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    // When Bob creates a subfolder of the team mailbox
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)
    mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2.sub3"), bobSession)

    val andreSession: MailboxSession = mailboxManager.createSystemSession(ANDRE)
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()

    // Then Andre should have the correct rights
    val subFolder1EntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("sub1"), andreSession).getEntries
    val subFolder2EntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2"), andreSession).getEntries
    val subFolder3EntriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2.sub3"), andreSession).getEntries

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(subFolder1EntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstwx")
      softly.assertThat(subFolder2EntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstwx")
      softly.assertThat(subFolder3EntriesRights.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstwx")
    })
  }

  @Test
  def addMemberShouldSubscribeTeamMailboxByDefault(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)

    assertThat(SFlux(subscriptionManager.subscriptionsReactive(bobSession))
      .collectSeq()
      .block().asJava)
      .containsExactlyInAnyOrder(TEAM_MAILBOX_MARKETING.mailboxPath, TEAM_MAILBOX_MARKETING.inboxPath, TEAM_MAILBOX_MARKETING.sentPath,
        TEAM_MAILBOX_MARKETING.mailboxPath("Drafts"), TEAM_MAILBOX_MARKETING.mailboxPath("Outbox"), TEAM_MAILBOX_MARKETING.mailboxPath("Trash"),
        TEAM_MAILBOX_MARKETING.mailboxPath("Templates"))
  }

  @Test
  def removeMemberShouldThrowWhenTeamMailboxDoesNotExists(): Unit = {
    assertThatThrownBy(() => SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block())
      .isInstanceOf(classOf[TeamMailboxNotFoundException])
  }

  @Test
  def removeMemberShouldBeIdempotent(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()
    assertThatCode(() => SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block())
      .doesNotThrowAnyException()
  }

  @Test
  def removeMemberShouldRevokeMemberRightsFromTeamMailbox(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, mailboxManager.createSystemSession(BOB)).getEntries, TEAM_MAILBOX_MARKETING)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .doesNotContain(TeamMailboxMember.asMember(BOB))
      softly.assertThat(entriesRights)
        .isEmpty()
    })
  }

  @Test
  def removeManagerShouldRevokeManagerRightsFromTeamMailbox(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()
    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    val entriesRights: JavaMap[MailboxACL.EntryKey, MailboxACL.Rfc4314Rights] = sanitizeACL(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, mailboxManager.createSystemSession(BOB)).getEntries, TEAM_MAILBOX_MARKETING)

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .doesNotContain(TeamMailboxMember.asManager(BOB))
      softly.assertThat(entriesRights)
        .isEmpty()
    })
  }

  @Test
  def removeMemberShouldRevokeRightsFromCustomFolderOfTeamMailbox(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()

    val sub1Mailbox = TEAM_MAILBOX_MARKETING.mailboxPath("sub1")
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)
    mailboxManager.createMailbox(sub1Mailbox, bobSession)

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .doesNotContain(TeamMailboxMember.asManager(BOB))

      softly.assertThat(mailboxManager.listRights(sub1Mailbox, bobSession)
          .getEntries.get(EntryKey.createUserEntryKey(BOB)) == null)
        .isTrue

      softly.assertThat(mailboxManager.listRights(sub1Mailbox, mailboxManager.createSystemSession(ANDRE))
          .getEntries.get(EntryKey.createUserEntryKey(ANDRE)).toString)
        .isEqualTo("eiklprstw")
    })
  }

  @Test
  def removeMemberShouldRevokeRightsLeftOnFoldersOnceRootRightsAreGone(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()
    val sub2Mailbox = TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2")
    mailboxManager.createMailbox(sub2Mailbox, mailboxManager.createSystemSession(BOB))
    val ownerSession: MailboxSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    // A removal that failed half way: the root rights are revoked, the ones of the sub folders are not
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(BOB).rights(TeamMailboxRepositoryImpl.TEAM_MAILBOX_MEMBER_RIGHTS_DELETE).asRemoval(),
      ownerSession)
    val subFolders = Seq(TEAM_MAILBOX_MARKETING.inboxPath, TEAM_MAILBOX_MARKETING.sentPath, TEAM_MAILBOX_MARKETING.mailboxPath("Drafts"),
      TEAM_MAILBOX_MARKETING.mailboxPath("Outbox"), TEAM_MAILBOX_MARKETING.mailboxPath("Trash"),
      TEAM_MAILBOX_MARKETING.mailboxPath("Templates"), TEAM_MAILBOX_MARKETING.mailboxPath("sub1"), sub2Mailbox)
    val foldersGrantingBob = () => subFolders.filter(path => mailboxManager.listRights(path, ownerSession)
      .getEntries.containsKey(EntryKey.createUserEntryKey(BOB))).asJava
    assertThat(foldersGrantingBob()).containsExactlyInAnyOrderElementsOf(subFolders.asJava)

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(foldersGrantingBob()).isEmpty()
  }

  @ParameterizedTest
  @ValueSource(strings = Array("l", "r", "lr"))
  def removeMemberShouldRevokeTheRightsOfAManagerWithoutLookupNorRead(missing: String): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Rfc4314Rights.deserialize(missing)).asRemoval(), session)

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, session)
        .getEntries.get(EntryKey.createUserEntryKey(BOB)))
      .isNull()
  }

  @Test
  def removeMemberShouldKeepThePostRightOfAnExtraSenderHoldingOtherRights(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Rfc4314Rights.deserialize("lp")).asAddition(), session)

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, session)
        .getEntries.get(EntryKey.createUserEntryKey(BOB)))
      .isEqualTo(new MailboxACL.Rfc4314Rights(MailboxACL.Right.Post))
  }

  @ParameterizedTest
  @ValueSource(strings = Array("lkp", "kp", "rkp"))
  def removeMemberShouldRevokeThePostRightOfAUserWhoCanCreateFolders(rights: String): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Rfc4314Rights.deserialize(rights)).asAddition(), session)

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, session).getEntries)
      .doesNotContainKey(EntryKey.createUserEntryKey(BOB))
  }

  @Test
  def removeMemberShouldRevokeAllTheRootRightsOfAMember(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(BOB))).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Right.Post).asAddition(), session)

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, session)
        .getEntries.get(EntryKey.createUserEntryKey(BOB)))
      .isNull()
  }

  @Test
  def listUsersWithRightsShouldIncludeAManagerWithoutLookupAndSkipTheExtraSenders(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Rfc4314Rights.deserialize("l")).asRemoval(), session)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(Username.of("cedric@linagora.com")).rights(MailboxACL.Rfc4314Rights.deserialize("p")).asAddition(), session)

    assertThat(SFlux.fromPublisher(testee.listUsersWithRights(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(BOB, ANDRE)
  }

  @Test
  def listUsersWithRightsOnAnyFolderShouldIncludeTheUsersOfASubFolderOnly(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.inboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Rfc4314Rights.deserialize("lr")).asAddition(), session)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(Username.of("cedric@linagora.com")).rights(MailboxACL.Rfc4314Rights.deserialize("p")).asAddition(), session)

    assertThat(SFlux.fromPublisher(testee.listUsersWithRightsOnAnyFolder(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(BOB, ANDRE)
    assertThat(SFlux.fromPublisher(testee.listUsersWithRights(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactly(ANDRE)
  }

  @Test
  def removeMemberShouldNotRevokeThePostRightOfAnExtraSender(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin)
    mailboxManager.applyRightsCommand(
      TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Right.Post).asAddition(),
      session)

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.mailboxPath, session)
        .getEntries.get(EntryKey.createUserEntryKey(BOB)))
      .isEqualTo(new MailboxACL.Rfc4314Rights(MailboxACL.Right.Post))
  }

  @Test
  def removeMemberShouldUnSubscribeTeamMailbox(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(SFlux(subscriptionManager.subscriptionsReactive(mailboxManager.createSystemSession(BOB)))
      .collectSeq()
      .block().asJava)
      .doesNotContain(TEAM_MAILBOX_MARKETING.mailboxPath, TEAM_MAILBOX_MARKETING.inboxPath, TEAM_MAILBOX_MARKETING.sentPath,
        TEAM_MAILBOX_MARKETING.mailboxPath("Drafts"), TEAM_MAILBOX_MARKETING.mailboxPath("Outbox"), TEAM_MAILBOX_MARKETING.mailboxPath("Trash"))
  }

  @Test
  def removeMemberShouldNotRevokeOtherMembers(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()
    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .contains(TeamMailboxMember.asMember(ANDRE))
  }

  @Test
  def listMemberShouldReturnEmptyWhenDefault(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def listMemberShouldReturnListMembersHaveRightsWhenSingleMember(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(TeamMailboxMember.asMember(BOB))
  }

  @Test
  def listMemberShouldReturnListMembersHaveRightsWhenSeveralMembers(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(TeamMailboxMember.asMember(BOB), TeamMailboxMember.asMember(ANDRE))
  }

  @Test
  def listMemberShouldThrowWhenTeamMailboxDoesNotExists(): Unit = {
    assertThatThrownBy(()=>SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .isInstanceOf(classOf[TeamMailboxNotFoundException])
  }

  @Test
  def listTeamMailboxesByUserShouldReturnEmptyByDefault(): Unit = {
    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def listTeamMailboxesByUserShouldReturnTeamMailboxesWhichUserIsMemberOf(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(TEAM_MAILBOX_MARKETING)
  }

  @Test
  def listTeamMailboxesByUserShouldNotReturnTeamMailboxWhenUserOnlyHasExtraAclOnSubfolder(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    mailboxManager.applyRightsCommand(
      TEAM_MAILBOX_MARKETING.inboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Right.Lookup, MailboxACL.Right.Read).asAddition(),
      session)

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def listTeamMailboxesByUserShouldNotReturnTeamMailboxWhenUserIsExtraSenderOnly(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val session = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin)
    mailboxManager.applyRightsCommand(
      TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(BOB).rights(MailboxACL.Right.Post).asAddition(),
      session)

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def listTeamMailboxesByUserShouldSkipATeamMailboxWhoseRootFolderIsGone(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_SALES)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_SALES, TeamMailboxMember.asMember(BOB))).block()
    // Dangling membership: the root folder is deleted while sub-folders granting BOB rights remain
    mailboxManager.deleteMailbox(TEAM_MAILBOX_MARKETING.mailboxPath, mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner))

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .containsExactly(TEAM_MAILBOX_SALES)
  }

  @Test
  def listTeamMailboxesByUserShouldNotReturnTeamMailboxesWhichUserIsNotMemberOf(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def userCanBeMemberOfSeveralTeamMailboxes(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_SALES)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_SALES, TeamMailboxMember.asMember(BOB))).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_SALES)
  }

  @Test
  def listTeamMailboxesByDomainShouldReturnEmptyByDefault(): Unit = {
    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(DOMAIN_1)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def listTeamMailboxesByDomainShouldReturnStoredEntriesWhenSingle(): Unit = {
    val saleTeam: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("sale"))
    SMono.fromPublisher(testee.createTeamMailbox(saleTeam)).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(DOMAIN_1)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(saleTeam)
  }

  @Test
  def listTeamMailboxesByDomainShouldReturnStoredEntriesWhenMultiple(): Unit = {
    val saleTeam: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("sale"))
    val marketingTeam: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("marketing"))
    SMono.fromPublisher(testee.createTeamMailbox(saleTeam)).block()
    SMono.fromPublisher(testee.createTeamMailbox(marketingTeam)).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(DOMAIN_1)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(saleTeam, marketingTeam)
  }

  @Test
  def listTeamMailboxesByDomainShouldNotReturnUnRelatedEntries(): Unit = {
    val saleTeam: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("sale"))
    val marketingTeam: TeamMailbox = TeamMailbox(DOMAIN_2, TeamMailboxName("marketing"))
    SMono.fromPublisher(testee.createTeamMailbox(saleTeam)).block()
    SMono.fromPublisher(testee.createTeamMailbox(marketingTeam)).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(DOMAIN_1)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(saleTeam)
  }

  @Test
  def listAllTeamMailboxesShouldReturnStoredEntriesWhenSingle(): Unit = {
    val saleTeam: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("sale"))
    SMono.fromPublisher(testee.createTeamMailbox(saleTeam)).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(DOMAIN_1)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(saleTeam)
  }

  @Test
  def listAllTeamMailboxesShouldReturnAllEntries(): Unit = {
    val saleTeam: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("sale"))
    val marketingTeam: TeamMailbox = TeamMailbox(DOMAIN_2, TeamMailboxName("marketing"))
    SMono.fromPublisher(testee.createTeamMailbox(saleTeam)).block()
    SMono.fromPublisher(testee.createTeamMailbox(marketingTeam)).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes()).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(saleTeam, marketingTeam)
  }

  @Test
  def listMembersShouldReturnCorrectRole(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(ANDRE))).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(TeamMailboxMember.asMember(BOB), TeamMailboxMember.asManager(ANDRE))
  }

  @Test
  def listMembersShouldReturnReaders(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(ANDRE))).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(TeamMailboxMember.asMember(BOB), TeamMailboxMember.asReader(ANDRE))
  }

  @Test
  def listMembersShouldNotReturnAUserWithoutAPositiveEntry(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    setRootEntries("-" + BOB.asString -> "lrsa")

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .isEmpty()
  }

  @ParameterizedTest
  @ValueSource(booleans = Array(true, false))
  def listMembersShouldReturnTheRoleGivenToTheMembersWhateverTheirNegativeEntry(negativeFirst: Boolean): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    val entries = Seq(BOB.asString -> TeamMailboxRepositoryImpl.TEAM_MAILBOX_MEMBER_RIGHTS.serialize(), "-" + BOB.asString -> "lrsa")
    setRootEntries((if (negativeFirst) entries.reverse else entries): _*)

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactly(TeamMailboxMember.asMember(BOB))
  }

  @ParameterizedTest
  @CsvSource(value = Array(
    "lrpstweikxa, , manager",
    "lrpstweikxa, p, manager",
    "lrpstweikxa, a, member",
    "lrpstweikxa, ap, reader",
    "lrpstweikxa, r, ",
    "lr, , reader",
    "p, , ",
    " , lrsa, "))
  def memberRoleShouldTellTheRoleFromThePositiveEntryLessTheNegativeOne(positive: String, negative: String, expected: String): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    setRootEntries(Option(positive).map(BOB.asString -> _).toSeq ++ Option(negative).map("-" + BOB.asString -> _): _*)

    assertThat(SMono(testee.memberRole(TEAM_MAILBOX_MARKETING, BOB)).map(_.value.toString).block())
      .isEqualTo(expected)
  }

  @Test
  def memberRoleShouldBeEmptyForTheAccountsOfTheTeamMailbox(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    SoftAssertions.assertSoftly(softly => Seq(TEAM_MAILBOX_MARKETING.self, TEAM_MAILBOX_MARKETING.admin).foreach(account =>
      softly.assertThat(SMono(testee.memberRole(TEAM_MAILBOX_MARKETING, account)).blockOption().isEmpty).as(account.asString).isTrue))
  }

  @Test
  def memberRoleShouldBeEmptyWhenTheTeamMailboxDoesNotExist(): Unit =
    assertThat(SMono(testee.memberRole(TEAM_MAILBOX_MARKETING, BOB)).blockOption().isEmpty).isTrue

  @Test
  def removeMemberShouldRevokeTheRightsOfAMemberAlsoHoldingANegativeEntry(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val session: MailboxSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    TEAM_MAILBOX_MARKETING.defaultMailboxPaths.foreach(path => mailboxManager.applyRightsCommand(path,
      MailboxACL.command.key(EntryKey.createUserEntryKey(BOB, true)).rights(MailboxACL.Rfc4314Rights.deserialize("lr")).asAddition(), session))

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    SoftAssertions.assertSoftly(softly => TEAM_MAILBOX_MARKETING.defaultMailboxPaths.foreach(path =>
      softly.assertThat(mailboxManager.listRights(path, session).getEntries.get(EntryKey.createUserEntryKey(BOB)))
        .as(path.asString())
        .isNull()))
  }

  private def setRootEntries(entries: (String, String)*): Unit = {
    val acl: JavaMap[EntryKey, MailboxACL.Rfc4314Rights] = new java.util.LinkedHashMap()
    entries.foreach { case (key, rights) => acl.put(EntryKey.deserialize(key), MailboxACL.Rfc4314Rights.deserialize(rights)) }
    mailboxManager.setRights(TEAM_MAILBOX_MARKETING.mailboxPath, new MailboxACL(acl), mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner))
  }

  @Test
  def addReaderShouldOnlyGrantReadRights(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(BOB))).block()
    val bobSession: MailboxSession = mailboxManager.createSystemSession(BOB)

    SoftAssertions.assertSoftly(softly => TEAM_MAILBOX_MARKETING.defaultMailboxPaths.foreach(path =>
      softly.assertThat(sanitizeACL(mailboxManager.listRights(path, bobSession).getEntries, TEAM_MAILBOX_MARKETING))
        .as(path.asString())
        .isEqualTo(JavaMap.of(EntryKey.createUserEntryKey(BOB), MailboxACL.Rfc4314Rights.deserialize("lr")))))
  }

  @Test
  def demoteMemberToReaderShouldRevokeWriteRights(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()

    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(BOB))).block()

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .containsOnly(TeamMailboxMember.asReader(BOB))
      softly.assertThat(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.inboxPath, mailboxManager.createSystemSession(BOB))
          .getEntries.get(EntryKey.createUserEntryKey(BOB)).toString)
        .isEqualTo("lr")
    })
  }

  @Test
  def promoteReaderToMemberShouldSucceed(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(BOB))).block()

    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsOnly(TeamMailboxMember.asMember(BOB))
  }

  @Test
  def listTeamMailboxesByUserShouldReturnTeamMailboxesWhichUserIsReaderOf(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(BOB))).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .containsExactly(TEAM_MAILBOX_MARKETING)
  }

  @Test
  def removeReaderShouldRevokeItsRights(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(BOB))).block()

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
        .isEmpty()
      softly.assertThat(mailboxManager.listRights(TEAM_MAILBOX_MARKETING.inboxPath, mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner))
          .getEntries.containsKey(EntryKey.createUserEntryKey(BOB)))
        .isFalse
    })
  }

  @Test
  def listMembersShouldNotReturnUserWithEmptyRight(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath, MailboxACL.command
      .key(MailboxACL.EntryKey.createUserEntryKey(BOB))
      .rights(MailboxACL.NO_RIGHTS)
      .asReplacement(),
      mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner))

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .doesNotContain(TeamMailboxMember.asMember(BOB))
  }

  @Test
  def listMembersShouldNotReturnUserDoesNotHaveBasicTeamMailboxRights(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath, MailboxACL.command
      .key(MailboxACL.EntryKey.createUserEntryKey(BOB))
      .rights(MailboxACL.Right.Lookup)
      .asReplacement(),
      mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner))

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .doesNotContain(TeamMailboxMember.asMember(BOB))
  }

  private def shareMarketingInboxWithSalesAddress(): MailboxACL = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_SALES)).block()
    val ownerSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.inboxPath, MailboxACL.command
      .key(EntryKey.createUserEntryKey(TEAM_MAILBOX_SALES.self))
      .rights(MailboxACL.Right.Lookup, MailboxACL.Right.Read)
      .asAddition(),
      ownerSession)
    mailboxManager.listRights(TEAM_MAILBOX_MARKETING.inboxPath, ownerSession)
  }

  private def marketingInboxAcl(): MailboxACL =
    mailboxManager.listRights(TEAM_MAILBOX_MARKETING.inboxPath, mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner))

  @Test
  def deleteTeamMailboxShouldNotDeleteAFolderOfAnotherTeamSharedWithItsAddress(): Unit = {
    shareMarketingInboxWithSalesAddress()

    SMono.fromPublisher(testee.deleteTeamMailbox(TEAM_MAILBOX_SALES)).block()

    assertThat(SMono.fromPublisher(mailboxManager.mailboxExists(TEAM_MAILBOX_MARKETING.inboxPath,
      mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner))).block())
      .isTrue
  }

  @Test
  def addMemberShouldNotChangeTheRightsOnAFolderOfAnotherTeamSharedWithItsAddress(): Unit = {
    val aclBefore = shareMarketingInboxWithSalesAddress()

    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_SALES, TeamMailboxMember.asManager(BOB))).block()

    assertThat(marketingInboxAcl()).isEqualTo(aclBefore)
  }

  @Test
  def removeMemberShouldNotChangeTheRightsOnAFolderOfAnotherTeamSharedWithItsAddress(): Unit = {
    shareMarketingInboxWithSalesAddress()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_SALES, TeamMailboxMember.asMember(BOB))).block()
    val aclBefore = marketingInboxAcl()

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_SALES, BOB)).block()

    assertThat(marketingInboxAcl()).isEqualTo(aclBefore)
  }

  @Test
  def addMemberShouldNotGrantRightsOnTheFoldersOfATeamWhoseNameHasItAsPrefix(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val marketing2 = TeamMailbox(DOMAIN_1, TeamMailboxName("marketing2"))
    SMono.fromPublisher(testee.createTeamMailbox(marketing2)).block()

    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(marketing2)).collectSeq().block().asJava)
      .isEmpty()
  }

  private val TEAM_MAILBOX_RENAMED: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName("communication"))

  @Test
  def renameTeamMailboxShouldMoveTheFolders(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.mailboxPath("custom"), ownerSession)

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    assertThat(mailboxManager.list(ownerSession))
      .containsExactlyInAnyOrderElementsOf((TEAM_MAILBOX_RENAMED.defaultMailboxPaths :+ TEAM_MAILBOX_RENAMED.mailboxPath("custom")).asJava)
  }

  @Test
  def renameTeamMailboxShouldKeepTheMailboxIds(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    val inboxId = mailboxManager.getMailbox(TEAM_MAILBOX_MARKETING.inboxPath, ownerSession).getId

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    assertThat(mailboxManager.getMailbox(TEAM_MAILBOX_RENAMED.inboxPath, ownerSession).getId)
      .isEqualTo(inboxId)
  }

  @Test
  def renameTeamMailboxShouldKeepTheMembers(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(ANDRE))).block()

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_RENAMED)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(TeamMailboxMember.asManager(BOB), TeamMailboxMember.asReader(ANDRE))
  }

  @Test
  def renameTeamMailboxShouldUpdateTheTeamMailboxesOfTheMembers(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(BOB)).collectSeq().block().asJava)
      .containsOnly(TEAM_MAILBOX_RENAMED)
  }

  @Test
  def renameTeamMailboxShouldRemoveTheOldTeamMailbox(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(SMono.fromPublisher(testee.exists(TEAM_MAILBOX_MARKETING)).block()).isFalse
      softly.assertThat(SMono.fromPublisher(testee.exists(TEAM_MAILBOX_RENAMED)).block()).isTrue
      softly.assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(DOMAIN_1)).collectSeq().block().asJava)
        .containsOnly(TEAM_MAILBOX_RENAMED)
    })
  }

  @Test
  def renameTeamMailboxShouldReplaceTheRightsOfTheTeamAddress(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    SoftAssertions.assertSoftly(softly => TEAM_MAILBOX_RENAMED.defaultMailboxPaths.foreach(path => {
      val entries = mailboxManager.listRights(path, ownerSession).getEntries
      softly.assertThat(entries.get(EntryKey.createUserEntryKey(TEAM_MAILBOX_RENAMED.self))).as(path.asString()).isEqualTo(MailboxACL.FULL_RIGHTS)
      softly.assertThat(entries.containsKey(EntryKey.createUserEntryKey(TEAM_MAILBOX_MARKETING.self))).as(path.asString()).isFalse
    }))
  }

  @Test
  def renameTeamMailboxShouldKeepTheExtraSenders(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val ownerSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    mailboxManager.applyRightsCommand(TEAM_MAILBOX_MARKETING.mailboxPath,
      MailboxACL.command().forUser(ANDRE).rights(MailboxACL.Right.Post).asAddition(), ownerSession)

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    assertThat(mailboxManager.listRights(TEAM_MAILBOX_RENAMED.mailboxPath, ownerSession).getEntries.get(EntryKey.createUserEntryKey(ANDRE)))
      .isEqualTo(new MailboxACL.Rfc4314Rights(MailboxACL.Right.Post))
  }

  @Test
  def renameTeamMailboxShouldMoveTheSubscriptionsOfTheMembers(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val bobSession = mailboxManager.createSystemSession(BOB)
    subscriptionManager.unsubscribe(bobSession, TEAM_MAILBOX_MARKETING.mailboxPath(DefaultMailboxes.TRASH))

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    assertThat(SFlux(subscriptionManager.subscriptionsReactive(bobSession)).collectSeq().block().asJava)
      .containsExactlyInAnyOrderElementsOf(TEAM_MAILBOX_RENAMED.defaultMailboxPaths
        .filter(path => !path.equals(TEAM_MAILBOX_RENAMED.mailboxPath(DefaultMailboxes.TRASH))).asJava)
  }

  @Test
  def renameTeamMailboxShouldNotImpactOtherTeamMailboxWhenPrefixes(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val marketing2 = TeamMailbox(DOMAIN_1, TeamMailboxName("marketing2"))
    SMono.fromPublisher(testee.createTeamMailbox(marketing2)).block()

    SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block()

    assertThat(SFlux.fromPublisher(testee.listTeamMailboxes(DOMAIN_1)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(TEAM_MAILBOX_RENAMED, marketing2)
  }

  @Test
  def renameTeamMailboxShouldFailWhenNotFound(): Unit =
    assertThatThrownBy(() => SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_RENAMED)).block())
      .isInstanceOf(classOf[TeamMailboxNotFoundException])

  @Test
  def renameTeamMailboxShouldFailWhenTheNewNameIsAlreadyUsed(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_SALES)).block()

    assertThatThrownBy(() => SMono.fromPublisher(testee.renameTeamMailbox(TEAM_MAILBOX_MARKETING, TEAM_MAILBOX_SALES)).block())
      .isInstanceOf(classOf[TeamMailboxNameConflictException])
    assertThat(SMono.fromPublisher(testee.exists(TEAM_MAILBOX_MARKETING)).block()).isTrue
  }
}

object TeamMailboxCallbackNoop {
  val asSet: JavaSet[TeamMailboxCallback] = JavaSet.of(new TeamMailboxCallbackNoop)
}

class TeamMailboxCallbackNoop extends TeamMailboxCallback {
  override def teamMailboxAdded(teamMailbox: TeamMailbox): Publisher[Void] = SMono.empty

  override def teamMailboxRemoved(teamMailbox: TeamMailbox): Publisher[Void] = SMono.empty
}

class TeamMailboxRepositoryTest extends TeamMailboxRepositoryContract {
  override def testee: TeamMailboxRepository = teamMailboxRepositoryImpl

  override def mailboxManager: MailboxManager = inMemoryMailboxManager

  var teamMailboxRepositoryImpl: TeamMailboxRepositoryImpl = _
  var inMemoryMailboxManager: InMemoryMailboxManager = _
  var subscriptionManager: SubscriptionManager = _

  @BeforeEach
  def setUp(): Unit = {
    val resource: InMemoryIntegrationResources = InMemoryIntegrationResources.defaultResources()
    inMemoryMailboxManager = resource.getMailboxManager
    subscriptionManager = new StoreSubscriptionManager(resource.getMailboxManager.getMapperFactory, resource.getMailboxManager.getMapperFactory, resource.getMailboxManager.getEventBus)
    teamMailboxRepositoryImpl = new TeamMailboxRepositoryImpl(inMemoryMailboxManager, subscriptionManager, resource.getMailboxManager.getMapperFactory, TeamMailboxCallbackNoop.asSet)
  }

  // A repository whose rights changes on the team INBOX fail: an addition or a removal stops half way
  private def failingOnInbox(): TeamMailboxRepository =
    interceptingInbox("applyRightsCommandReactive", () => throw new RuntimeException("Simulated failure"))

  // A repository running an action before each call of the method on the team INBOX
  private def interceptingInbox(methodName: String, action: () => Unit): TeamMailboxRepository = {
    val intercepting = java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader, Array(classOf[MailboxManager]),
      (_, method, args) =>
        if (method.getName.equals(methodName) && TEAM_MAILBOX_MARKETING.inboxPath.equals(args(0))) {
          SMono.fromCallable(() => action())
            .`then`(SMono(method.invoke(inMemoryMailboxManager, args: _*).asInstanceOf[Publisher[AnyRef]]))
            .asJava()
        } else {
          try method.invoke(inMemoryMailboxManager, (if (args == null) Array.empty[AnyRef] else args): _*)
          catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        }).asInstanceOf[MailboxManager]
    new TeamMailboxRepositoryImpl(intercepting, subscriptionManager, inMemoryMailboxManager.getMapperFactory, TeamMailboxCallbackNoop.asSet)
  }

  @Test
  def aMemberBeingRemovedShouldNotCreateFoldersUnderTheRoot(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val latePath = TEAM_MAILBOX_MARKETING.mailboxPath("late")

    SMono.fromPublisher(interceptingInbox("applyRightsCommandReactive", () =>
      assertThatThrownBy(() => inMemoryMailboxManager.createMailbox(latePath, inMemoryMailboxManager.createSystemSession(BOB)))
        .isInstanceOf(classOf[MailboxException]))
      .removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(inMemoryMailboxManager.list(inMemoryMailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)))
      .doesNotContain(latePath)
  }

  @Test
  def removeMemberShouldRevokeTheRightsOnAFolderCreatedMeanwhile(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()
    val ownerSession = inMemoryMailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    val latePath = TEAM_MAILBOX_MARKETING.mailboxPath("late")

    // The creation was accepted before the removal, and ends once the folders were listed
    SMono.fromPublisher(interceptingInbox("applyRightsCommandReactive", () => {
      inMemoryMailboxManager.createMailbox(latePath, ownerSession)
      inMemoryMailboxManager.applyRightsCommand(latePath,
        MailboxACL.command.forUser(BOB).rights(TeamMailboxRepositoryImpl.TEAM_MAILBOX_MEMBER_RIGHTS).asAddition(), ownerSession)
    }).removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    assertThat(inMemoryMailboxManager.listRights(latePath, ownerSession).getEntries)
      .doesNotContainKey(EntryKey.createUserEntryKey(BOB))
    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def deleteTeamMailboxShouldDeleteAFolderCreatedMeanwhile(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    val ownerSession = inMemoryMailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)

    SMono.fromPublisher(interceptingInbox("deleteMailboxReactive", () =>
      inMemoryMailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.mailboxPath("late"), ownerSession))
      .deleteTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    assertThat(inMemoryMailboxManager.list(ownerSession)).isEmpty()
  }

  @Test
  def addMemberFailingHalfWayShouldNotMakeAMemberYet(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()

    assertThatThrownBy(() => SMono.fromPublisher(failingOnInbox().addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block())
      .hasMessageContaining("Simulated failure")

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def removeMemberFailingHalfWayShouldNotTellAMemberIsAReader(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    assertThatThrownBy(() => SMono.fromPublisher(failingOnInbox().removeMember(TEAM_MAILBOX_MARKETING, BOB)).block())
      .hasMessageContaining("Simulated failure")

    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsExactly(TeamMailboxMember.asMember(BOB))
  }

  @Test
  def removeMemberFailingHalfWayShouldBeCompletedByTheNextRemoval(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(BOB))).block()

    assertThatThrownBy(() => SMono.fromPublisher(failingOnInbox().removeMember(TEAM_MAILBOX_MARKETING, BOB)).block())
      .hasMessageContaining("Simulated failure")
    assertThat(SFlux.fromPublisher(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava)
      .containsOnly(TeamMailboxMember.asManager(BOB))

    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, BOB)).block()

    val ownerSession = inMemoryMailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    assertThat(SFlux.fromIterable(TEAM_MAILBOX_MARKETING.defaultMailboxPaths)
        .filter(path => inMemoryMailboxManager.listRights(path, ownerSession).getEntries.containsKey(EntryKey.createUserEntryKey(BOB)))
        .collectSeq()
        .block().asJava)
      .isEmpty()
  }

  @Test
  def concurrentChangesOfAMembershipShouldBeSettledByTheNextOne(): Unit = {
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    mailboxManager.createMailbox(TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2"), mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.admin))
    val ownerSession = mailboxManager.createSystemSession(TEAM_MAILBOX_MARKETING.owner)
    val customFolders = Seq(TEAM_MAILBOX_MARKETING.mailboxPath("sub1"), TEAM_MAILBOX_MARKETING.mailboxPath("sub1.sub2"))
    val allFolders = TEAM_MAILBOX_MARKETING.defaultMailboxPaths ++ customFolders
    val rightsOf = (path: MailboxPath) => mailboxManager.listRights(path, ownerSession).getEntries.get(EntryKey.createUserEntryKey(ANDRE))
    val changes: Seq[() => Publisher[Void]] = Seq(
      () => testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE)),
      () => testee.removeMember(TEAM_MAILBOX_MARKETING, ANDRE),
      () => testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asReader(ANDRE)),
      () => testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asManager(ANDRE)))
    def race(): Unit = SFlux.fromIterable(Seq.fill(5)(changes).flatten)
      .flatMap(change => SMono.fromPublisher(change()).subscribeOn(Schedulers.boundedElastic()).onErrorResume(_ => SMono.empty), 16)
      .`then`()
      .block()

    race()
    SMono.fromPublisher(testee.removeMember(TEAM_MAILBOX_MARKETING, ANDRE)).block()
    assertThat(allFolders.filter(path => rightsOf(path) != null).asJava).isEmpty()

    race()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(ANDRE))).block()
    SoftAssertions.assertSoftly(softly => {
      TEAM_MAILBOX_MARKETING.defaultMailboxPaths.foreach(path => softly.assertThat(rightsOf(path)).as(path.asString())
        .isEqualTo(TeamMailboxRepositoryImpl.TEAM_MAILBOX_MEMBER_RIGHTS))
      customFolders.foreach(path => softly.assertThat(rightsOf(path)).as(path.asString())
        .isEqualTo(TeamMailboxRepositoryImpl.TEAM_MAILBOX_MEMBER_RIGHTS.union(new MailboxACL.Rfc4314Rights(MailboxACL.Right.DeleteMailbox))))
    })
  }

  @Test
  def teamMailboxMigrationShouldWork(): Unit = {
    // GIVEN a team mailbox
    SMono.fromPublisher(testee.createTeamMailbox(TEAM_MAILBOX_MARKETING)).block()
    SMono.fromPublisher(testee.addMember(TEAM_MAILBOX_MARKETING, TeamMailboxMember.asMember(BOB))).block()

    SMono.fromPublisher(new MailboxUsernameChangeTaskStep(inMemoryMailboxManager, subscriptionManager).changeUsername(BOB, ANDRE)).block()
    SMono.fromPublisher(new ACLUsernameChangeTaskStep(inMemoryMailboxManager, subscriptionManager).changeUsername(BOB, ANDRE)).block()

    SoftAssertions.assertSoftly(softly => {
      // Member of the team mailbox is changed
      softly.assertThat(SFlux(testee.listTeamMailboxes()).collectSeq().block().asJava).containsOnly(TEAM_MAILBOX_MARKETING)
      softly.assertThat(SFlux(testee.listMembers(TEAM_MAILBOX_MARKETING)).collectSeq().block().asJava).containsOnly(TeamMailboxMember.asMember(ANDRE))

      // Old member no longer see the team mailbox
      softly.assertThat(inMemoryMailboxManager.search(MailboxQuery.builder().matchesAllMailboxNames().build(),
            inMemoryMailboxManager.createSystemSession(BOB)).collectList()
          .block())
        .noneMatch(mailbox => mailbox.getMailbox.getNamespace.equals(TEAM_MAILBOX_NAMESPACE))

      // new user sees the team mailbox
      softly.assertThat(inMemoryMailboxManager.search(MailboxQuery.builder().matchesAllMailboxNames().build(),
            inMemoryMailboxManager.createSystemSession(ANDRE)).collectList()
          .block())
        .anyMatch(mailbox => mailbox.getMailbox.getNamespace.equals(TEAM_MAILBOX_NAMESPACE))
    })
  }
}
