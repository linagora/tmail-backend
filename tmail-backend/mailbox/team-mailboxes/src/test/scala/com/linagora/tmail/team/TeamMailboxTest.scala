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

import java.util.Optional

import com.linagora.tmail.team.TeamMailboxNameLiterals.given
import com.linagora.tmail.team.TeamMailboxRepositoryContract.{DOMAIN_1, TEAM_MAILBOX_DOMAIN_1}
import eu.timepit.refined.auto._
import org.apache.james.core.{Domain, MailAddress}
import org.apache.james.mailbox.model.{MailboxPath, QuotaRoot}
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

import scala.jdk.OptionConverters._

class TeamMailboxTest {

  @Test
  def fromMailboxPathShouldReturnNoneWhenNamespaceInvalid(): Unit = {
    assertThat(TeamMailbox.from(new MailboxPath("namespace123", TEAM_MAILBOX_DOMAIN_1, "sales")).toJava)
      .isEmpty
  }

  @Test
  def fromMailboxPathShouldReturnNoneWhenNameInvalid(): Unit = {
    assertThat(TeamMailbox.from(new MailboxPath("namespace123", TEAM_MAILBOX_DOMAIN_1, "sales.")).toJava)
      .isEmpty
  }

  @Test
  def fromMailboxPathShouldReturnTeamMailboxWhenValid(): Unit = {
    assertThat(TeamMailbox.from(new MailboxPath("#TeamMailbox", TEAM_MAILBOX_DOMAIN_1, "sales")).toJava)
      .contains(TeamMailbox(DOMAIN_1, TeamMailboxName("sales")))
  }

  @Test
  def fromMailboxPathShouldReturnTeamMailboxWhenValidSubMailbox(): Unit = {
    assertThat(TeamMailbox.from(new MailboxPath("#TeamMailbox", TEAM_MAILBOX_DOMAIN_1, "sales.INBOX")).toJava)
      .contains(TeamMailbox(DOMAIN_1, TeamMailboxName("sales")))
  }

  @Test
  def quotaRootShouldReturnDesiredValue(): Unit = {
    assertThat(TeamMailbox(DOMAIN_1, TeamMailboxName("sales")).quotaRoot)
      .isEqualTo(QuotaRoot.quotaRoot("#TeamMailbox&sales@linagora.com", Optional.of(Domain.of("linagora.com"))))
  }

  @Test
  def asTeamMailboxMailAddressShouldReturnTeamMailboxWhenValid(): Unit = {
    assertThat(TeamMailbox.asTeamMailbox(new MailAddress("sales@linagora.com")).toJava)
      .contains(TeamMailbox(Domain.of("linagora.com"), TeamMailboxName("sales")))
  }

  @Test
  def asTeamMailboxMailAddressShouldReturnEmptyWhenInvalid(): Unit = {
    assertThat(TeamMailbox.asTeamMailbox(new MailAddress("sales.invaalid@linagora.com")).toJava)
      .isEmpty
  }

  @Test
  def teamMailboxNameShouldRejectTheSystemAccountNames(): Unit = {
    assertThat(TeamMailboxName.fromString("team-mailbox").isLeft).isTrue
    assertThat(TeamMailboxName.fromString("team-mailbox-admin").isLeft).isTrue
    assertThat(TeamMailboxName.fromString("Team-Mailbox-Admin").isLeft).isTrue
  }

  @Test
  def teamMailboxNameShouldAcceptANameStartingLikeASystemAccount(): Unit = {
    assertThat(TeamMailboxName.fromString("team-mailbox-sales").isRight).isTrue
  }

  @Test
  def teamMailboxNameShouldBeLowerCased(): Unit = {
    assertThat(TeamMailboxName.fromString("SaLeS").map(_.asString()).toOption.toJava)
      .contains("sales")
    assertThat(TeamMailbox.asTeamMailbox(new MailAddress("SALES@linagora.com")).toJava)
      .contains(TeamMailbox(Domain.of("linagora.com"), TeamMailboxName("sales")))
  }

  @Test
  def teamMailboxNameShouldRejectNonAsciiCharactersLowerCasedToAscii(): Unit = {
    // KELVIN SIGN is lower cased to 'k'
    assertThat(TeamMailboxName.fromString("\u212Aey").isLeft).isTrue
  }

  @Test
  def teamMailboxNameShouldRejectALeadingHash(): Unit = {
    assertThat(TeamMailboxName.fromString("#hash").isLeft).isTrue
  }

  @Test
  def teamMailboxNameShouldAcceptAHashAfterTheFirstCharacter(): Unit = {
    assertThat(TeamMailboxName.fromString("sales#1").isRight).isTrue
  }

  @Test
  def teamMailboxNameShouldAccept190Characters(): Unit = {
    assertThat(TeamMailboxName.fromString("x" * 190).isRight).isTrue
  }

  @Test
  def teamMailboxNameShouldRejectMoreThan190Characters(): Unit = {
    assertThat(TeamMailboxName.fromString("x" * 191).isLeft).isTrue
  }

  @Test
  def defaultMailboxPathsOfTheLongestTeamMailboxNameShouldFitIntoTheMailboxNameLimit(): Unit = {
    val teamMailbox: TeamMailbox = TeamMailbox(DOMAIN_1, TeamMailboxName.fromString("x" * 190).toOption.get)
    assertThat(teamMailbox.defaultMailboxPaths.map(_.getName.length).max).isEqualTo(200)
  }

  @Test
  def mailboxPathTeamMailboxShouldRespectAsStringMethod(): Unit = {
    val teamMailbox: TeamMailbox = TeamMailbox.from(new MailboxPath("#TeamMailbox", TEAM_MAILBOX_DOMAIN_1, "sales")).get
    assertThat(teamMailbox.mailboxPath.asString())
      .isEqualTo("#TeamMailbox:team-mailbox@linagora.com:sales")
    assertThat(teamMailbox.inboxPath.asString())
      .isEqualTo("#TeamMailbox:team-mailbox@linagora.com:sales.INBOX")
    assertThat(teamMailbox.sentPath.asString())
      .isEqualTo("#TeamMailbox:team-mailbox@linagora.com:sales.Sent")
  }

}
