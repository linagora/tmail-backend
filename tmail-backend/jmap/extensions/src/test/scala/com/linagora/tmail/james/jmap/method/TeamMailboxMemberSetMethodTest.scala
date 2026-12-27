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
  private val FOREIGNER: Username = Username.of("foreigner@other.tld")
  private val TEAM_MAILBOX: TeamMailbox = TeamMailbox(Domain.of("domain.tld"), TeamMailboxName(TeamMailboxName.validate("hiring").fold(throw _, identity)))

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

  @Test
  def shouldReportAUserOfAnotherDomainAsUnknownWithoutLookingForThem(): Unit = {
    assertThat(add(FOREIGNER, TeamMailboxMember.asManager(BOB)))
      .contains("Some users do not exist in the system: foreigner@other.tld")

    verifyNoInteractions(usersRepository)
    verify(teamMailboxRepository, never()).addMember(any(), any())
  }

  @Test
  def shouldLookForAPresentMemberOfAnotherDomain(): Unit = {
    when(teamMailboxRepository.addMember(any(), any())).thenReturn(SMono.empty)
    when(usersRepository.containsReactive(FOREIGNER)).thenReturn(Mono.just(true))

    assertThat(add(FOREIGNER, TeamMailboxMember.asManager(BOB), TeamMailboxMember.asMember(FOREIGNER)))
      .doesNotContain("Some users do not exist in the system")
  }

  @Test
  def shouldRemoveAUserOfAnotherDomainWhoIsNotAMemberWithoutLookingForThem(): Unit = {
    when(teamMailboxRepository.removeMember(any(), any())).thenReturn(SMono.empty)

    assertThat(set(FOREIGNER, None, TeamMailboxMember.asManager(BOB)))
      .doesNotContain("Some users do not exist in the system")

    verifyNoInteractions(usersRepository)
    verify(teamMailboxRepository).removeMember(TEAM_MAILBOX, FOREIGNER)
  }

  private def addUnknownUser(presentMember: TeamMailboxMember): String = {
    when(usersRepository.containsReactive(UNKNOWN)).thenReturn(Mono.just(false))
    add(UNKNOWN, presentMember)
  }

  private def add(addedUser: Username, presentMembers: TeamMailboxMember*): String =
    set(addedUser, Some(TeamMailboxMemberRoleDTO("member")), presentMembers: _*)

  private def set(user: Username, role: Option[TeamMailboxMemberRoleDTO], presentMembers: TeamMailboxMember*): String = {
    when(teamMailboxRepository.listMembers(TEAM_MAILBOX)).thenReturn(SFlux.fromIterable(presentMembers))
    when(teamMailboxRepository.memberRole(TEAM_MAILBOX, BOB)).thenReturn(SMono.justOrEmpty(presentMembers.find(_.username.equals(BOB)).map(_.role)))

    val request = TeamMailboxMemberSetRequest(AccountId.from(BOB).toOption.get,
      Map(TeamMailboxNameDTO(TEAM_MAILBOX.asString()) -> Map(TeamMailboxMemberName(user.asString()) -> role)))
    val invocation = InvocationWithContext(Invocation(MethodName("TeamMailboxMember/set"), Arguments(Json.obj()), MethodCallId("c1")),
      ProcessingContext(Map(), Map()))

    val response = SMono(testee.doProcess(Set(), invocation, MailboxSessionUtil.create(BOB), request)).block()
    Json.stringify(response.invocation.arguments.value)
  }
}
