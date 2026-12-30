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

package com.linagora.tmail.james.jmap.team.mailboxes

import com.linagora.tmail.james.jmap.contact.{ContactFields, EmailAddressContact, EmailAddressContactSearchEngine}
import com.linagora.tmail.team.TeamMailbox
import org.apache.commons.lang3.NotImplementedException
import org.apache.james.core.{Domain, MailAddress}
import org.assertj.core.api.Assertions.{assertThatCode, assertThatThrownBy}
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.{mock, when}
import reactor.core.publisher.Mono
import reactor.core.scala.publisher.SMono

class TeamMailboxAutocompleteCallbackTest {
  private val MARKETING: TeamMailbox = TeamMailbox.fromJava(Domain.of("linagora.com"), "marketing").get

  private val contactSearchEngine: EmailAddressContactSearchEngine = mock(classOf[EmailAddressContactSearchEngine])
  private val testee: TeamMailboxAutocompleteCallback = new TeamMailboxAutocompleteCallback(contactSearchEngine)

  @Test
  def teamMailboxAddedShouldSucceedWhenAutocompleteIsDisabled(): Unit = {
    indexFailsWith(new NotImplementedException())

    assertThatCode(() => SMono(testee.teamMailboxAdded(MARKETING)).block())
      .doesNotThrowAnyException()
  }

  @Test
  def teamMailboxRemovedShouldSucceedWhenAutocompleteIsDisabled(): Unit = {
    deleteFailsWith(new NotImplementedException())

    assertThatCode(() => SMono(testee.teamMailboxRemoved(MARKETING)).block())
      .doesNotThrowAnyException()
  }

  @Test
  def teamMailboxAddedShouldPropagateOtherErrors(): Unit = {
    indexFailsWith(new IllegalStateException())

    assertThatThrownBy(() => SMono(testee.teamMailboxAdded(MARKETING)).block())
      .isInstanceOf(classOf[IllegalStateException])
  }

  @Test
  def teamMailboxRemovedShouldPropagateOtherErrors(): Unit = {
    deleteFailsWith(new IllegalStateException())

    assertThatThrownBy(() => SMono(testee.teamMailboxRemoved(MARKETING)).block())
      .isInstanceOf(classOf[IllegalStateException])
  }

  private def indexFailsWith(error: Throwable): Unit =
    when(contactSearchEngine.index(any[Domain](), any[ContactFields]()))
      .thenReturn(Mono.error[EmailAddressContact](error))

  private def deleteFailsWith(error: Throwable): Unit =
    when(contactSearchEngine.delete(any[Domain](), any[MailAddress]()))
      .thenReturn(Mono.error[Void](error))
}
