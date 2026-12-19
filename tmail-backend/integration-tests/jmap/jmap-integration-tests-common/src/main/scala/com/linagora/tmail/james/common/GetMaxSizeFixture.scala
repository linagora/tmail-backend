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

package com.linagora.tmail.james.common

import io.netty.handler.codec.http.HttpHeaderNames.ACCEPT
import io.restassured.RestAssured.`given`
import org.apache.http.HttpStatus.SC_OK
import org.apache.james.jmap.rfc8621.contract.Fixture.ACCEPT_RFC8621_VERSION_HEADER
import org.hamcrest.Matchers.equalTo

object GetMaxSizeFixture {
  private val DEFAULT_GET_MAX_SIZE: Int = 500

  def assertMoreIdsThanGetMaxSizeAreRejected(methodName: String, capability: String, accountId: String): Unit =
    `given`
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail", "$capability"],
           |  "methodCalls": [
           |    ["$methodName", {"accountId": "$accountId", "ids": [${ids(DEFAULT_GET_MAX_SIZE)}]}, "c1"],
           |    ["$methodName", {"accountId": "$accountId", "ids": [${ids(DEFAULT_GET_MAX_SIZE + 1)}]}, "c2"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .body("methodResponses[0][0]", equalTo(methodName))
      .body("methodResponses[1][0]", equalTo("error"))
      .body("methodResponses[1][1].type", equalTo("requestTooLarge"))

  private def ids(count: Int): String = (1 to count).map(i => s""""id$i"""").mkString(",")
}
