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

import java.nio.charset.StandardCharsets.US_ASCII

import com.linagora.tmail.james.jmap.model.{EmailSendCreationRequestInvalidException, MimeMessageSourceImpl}
import org.apache.james.server.core.MimeMessageWrapper
import org.assertj.core.api.Assertions.{assertThat, assertThatThrownBy}
import org.junit.jupiter.api.Test

class EmailSendMethodTest {
  private def message(headers: String): MimeMessageWrapper =
    new MimeMessageWrapper(MimeMessageSourceImpl("message", (headers + "\r\nhi\r\n").getBytes(US_ASCII)))

  @Test
  def validateHeaderFieldsShouldRefuseAHeaderBlockHoldingABareCarriageReturn(): Unit =
    // jakarta.mail ends the header block after "X-Note: a\r": the Sender field mime4j reads would not be checked
    assertThatThrownBy(() => EmailSendMethod.validateHeaderFields(message("To: carol@other.tld\r\nFrom: bob@domain.tld\r\n"
      + "X-Note: a\r\r\nSender: eve@other.tld\r\nSubject: hello\r\n")).block())
      .hasCauseInstanceOf(classOf[EmailSendCreationRequestInvalidException])

  @Test
  def validateHeaderFieldsShouldAcceptCrLfHeaders(): Unit = {
    val mimeMessage = message("To: carol@other.tld\r\nFrom: bob@domain.tld\r\nSubject: hello\r\n")
    assertThat(EmailSendMethod.validateHeaderFields(mimeMessage).block()).isSameAs(mimeMessage)
  }
}
