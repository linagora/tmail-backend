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

package com.linagora.tmail.james.jmap.model

import com.linagora.tmail.james.jmap.json.EmailSendSerializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import play.api.libs.json.Json

class EmailSendRequestTest {
  @Test
  def validateShouldAcceptReferencesToTheCreations(): Unit = {
    val emailSendRequest: EmailSendRequest = request(update = Seq("#c2", "#c1"), destroy = Seq("#c1", "#c1", "#c2"))

    assertThat(emailSendRequest.validate).isEqualTo(Right(emailSendRequest))
  }

  @Test
  def validateShouldRejectTheFirstUnknownReference(): Unit =
    assertThat(errorOf(request(update = Seq("#c1"), destroy = Seq("#c2", "#unknown1", "#unknown2"))))
      .isEqualTo("#unknown1 cannot be referenced in current method call")

  @Test
  def validateShouldRejectTheUpdatesBeforeTheDestructions(): Unit =
    assertThat(errorOf(request(update = Seq("#c1", "#unknown1"), destroy = Seq("#unknown2"))))
      .isEqualTo("#unknown1 cannot be referenced in current method call")

  @Test
  def validateShouldRejectAnIdThatIsNotAReference(): Unit =
    assertThat(errorOf(request(update = Seq(), destroy = Seq("c1"))))
      .isEqualTo("c1 cannot be retrieved as storage for Email/send is not yet implemented")

  private def errorOf(request: EmailSendRequest): String =
    request.validate.left.toOption.get.getMessage

  private def request(update: Seq[String], destroy: Seq[String]): EmailSendRequest =
    EmailSendSerializer.deserializeEmailSendRequest(Json.obj(
      "accountId" -> "29883977c13473ae7cb7678ef767cbfbaffc8a44a6e463d971d23a65c1dc4af6",
      "create" -> Json.obj("c1" -> Json.obj(), "c2" -> Json.obj()),
      "onSuccessUpdateEmail" -> Json.toJson(update.map(id => id -> Json.obj()).toMap),
      "onSuccessDestroyEmail" -> destroy)).get
}
