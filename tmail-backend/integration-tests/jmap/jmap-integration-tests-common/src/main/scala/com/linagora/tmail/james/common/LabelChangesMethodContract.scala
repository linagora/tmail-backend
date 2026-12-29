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
import java.util
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

import com.google.common.collect.ImmutableList
import com.google.common.hash.Hashing
import com.linagora.tmail.james.common.LabelChangesMethodContract.firebasePushClient
import com.linagora.tmail.james.common.probe.JmapGuiceLabelProbe
import com.linagora.tmail.james.jmap.firebase.{FirebasePushClient, FirebasePushRequest}
import com.linagora.tmail.james.jmap.label.{LabelTypeName}
import com.linagora.tmail.james.jmap.model.{LabelChange, LabelId}
import io.netty.handler.codec.http.HttpHeaderNames.ACCEPT
import io.restassured.RestAssured.{`given`, requestSpecification}
import io.restassured.http.ContentType.JSON
import io.restassured.path.json.JsonPath
import net.javacrumbs.jsonunit.JsonMatchers
import net.javacrumbs.jsonunit.JsonMatchers.jsonEquals
import net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson
import net.javacrumbs.jsonunit.core.Option
import org.apache.http.HttpStatus
import org.apache.http.HttpStatus.SC_OK
import org.apache.james.GuiceJamesServer
import org.apache.james.core.Username
import org.apache.james.jmap.api.change.State
import org.apache.james.jmap.core.ResponseObject.SESSION_STATE
import org.apache.james.jmap.http.UserCredential
import org.apache.james.jmap.rfc8621.contract.Fixture.{ACCEPT_RFC8621_VERSION_HEADER, ALICE_ACCOUNT_ID, ANDRE_PASSWORD, BOB_PASSWORD, DOMAIN, authScheme, baseRequestSpecBuilder}
import org.apache.james.jmap.rfc8621.contract.probe.DelegationProbe
import org.apache.james.jmap.rfc8621.contract.tags.CategoryTags
import org.apache.james.utils.DataProbeImpl
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.hamcrest.Matchers
import org.hamcrest.Matchers.{hasItem, hasKey, hasSize}
import org.junit.jupiter.api.{BeforeEach, Tag, Test}
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.{mock, reset, times, verify, when}
import reactor.core.publisher.Mono

import scala.jdk.CollectionConverters._

object LabelChangesMethodContract {
  case class TestContext(bobUsername: Username, andreUsername: Username) {
    val bobAccountId: String = accountId(bobUsername)
    val andreAccountId: String = accountId(andreUsername)
  }

  val firebasePushClient: FirebasePushClient = mock(classOf[FirebasePushClient])
  private val currentContext: AtomicReference[TestContext] = new AtomicReference[TestContext]()

  private def accountId(username: Username): String =
    Hashing.sha256().hashString(username.asString(), StandardCharsets.UTF_8).toString
}

trait LabelChangesMethodContract {
  def bobUsername: Username = LabelChangesMethodContract.currentContext.get().bobUsername

  def andreUsername: Username = LabelChangesMethodContract.currentContext.get().andreUsername

  def bobAccountId: String = LabelChangesMethodContract.currentContext.get().bobAccountId

  def andreAccountId: String = LabelChangesMethodContract.currentContext.get().andreAccountId

  @BeforeEach
  def setUp(server: GuiceJamesServer): Unit = {
    val uniqueSuffix = UUID.randomUUID().toString.replace("-", "").take(8)
    val bob = Username.fromLocalPartWithDomain(s"bob$uniqueSuffix", DOMAIN)
    val andre = Username.fromLocalPartWithDomain(s"andre$uniqueSuffix", DOMAIN)
    LabelChangesMethodContract.currentContext.set(LabelChangesMethodContract.TestContext(bob, andre))

    server.getProbe(classOf[DataProbeImpl])
      .fluent()
      .addDomain(DOMAIN.asString)
      .addUser(bob.asString(), BOB_PASSWORD)
      .addUser(andre.asString(), ANDRE_PASSWORD)

    requestSpecification = baseRequestSpecBuilder(server)
      .setAuth(authScheme(UserCredential(bob, BOB_PASSWORD)))
      .addHeader(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .build()

    reset(firebasePushClient)
    when(firebasePushClient.validateToken(any())).thenReturn(Mono.just(true))
    when(firebasePushClient.push(any(classOf[FirebasePushRequest]))).thenReturn(Mono.empty)
  }

  def stateFactory(): State.Factory

  @Test
  def labelChangesShouldReturnCorrectState(server: GuiceJamesServer): Unit = {
    val change: LabelChange = LabelChange(
      accountId = org.apache.james.jmap.api.model.AccountId.fromUsername(bobUsername),
      created = Set(LabelId.generate()),
      updated = Set(),
      destroyed = Set(),
      state = stateFactory().generate())
    server.getProbe(classOf[JmapGuiceLabelProbe])
      .saveLabelChange(change)

    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "${SESSION_STATE.value}",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0]", jsonEquals(
        s"""[
           |	"Label/changes",
           |	{
           |		"accountId": "$bobAccountId",
           |		"oldState": "2c9f1b12-b35a-43e6-9af2-0106fb53a943",
           |		"newState": "${change.state.getValue.toString}",
           |		"hasMoreChanges": false,
           |		"created": [ "${change.created.head.id.value}" ],
           |		"updated": [],
           |		"destroyed": []
           |	},
           |	"c1"
           |]""".stripMargin))
  }

  @Test
  @Tag(CategoryTags.BASIC_FEATURE)
  def shouldReturnCreatedChanges(): Unit = {
    // Given: use Label/set to create a label
    val createdLabelId: String = `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(
        s"""{ "using": [ "urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [
           |    ["Label/set", {
           |        "accountId": "$bobAccountId",
           |        "create": {
           |          "L13": {
           |            "displayName": "DisplayName1",
           |            "color": "#00ccdd"
           |          }
           |        }
           |      }, "c1"
           | ]]}""".stripMargin)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .extract()
      .body()
      .path("methodResponses[0][1].created.L13.id")

    // Then
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "${SESSION_STATE.value}",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].created", hasItem(createdLabelId))
      .body("methodResponses[0][1].updated", hasSize(0))
      .body("methodResponses[0][1].destroyed", hasSize(0))
  }

  @Test
  def shouldReturnUpdatedChangesWhenRenameDisplayName(): Unit = {
    val labelId: String = createANewLabel()
    val newState = getNewState()
    updateLabel(labelId, "{ \"displayName\": \"newDisplayName2\"}")

    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "$newState",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].updated", hasItem(labelId))
  }

  @Test
  def shouldReturnUpdatedChangesWhenRenameColor(): Unit = {
    val labelId: String = createANewLabel()
    val newState = getNewState()
    updateLabel(labelId, "{ \"color\": \"#00ccff\"}")

    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "$newState",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].updated", hasItem(labelId))
  }

  @Test
  def shouldReturnDestroyedChangesWhenDestroyLabel(): Unit = {
    val labelId: String = createANewLabel()
    val newState = getNewState()
    removeLabel(labelId)

    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "$newState",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].destroyed", hasItem(labelId))
  }

  @Test
  def shouldFailWhenAccountIdNotFound(): Unit =
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$ALICE_ACCOUNT_ID",
           |      "sinceState": "${State.INITIAL.getValue}",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0]", jsonEquals(
        """["error", {
          |    "type": "accountNotFound"
          |}, "c1"]""".stripMargin))

  @Test
  def shouldSupportMaxChangesQuery(): Unit = {
    val labelId1: String = createANewLabel("DisplayName1")
    val labelId2: String = createANewLabel("DisplayName2")
    val labelId3: String = createANewLabel("DisplayName3")
    val labelId4: String = createANewLabel("DisplayName4")
    val labelId5: String = createANewLabel("DisplayName5")
    val labelId6: String = createANewLabel("DisplayName6")
    val labelId7: String = createANewLabel("DisplayName7")

    val limit: Int = 5
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "${SESSION_STATE.value}",
           |      "maxChanges": $limit
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].created", jsonEquals(
        s"""[
           | "$labelId1",
           | "$labelId2",
           | "$labelId3",
           | "$labelId4",
           | "$labelId5"
           |]""".stripMargin).
        withOptions(ImmutableList.of(Option.IGNORING_ARRAY_ORDER)))
  }

  @Test
  def shouldReturnHasMoreChangeIsTrueWhenRemainElements(): Unit = {
    createANewLabel("DisplayName1")
    createANewLabel("DisplayName2")
    createANewLabel("DisplayName3")

    val limit: Int = 2
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "${SESSION_STATE.value}",
           |      "maxChanges": $limit
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].hasMoreChanges", Matchers.is(true))
  }

  @Test
  def shouldFailWhenSinceStateHasNotPermission(): Unit = {
    createANewLabel()
    val bobState: String = getNewState()

    `given`
      .auth().basic(andreUsername.asString(), ANDRE_PASSWORD)
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$andreAccountId",
           |      "sinceState": "$bobState",
           |      "maxChanges": 5
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0]", jsonEquals(
        s"""[ "error", {
           |    "type": "cannotCalculateChanges",
           |    "description": "State '$bobState' could not be found"
           |  }, "c1"]""".stripMargin))
  }

  @Test
  def shouldSupportDelegationWhenDelegatedUser(server: GuiceJamesServer): Unit = {

    server.getProbe(classOf[DelegationProbe])
      .addAuthorizedUser(bobUsername, andreUsername)
    val bobLabelId: String = createANewLabel()
    val bobState: String = getNewState()
    updateLabel(bobLabelId, "{ \"displayName\": \"newDisplayName2\"}")

    `given`
      .auth().basic(andreUsername.asString(), ANDRE_PASSWORD)
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "$bobState",
           |      "maxChanges": 5
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].updated", hasItem(bobLabelId))
  }

  @Test
  def shouldFailWhenSinceStateNotFound(): Unit = {
    val notFoundState: String = stateFactory().generate().getValue.toString
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "$notFoundState",
           |      "maxChanges": 5
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0]", jsonEquals(
        s"""[ "error", {
           |    "type": "cannotCalculateChanges",
           |    "description": "State '$notFoundState' could not be found"
           |  }, "c1"]""".stripMargin))
  }

  @Test
  def shouldReturnUnknownMethodWhenOmittingItsCapability(): Unit =
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "${SESSION_STATE.value}",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0]", jsonEquals(
        s"""["error", {
           |    "type": "unknownMethod",
           |    "description": "Missing capability(ies): com:linagora:params:jmap:labels"
           |  }, "c1"]""".stripMargin))

  @Test
  def shouldReturnUnknownMethodWhenOmittingAllCapabilities(): Unit =
    `given`
      .body(
        s"""{
           |  "using": [],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "${SESSION_STATE.value}",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0]", jsonEquals(
        s"""["error", {
           |    "type": "unknownMethod",
           |    "description": "Missing capability(ies): urn:ietf:params:jmap:core, com:linagora:params:jmap:labels"
           |  }, "c1"]""".stripMargin))

  @Test
  def shouldFailWhenInvalidSinceState(): Unit =
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "invalidState",
           |      "maxChanges": 5
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0]", jsonEquals(
        s"""[
           |  "error", {
           |    "type": "invalidArguments",
           |    "description": "'/sinceState' property is not valid: error.expected.uuid"
           |  }, "c1"
           |]""".stripMargin))

  @Test
  def shouldFailWhenMaxChangesIsNegative(): Unit =
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "${State.INITIAL.getValue}",
           |      "maxChanges": -1
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(400)
      .contentType(JSON)
      .body("", jsonEquals(
        s"""{
           |    "type": "urn:ietf:params:jmap:error:notRequest",
           |    "status": 400,
           |    "detail": "The request was successfully parsed as JSON but did not match the type signature of the Request object: 'limit' needs to be strictly positive"
           |}""".stripMargin))

  @Test
  def shouldNotUpdateStateWhenCreationLabelFail(): Unit = {
    `given`()
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [
           |    ["Label/set", {
           |      "accountId": "$bobAccountId",
           |      "create": {
           |        "L13": {
           |          "displayName": "DisplayName1",
           |          "color": "#not_a_color"
           |        }
           |      }
           |    }, "c1"]
           |  ]
           |}""".stripMargin)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].notCreated.L13", Matchers.notNullValue())

  assertThat(getNewState())
      .isEqualTo(State.INITIAL.getValue.toString)
  }

  @Test
  def shouldNotUpdateStateWhenUpdateLabelFail(): Unit = {
    val labelId: String = createANewLabel()
    val stateAfterCreation = getNewState()

    `given`()
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [
           |    ["Label/set", {
           |      "accountId": "$bobAccountId",
           |				"update": {
           |					"$labelId": {
           |						"color": "invalidColor"
           |					}
           |				}
           |    }, "c1"]
           |  ]
           |}""".stripMargin)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body(s"methodResponses[0][1].notUpdated.$labelId", Matchers.notNullValue())

    assertThat(getNewState())
      .isEqualTo(stateAfterCreation)
  }

  @Test
  def shouldNotUpdateStateWhenDestroyLabelFail(): Unit = {
    val labelId: String = createANewLabel()
    val stateAfterCreation = getNewState()

    `given`()
      .body(
        s"""{
           |	"using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |	"methodCalls": [
           |		["Label/set", {
           |			"accountId": "$bobAccountId",
           |			"destroy": ["@invalidId"]
           |		}, "c1"]
           |	]
           |}""".stripMargin)
    .when()
      .post()
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].type", Matchers.is("invalidArguments"))

    assertThat(getNewState())
      .isEqualTo(stateAfterCreation)
  }

  @Test
  def shouldPushToFCMWhenChangeByCreationRequest(): Unit = {
    registerFCMSubscribe()
    createANewLabel()
    val newState: String = getNewState()

    awaitAtMostTenSeconds.untilAsserted(() => {
      val argumentCaptor: ArgumentCaptor[FirebasePushRequest] = ArgumentCaptor.forClass(classOf[FirebasePushRequest])
      verify(firebasePushClient, times(1)).push(argumentCaptor.capture())
      assertThat(argumentCaptor.getValue.stateChangesMap())
        .isEqualTo(java.util.Map.of(s"$bobAccountId:${LabelTypeName.asString}", newState))
    })
  }

  @Test
  def shouldPushToFCMWhenChangeByUpdateRequest(): Unit = {
    registerFCMSubscribe()
    val labelId = createANewLabel()
    updateLabel(labelId, "{ \"color\": \"#00ccff\"}")
    val updateState: String = getNewState()

    awaitAtMostTenSeconds.untilAsserted(() => {
      val argumentCaptor: ArgumentCaptor[FirebasePushRequest] = ArgumentCaptor.forClass(classOf[FirebasePushRequest])
      verify(firebasePushClient, times(2)).push(argumentCaptor.capture())

      val stateChangesCapture: util.Map[String, String] = argumentCaptor.getAllValues.asScala
        .flatMap(_.stateChangesMap().asScala).toMap.asJava

      assertSoftly(softLy => {
        softLy.assertThat(stateChangesCapture).containsKey(s"$bobAccountId:${LabelTypeName.asString}")
        softLy.assertThat(stateChangesCapture).containsValue(updateState)
      })
    })
  }

  @Test
  def shouldPushToFCMWhenChangeByDestroyRequest(): Unit = {
    registerFCMSubscribe()
    val labelId = createANewLabel()
    removeLabel(labelId)
    val latestState: String = getNewState()

    awaitAtMostTenSeconds.untilAsserted(() => {
      val argumentCaptor: ArgumentCaptor[FirebasePushRequest] = ArgumentCaptor.forClass(classOf[FirebasePushRequest])
      verify(firebasePushClient, times(2)).push(argumentCaptor.capture())

      val stateChangesCapture: util.Map[String, String] = argumentCaptor.getAllValues.asScala
        .flatMap(_.stateChangesMap().asScala).toMap.asJava

      assertSoftly(softLy => {
        softLy.assertThat(stateChangesCapture).containsKey(s"$bobAccountId:${LabelTypeName.asString}")
        softLy.assertThat(stateChangesCapture).containsValue(latestState)
      })
    })
  }

  @Test
  def shouldPushToFCMOwnerWhenChangeStateByDelegatedUser(server: GuiceJamesServer) : Unit = {
    // bob register FCM
    registerFCMSubscribe()

    server.getProbe(classOf[DelegationProbe])
      .addAuthorizedUser(bobUsername, andreUsername)


    // andre create bob's label
    `given`()
      .auth().basic(andreUsername.asString(), ANDRE_PASSWORD)
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(
        s"""{ "using": [ "urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [
           |    ["Label/set", {
           |        "accountId": "$bobAccountId",
           |        "create": {
           |          "L13": {
           |            "displayName": "newLabel2",
           |            "color": "#00ccdd"
           |          }
           |        }
           |      }, "c1"
           | ]]}""".stripMargin)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .extract()
      .body()
      .path("methodResponses[0][1].created.L13.id")

    val bobNewState: String = getNewState()
    awaitAtMostTenSeconds.untilAsserted(() => {
      val argumentCaptor: ArgumentCaptor[FirebasePushRequest] = ArgumentCaptor.forClass(classOf[FirebasePushRequest])
      verify(firebasePushClient, times(1)).push(argumentCaptor.capture())
      assertThat(argumentCaptor.getValue.stateChangesMap())
        .isEqualTo(java.util.Map.of(s"$bobAccountId:${LabelTypeName.asString}", bobNewState))
    })
  }

  @Test
  def shouldOnlyReturnCreatedWhenTheSameCallCreatesAndUpdatesALabel(): Unit = {
    val setResponse = setLabels(
      """"create": {"x": {"displayName": "created"}},
        |"update": {"#x": {"displayName": "renamed"}}""".stripMargin)
    val createdId: String = setResponse.getString("created.x.id")
    val newState: String = setResponse.getString("newState")

    assertThatJson(labelChangesSinceInitialState())
      .isEqualTo(
        s"""{
           |  "accountId": "$bobAccountId",
           |  "oldState": "${SESSION_STATE.value}",
           |  "newState": "$newState",
           |  "hasMoreChanges": false,
           |  "created": ["$createdId"],
           |  "updated": [],
           |  "destroyed": []
           |}""".stripMargin)
  }

  @Test
  def shouldNotReturnALabelCreatedAndDestroyedByTheSameCall(): Unit = {
    val setResponse = setLabels(
      """"create": {"x": {"displayName": "created"}},
        |"destroy": ["#x"]""".stripMargin)
    val newState: String = setResponse.getString("newState")

    assertThat(newState).isNotEqualTo(setResponse.getString("oldState"))
    assertThatJson(labelChangesSinceInitialState())
      .isEqualTo(
        s"""{
           |  "accountId": "$bobAccountId",
           |  "oldState": "${SESSION_STATE.value}",
           |  "newState": "$newState",
           |  "hasMoreChanges": false,
           |  "created": [],
           |  "updated": [],
           |  "destroyed": []
           |}""".stripMargin)
  }

  private def setLabels(changes: String): JsonPath =
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [["Label/set", {"accountId": "$bobAccountId", $changes}, "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .log().ifValidationFails()
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract()
      .jsonPath()
      .setRootPath("methodResponses[0][1]")

  private def labelChangesSinceInitialState(): Object =
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [["Label/changes", {"accountId": "$bobAccountId", "sinceState": "${SESSION_STATE.value}"}, "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .log().ifValidationFails()
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract()
      .path("methodResponses[0][1]")

  private def registerFCMSubscribe(): Unit =
    `given`
      .body(
        s"""{
           |  "using": [
           |    "urn:ietf:params:jmap:core",
           |    "com:linagora:params:jmap:firebase:push"],
           |  "methodCalls": [[
           |        "FirebaseRegistration/set",
           |        {
           |            "create": {
           |                "4f29": {
           |                  "deviceClientId": "a889-ffea-910",
           |                  "token": "token-${UUID.randomUUID().toString}",
           |                  "types": ["Label"]
           |                }
           |              }
           |        },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .log().ifValidationFails()
      .statusCode(SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].created", JsonMatchers.jsonNodePresent("4f29"))

  private def createANewLabel(displayName: String = "DisplayName1"): String =
    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(
        s"""{ "using": [ "urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [
           |    ["Label/set", {
           |        "accountId": "$bobAccountId",
           |        "create": {
           |          "L13": {
           |            "displayName": "$displayName",
           |            "color": "#00ccdd"
           |          }
           |        }
           |      }, "c1"
           | ]]}""".stripMargin)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .extract()
      .body()
      .path("methodResponses[0][1].created.L13.id")

  private def updateLabel(labelId: String, updatePathObject: String): Unit =
    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(
        s"""{ "using": [ "urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [
           |    ["Label/set", {
           |        "accountId": "$bobAccountId",
           |        "update": {
           |          "$labelId": $updatePathObject
           |        }
           |      }, "c1"
           | ]]}""".stripMargin)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .body("methodResponses[0][1].updated", hasKey(labelId))

  private def removeLabel(labelId: String): Unit =
    `given`()
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .body(
        s"""{ "using": [ "urn:ietf:params:jmap:core", "com:linagora:params:jmap:labels"],
           |  "methodCalls": [
           |    ["Label/set", {
           |        "accountId": "$bobAccountId",
           |        "destroy": [ "$labelId" ]
           |      }, "c1"
           | ]]}""".stripMargin)
    .when()
      .post()
    .`then`
      .log().ifValidationFails()
      .statusCode(HttpStatus.SC_OK)
      .body("methodResponses[0][1].destroyed", hasItem(labelId))

  private def getNewState(): String =
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core",
           |            "com:linagora:params:jmap:labels"],
           |  "methodCalls": [[
           |    "Label/changes",
           |    {
           |      "accountId": "$bobAccountId",
           |      "sinceState": "${SESSION_STATE.value}",
           |      "maxChanges": 50
           |    },
           |    "c1"]]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .log().ifValidationFails()
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .path("methodResponses[0][1].newState")
}
