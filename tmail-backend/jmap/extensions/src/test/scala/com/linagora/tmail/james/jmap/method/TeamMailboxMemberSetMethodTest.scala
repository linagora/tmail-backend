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

package com.linagora.tmail.james.jmap.method

import com.linagora.tmail.james.jmap.CheckedRefined.given
import com.linagora.tmail.james.jmap.model.{TeamMailboxMemberName, TeamMailboxMemberRoleDTO, TeamMailboxMemberSetRequest, TeamMailboxNameDTO}
import com.linagora.tmail.team.{TeamMailbox, TeamMailboxMember, TeamMailboxName, TeamMailboxRepository}
import com.linagora.tmail.team.TeamMailboxNameLiterals.given
import eu.timepit.refined.auto._
import org.apache.james.core.{Domain, Username}
import org.apache.james.jmap.core.Invocation.{Arguments, MethodCallId, MethodName}
import org.apache.james.jmap.core.{AccountId, Invocation}
import org.apache.james.jmap.method.InvocationWithContext
import org.apache.james.jmap.routes.ProcessingContext
import org.apache.james.mailbox.MailboxSessionUtil
import org.apache.james.user.api.UsersRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.{mock, never, verify, verifyNoInteractions, when}
import play.api.libs.json.Json
import reactor.core.publisher.Mono
import reactor.core.scala.publisher.{SFlux, SMono}

class TeamMailboxMemberSetMethodTest {
  private val BOB: Username = Username.of("bob@domain.tld")
  private val ANDRE: Username = Username.of("andre@domain.tld")
  private val UNKNOWN: Username = Username.of("unknown@domain.tld")
  private val TEAM_MAILBOX: TeamMailbox = TeamMailbox(Domain.of("domain.tld"), TeamMailboxName("hiring"))

  private val teamMailboxRepository: TeamMailboxRepository = mock(classOf[TeamMailboxRepository])
  private val usersRepository: UsersRepository = mock(classOf[UsersRepository])
  private val testee: TeamMailboxMemberSetMethod = new TeamMailboxMemberSetMethod(teamMailboxRepository, usersRepository, null, null, null, null)

  @Test
  def shouldNotLookForTheUsersWhenNotMemberOfTheTeamMailbox(): Unit = {
    assertThat(addUnknownUser(TeamMailboxMember.asManager(ANDRE)))
      .contains("Team mailbox is not found or not a member of the mailbox")

    verifyNoInteractions(usersRepository)
  }

  @Test
  def shouldNotLookForTheUsersWhenNotManagerOfTheTeamMailbox(): Unit = {
    assertThat(addUnknownUser(TeamMailboxMember.asMember(BOB)))
      .contains("Not manager of teamMailbox hiring@domain.tld")

    verifyNoInteractions(usersRepository)
  }

  @Test
  def shouldListTheUnknownUsersToAManager(): Unit = {
    assertThat(addUnknownUser(TeamMailboxMember.asManager(BOB)))
      .contains("Some users do not exist in the system: unknown@domain.tld")

    verify(teamMailboxRepository, never()).addMember(any(), any())
  }

  private def addUnknownUser(presentMember: TeamMailboxMember): String = {
    when(teamMailboxRepository.listMembers(TEAM_MAILBOX)).thenReturn(SFlux.just(presentMember))
    when(teamMailboxRepository.memberRole(TEAM_MAILBOX, BOB)).thenReturn(SMono.justOrEmpty(Some(presentMember).filter(_.username.equals(BOB)).map(_.role)))
    when(usersRepository.containsReactive(UNKNOWN)).thenReturn(Mono.just(false))

    val request = TeamMailboxMemberSetRequest(AccountId.from(BOB).toOption.get,
      Map(TeamMailboxNameDTO(TEAM_MAILBOX.asString()) -> Map(TeamMailboxMemberName(UNKNOWN.asString()) -> Some(TeamMailboxMemberRoleDTO("member")))))
    val invocation = InvocationWithContext(Invocation(MethodName("TeamMailboxMember/set"), Arguments(Json.obj()), MethodCallId("c1")),
      ProcessingContext(Map(), Map()))

    val response = SMono(testee.doProcess(Set(), invocation, MailboxSessionUtil.create(BOB), request)).block()
    Json.stringify(response.invocation.arguments.value)
  }
}
