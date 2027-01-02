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

import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

import com.google.common.hash.Hashing
import com.linagora.tmail.encrypted.KeyId
import com.linagora.tmail.james.common.LinagoraKeystoreSetMethodContract.{OTHER_PGP_KEY_ARMORED, PGP_KEY, PGP_KEY_ARMORED, PGP_KEY_ID}
import com.linagora.tmail.james.common.probe.JmapGuiceKeystoreManagerProbe
import io.netty.handler.codec.http.HttpHeaderNames.ACCEPT
import io.restassured.RestAssured.{`given`, requestSpecification}
import io.restassured.http.ContentType.JSON
import io.restassured.http.Header
import io.restassured.path.json.JsonPath
import net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson
import net.javacrumbs.jsonunit.core.Option.{IGNORING_ARRAY_ORDER, IGNORING_EXTRA_FIELDS}
import org.apache.http.HttpStatus
import org.apache.http.HttpStatus.SC_OK
import org.apache.james.GuiceJamesServer
import org.apache.james.core.Username
import org.apache.james.jmap.core.ResponseObject.SESSION_STATE
import org.apache.james.jmap.http.UserCredential
import org.apache.james.jmap.rfc8621.contract.Fixture.{ACCEPT_RFC8621_VERSION_HEADER, ALICE_ACCOUNT_ID, ANDRE_PASSWORD, AUTHORIZATION_HEADER, BOB_PASSWORD, DOMAIN, authScheme, baseRequestSpecBuilder, getHeadersWith, toBase64}
import org.apache.james.jmap.rfc8621.contract.probe.DelegationProbe
import org.apache.james.jmap.rfc8621.contract.tags.CategoryTags
import org.apache.james.utils.DataProbeImpl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.{BeforeEach, Tag, Test}

object LinagoraKeystoreSetMethodContract {
  case class TestContext(bobUsername: Username, andreUsername: Username) {
    val bobAccountId: String = accountId(bobUsername)
  }

  private val currentContext: AtomicReference[TestContext] = new AtomicReference[TestContext]()

  private def accountId(username: Username): String =
    Hashing.sha256().hashString(username.asString(), StandardCharsets.UTF_8).toString

  private val PGP_KEY: Array[Byte] = ClassLoader.getSystemClassLoader
    .getResourceAsStream("gpg.pub")
    .readAllBytes()

  private val PGP_KEY_ARMORED: String = new String(PGP_KEY, StandardCharsets.UTF_8)
    .replace("\n", "\\n")

  private val OTHER_PGP_KEY_ARMORED: String = new String(ClassLoader.getSystemClassLoader
    .getResourceAsStream("gpg2.pub")
    .readAllBytes(), StandardCharsets.UTF_8)
    .replace("\n", "\\n")

  private val PGP_KEY_ID: String = "3BA423385C8C80D453D7E6F95BF4E866E9CC6FA2"
}

trait LinagoraKeystoreSetMethodContract {
  def bobUsername: Username = LinagoraKeystoreSetMethodContract.currentContext.get().bobUsername

  def bobBasicAuthHeader: Header = new Header(AUTHORIZATION_HEADER, s"Basic ${toBase64(s"${bobUsername.asString}:$BOB_PASSWORD")}")

  def bobAccountId: String = LinagoraKeystoreSetMethodContract.currentContext.get().bobAccountId

  def andreUsername: Username = LinagoraKeystoreSetMethodContract.currentContext.get().andreUsername

  @BeforeEach
  def setUp(server : GuiceJamesServer): Unit = {
    val uniqueSuffix = UUID.randomUUID().toString.replace("-", "").take(8)
    val bob = Username.fromLocalPartWithDomain(s"bob$uniqueSuffix", DOMAIN)
    val andre = Username.fromLocalPartWithDomain(s"andre$uniqueSuffix", DOMAIN)
    LinagoraKeystoreSetMethodContract.currentContext.set(LinagoraKeystoreSetMethodContract.TestContext(bob, andre))

    server.getProbe(classOf[DataProbeImpl])
      .fluent()
      .addDomain(DOMAIN.asString)
      .addUser(bobUsername.asString(), BOB_PASSWORD)
      .addUser(andreUsername.asString(), ANDRE_PASSWORD)

    requestSpecification = baseRequestSpecBuilder(server)
      .setAuth(authScheme(UserCredential(bobUsername, BOB_PASSWORD)))
      .build()
  }

  @Test
  def shouldRejectMoreObjectsThanSetMaxSize(): Unit =
    SetMaxSizeFixture.assertMoreObjectsThanSetMaxSizeAreRejected("Keystore/set", "com:linagora:params:jmap:pgp",
      count => s"""{"accountId": "$bobAccountId", "create": {"4f29": {}}, "destroy": [${(1 to count - 1).map(i => s""""id$i"""").mkString(",")}]}""")

  @Test
  @Tag(CategoryTags.BASIC_FEATURE)
  def keystoreSetCreateShouldSucceedWithValidKey(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED"
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "created": {
         |        "K87": {
         |          "id": "$PGP_KEY_ID"
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetCreateShouldStoreCorrectlyAValidKey(server: GuiceJamesServer): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED"
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)

    assertThat(server.getProbe(classOf[JmapGuiceKeystoreManagerProbe])
      .retrieveKey(bobUsername, KeyId(PGP_KEY_ID))
      .get()
      .key)
      .isEqualTo(PGP_KEY)
  }

  @Test
  def keystoreSetShouldReturnUnknownMethodWhenOmittingItsCapability(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED"
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["error", {
         |      "type": "unknownMethod",
         |      "description": "Missing capability(ies): com:linagora:params:jmap:pgp"
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetCreateWithWrongAccountIdShouldFail(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$ALICE_ACCOUNT_ID",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED"
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["error", {
         |      "type": "accountNotFound"
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetCreateShouldReturnNotCreatedWhenMissingKey(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {}
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
        s"""{
           |  "sessionState": "${SESSION_STATE.value}",
           |  "methodResponses": [[
           |    "Keystore/set", {
           |      "accountId": "${bobAccountId}",
           |      "notCreated": {
           |        "K87": {
           |          "type": "invalidArguments",
           |          "description": "Missing '/key' property"
           |        }
           |      }
           |    }, "c1"]
           |  ]
           |}""".stripMargin)
  }

  @Test
  def keystoreSetCreateShouldReturnNotCreatedWhenKeyIsEmpty(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": ""
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "${bobAccountId}",
         |      "notCreated": {
         |        "K87": {
         |          "type": "invalidArguments",
         |          "description": "java.lang.IllegalArgumentException: Can't find encryption key in key ring."
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetCreateShouldReturnNotCreatedWhenKeyIsWrong(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "wrong_key"
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "${bobAccountId}",
         |      "notCreated": {
         |        "K87": {
         |          "type": "invalidArguments",
         |          "description": "java.lang.IllegalArgumentException: Can't find encryption key in key ring."
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetCreateShouldReturnNotCreatedWhenUnknownParam(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED",
                     |          "unknown": "blabla"
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "${bobAccountId}",
         |      "notCreated": {
         |        "K87": {
         |          "type": "invalidArguments",
         |          "description": "Some unknown properties were specified",
         |          "properties": ["unknown"]
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetCreateShouldReturnNotCreatedWhenServerSetParam(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED",
                     |          "id": "blabla"
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "${bobAccountId}",
         |      "notCreated": {
         |        "K87": {
         |          "type": "invalidArguments",
         |          "description": "Some server-set properties were specified",
         |          "properties": ["id"]
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetCreateShouldBeIdempotent(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED"
                     |        },
                     |        "K88": {
                     |          "key": "$PGP_KEY_ARMORED"
                     |        }
                     |      }
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .withOptions(IGNORING_ARRAY_ORDER)
      .isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "created": {
         |        "K87": {
         |          "id": "$PGP_KEY_ID"
         |        },
         |        "K88": {
         |          "id": "$PGP_KEY_ID"
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetDestroyShouldSucceed(server: GuiceJamesServer): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED"
                     |        }
                     |      }
                     |    }, "c1"],
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "destroy": [
                     |        "$PGP_KEY_ID"
                     |      ]
                     |    }, "c2"]
                     |	]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |        "created": {
         |          "K87": {
         |            "id": "$PGP_KEY_ID"
         |          }
         |        }
         |    }, "c1"],
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "destroyed": [
         |        "$PGP_KEY_ID"
         |      ]
         |    }, "c2"]
         |  ]
         |}""".stripMargin)

    assertThat(server.getProbe(classOf[JmapGuiceKeystoreManagerProbe])
      .retrieveKey(bobUsername, KeyId(PGP_KEY_ID)))
      .isEmpty

  }

  @Test
  def keystoreSetDestroyWithBackReferenceShouldSucceed(server: GuiceJamesServer): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "create": {
                     |        "K87": {
                     |          "key": "$PGP_KEY_ARMORED"
                     |        }
                     |      }
                     |    }, "c1"],
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "destroy": [
                     |        "#K87"
                     |      ]
                     |    }, "c2"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "created": {
         |        "K87": {
         |          "id": "$PGP_KEY_ID"
         |        }
         |      }
         |    }, "c1"],
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "destroyed": [
         |        "$PGP_KEY_ID"
         |      ]
         |    }, "c2"]
         |  ]
         |}""".stripMargin)

    assertThat(server.getProbe(classOf[JmapGuiceKeystoreManagerProbe])
      .retrieveKey(bobUsername, KeyId(PGP_KEY_ID)))
      .isEmpty
  }

  @Test
  def keystoreSetDestroyWithUnknownKeyIdShouldSucceed(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$bobAccountId",
                     |      "destroy": [
                     |        "unknown"
                     |      ]
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "destroyed": [
         |        "unknown"
         |      ]
         |    },"c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetDestroyWithWrongAccountIdShouldFail(): Unit = {
    val request = s"""{
                     |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$ALICE_ACCOUNT_ID",
                     |      "destroy": [
                     |        "$PGP_KEY_ID"
                     |      ]
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState": "${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["error", {
         |      "type": "accountNotFound"
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetDestroyShouldFailWhenMissingOneCapability(): Unit = {
    val request =
      s"""{
         |  "using": ["urn:ietf:params:jmap:core"],
         |  "methodCalls": [
         |    ["Keystore/set", {
         |      "accountId": "$ALICE_ACCOUNT_ID",
         |      "destroy": [
         |        "$PGP_KEY_ID"
         |      ]
         |    }, "c1"]
         |  ]
         |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState":"${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["error", {
         |      "type": "unknownMethod",
         |      "description": "Missing capability(ies): com:linagora:params:jmap:pgp"
         |    },"c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def keystoreSetDestroyShouldFailWhenMissingAllCapabilities(): Unit = {
    val request = s"""{
                     |  "using": [],
                     |  "methodCalls": [
                     |    ["Keystore/set", {
                     |      "accountId": "$ALICE_ACCOUNT_ID",
                     |      "destroy": [
                     |        "$PGP_KEY_ID"
                     |      ]
                     |    }, "c1"]
                     |  ]
                     |}""".stripMargin

    val response = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |  "sessionState":"${SESSION_STATE.value}",
         |  "methodResponses": [
         |    ["error", {
         |      "type": "unknownMethod",
         |      "description": "Missing capability(ies): urn:ietf:params:jmap:core, com:linagora:params:jmap:pgp"
         |    },"c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def sessionShouldAdvertiseCapability(): Unit = {
    val sessionJson: String = `given`()
    .when()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .headers(getHeadersWith(bobBasicAuthHeader))
      .get("/session")
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(sessionJson)
      .inPath("capabilities.com:linagora:params:jmap:pgp")
      .isEqualTo("{}")
  }

  @Test
  def keystoreSetShouldRejectFromDelegatedAccount(server: GuiceJamesServer): Unit = {
    server.getProbe(classOf[DelegationProbe])
      .addAuthorizedUser(bobUsername, andreUsername)

    val request =
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "create": {
         |        "K87": {
         |          "key": "$PGP_KEY_ARMORED"
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin

    val response = `given`(baseRequestSpecBuilder(server)
      .setAuth(authScheme(UserCredential(andreUsername, ANDRE_PASSWORD)))
      .addHeader(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .build)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"error",
           |	{
           |		"type": "forbidden",
           |		"description": "Access to other accounts settings is forbidden"
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def destroyShouldTargetTheKeyCreatedByTheSameCall(): Unit = {
    val previousId = createPreviousKey()

    val response = postKeystoreRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
         |  "createdIds": {"x": "$previousId"},
         |  "methodCalls": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "create": {"x": {"key": "$OTHER_PGP_KEY_ARMORED"}},
         |      "destroy": ["#x"]
         |    }, "c1"],
         |    ["Keystore/get", {"accountId": "$bobAccountId", "ids": null}, "c2"]
         |  ]
         |}""".stripMargin)

    assertThatJson(response)
      .inPath("methodResponses[0][1].destroyed")
      .isEqualTo(s"""["${createdKeyId(response)}"]""")
    assertThatJson(response)
      .withOptions(IGNORING_EXTRA_FIELDS)
      .inPath("methodResponses[1][1].list")
      .isEqualTo(s"""[{"id": "$previousId"}]""")
  }

  @Test
  def destroyShouldTargetThePreviousKeyWhenTheSameCallCreationFails(): Unit = {
    val previousId = createPreviousKey()

    val response = postKeystoreRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
         |  "createdIds": {"x": "$previousId"},
         |  "methodCalls": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "create": {"x": {}},
         |      "destroy": ["#x"]
         |    }, "c1"],
         |    ["Keystore/get", {"accountId": "$bobAccountId", "ids": null}, "c2"]
         |  ]
         |}""".stripMargin)

    assertThatJson(response)
      .inPath("methodResponses[0][1].notCreated.x.type")
      .isEqualTo("invalidArguments")
    assertThatJson(response)
      .inPath("methodResponses[0][1].destroyed")
      .isEqualTo(s"""["$previousId"]""")
    assertThatJson(response)
      .inPath("methodResponses[1][1].list")
      .isEqualTo("[]")
  }

  @Test
  def destroyShouldReportTargetsWithAnUnknownCreationId(): Unit = {
    val response = postKeystoreRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "destroy": ["#unknown"]
         |    }, "c1"]
         |  ]
         |}""".stripMargin)

    assertThatJson(response)
      .inPath("methodResponses[0][1]")
      .isEqualTo(
        s"""{
           |  "accountId": "$bobAccountId",
           |  "notDestroyed": {
           |    "#unknown": {
           |      "type": "invalidArguments",
           |      "description": "$${json-unit.regex}Unable to resolve key reference '#unknown': .*"
           |    }
           |  }
           |}""".stripMargin)
  }

  @Test
  def createdIdsShouldLetTheNextRequestGetTheCreatedKey(): Unit = {
    val createResponse = postKeystoreRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
         |  "createdIds": {},
         |  "methodCalls": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "create": {"x": {"key": "$OTHER_PGP_KEY_ARMORED"}}
         |    }, "c1"]
         |  ]
         |}""".stripMargin)
    val createdId = createdKeyId(createResponse)
    assertThatJson(createResponse)
      .inPath("createdIds")
      .isEqualTo(s"""{"x": "$createdId"}""")

    val getResponse = postKeystoreRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
         |  "createdIds": {"x": "$createdId"},
         |  "methodCalls": [
         |    ["Keystore/get", {"accountId": "$bobAccountId", "ids": ["#x"]}, "c1"]
         |  ]
         |}""".stripMargin)
    assertThatJson(getResponse)
      .withOptions(IGNORING_EXTRA_FIELDS)
      .inPath("methodResponses[0][1].list")
      .isEqualTo(s"""[{"id": "$createdId"}]""")
  }

  @Test
  def destroyShouldAcceptAReferenceToACreationIdOfMaximalLength(): Unit = {
    val previousId = createPreviousKey()
    val longestCreationId = "x".repeat(255)

    val response = postKeystoreRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
         |  "createdIds": {"$longestCreationId": "$previousId"},
         |  "methodCalls": [
         |    ["Keystore/set", {
         |      "accountId": "$bobAccountId",
         |      "destroy": ["#$longestCreationId"]
         |    }, "c1"]
         |  ]
         |}""".stripMargin)

    assertThatJson(response)
      .inPath("methodResponses[0][1].destroyed")
      .isEqualTo(s"""["$previousId"]""")
  }

  private def createPreviousKey(): String =
    createdKeyId(postKeystoreRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Keystore/set", {"accountId": "$bobAccountId", "create": {"x": {"key": "$PGP_KEY_ARMORED"}}}, "c1"]
         |  ]
         |}""".stripMargin))

  private def postKeystoreRequest(request: String): String =
    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(request)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

  private def createdKeyId(response: String): String =
    JsonPath.from(response).getString("methodResponses[0][1].created.x.id")
}
