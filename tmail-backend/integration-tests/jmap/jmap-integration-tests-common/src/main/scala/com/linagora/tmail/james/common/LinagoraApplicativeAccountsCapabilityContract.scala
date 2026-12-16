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

import com.linagora.tmail.james.jmap.event.ApplyWhenFilter
import io.netty.handler.codec.http.HttpHeaderNames.ACCEPT
import io.restassured.RestAssured.{`given`, requestSpecification}
import io.restassured.http.ContentType.JSON
import org.apache.http.HttpStatus.SC_OK
import org.apache.james.GuiceJamesServer
import org.apache.james.core.Username
import org.apache.james.jmap.http.UserCredential
import org.apache.james.jmap.rfc8621.contract.Fixture.{ACCEPT_RFC8621_VERSION_HEADER, BOB, BOB_PASSWORD, DOMAIN, authScheme, baseRequestSpecBuilder}
import org.apache.james.utils.DataProbeImpl
import org.hamcrest.Matchers.{equalTo, hasKey, not}
import org.junit.jupiter.api.{AfterEach, Test}
import reactor.core.publisher.Mono

class NeverApplyWhenFilter extends ApplyWhenFilter {
  override def isEligible(username: Username): Mono[java.lang.Boolean] = Mono.just(false)
}

object LinagoraApplicativeAccountsCapabilityContract {
  val CAPABILITY: String = "com:linagora:params:applicative:accounts"
}

trait LinagoraApplicativeAccountsCapabilityContract {
  import LinagoraApplicativeAccountsCapabilityContract.CAPABILITY

  def startJmapServer(overrideJmapProperties: Map[String, Object]): GuiceJamesServer

  def stopJmapServer(): Unit

  private def setUpJmapServer(jmapConfiguration: Map[String, Object]): Unit = {
    val server = startJmapServer(jmapConfiguration)
    server.getProbe(classOf[DataProbeImpl])
      .fluent()
      .addDomain(DOMAIN.asString())
      .addUser(BOB.asString(), BOB_PASSWORD)

    requestSpecification = baseRequestSpecBuilder(server)
      .setAuth(authScheme(UserCredential(BOB, BOB_PASSWORD)))
      .build
  }

  @AfterEach
  def afterEach(): Unit = stopJmapServer()

  @Test
  def shouldNotAdvertiseCapabilityByDefault(): Unit = {
    setUpJmapServer(Map())

    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .get("/session")
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("capabilities", not(hasKey(CAPABILITY)))
  }

  @Test
  def shouldAdvertiseCapabilityWhenEnabled(): Unit = {
    setUpJmapServer(Map("applicative.accounts.enabled" -> "true"))

    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .get("/session")
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body(s"capabilities.'$CAPABILITY'.useIntent", equalTo(false))
      .body(s"capabilities.'$CAPABILITY'", not(hasKey("url")))
  }

  @Test
  def shouldExposeUrlAndIntentWhenConfigured(): Unit = {
    setUpJmapServer(Map("applicative.accounts.enabled" -> "true",
      "applicative.accounts.url" -> "https://settings.domain.tld/#/app-accounts/new",
      "applicative.accounts.use.intent" -> "true"))

    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .get("/session")
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body(s"capabilities.'$CAPABILITY'.useIntent", equalTo(true))
      .body(s"capabilities.'$CAPABILITY'.url", equalTo("https://settings.domain.tld/#/app-accounts/new"))
  }

  @Test
  def shouldNotAdvertiseCapabilityToUsersExcludedByApplyWhen(): Unit = {
    setUpJmapServer(Map("applicative.accounts.enabled" -> "true",
      "applicative.accounts.applyWhen" -> classOf[NeverApplyWhenFilter].getName))

    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .get("/session")
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("capabilities", not(hasKey(CAPABILITY)))
  }
}
