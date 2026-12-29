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
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.{Optional, UUID}

import com.linagora.tmail.james.common.probe.JmapGuiceCustomProbe
import com.linagora.tmail.team.TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE
import com.linagora.tmail.team.{TeamMailbox, TeamMailboxName, TeamMailboxProbe}
import io.netty.handler.codec.http.HttpHeaderNames.ACCEPT
import io.restassured.RestAssured.{`given`, requestSpecification}
import io.restassured.http.ContentType.JSON
import io.restassured.path.json.JsonPath
import io.restassured.response.ValidatableResponse
import io.restassured.specification.RequestSpecification
import net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson
import org.apache.http.HttpStatus
import org.apache.http.HttpStatus.SC_OK
import org.apache.james.GuiceJamesServer
import org.apache.james.core.Username
import org.apache.james.jmap.api.filtering.Rule
import org.apache.james.jmap.core.ResponseObject.SESSION_STATE
import org.apache.james.jmap.http.UserCredential
import org.apache.james.jmap.rfc8621.contract.Fixture.{ACCEPT_RFC8621_VERSION_HEADER, ANDRE_PASSWORD, BOB_PASSWORD, DOMAIN, authScheme, baseRequestSpecBuilder}
import org.apache.james.mailbox.MessageManager.AppendCommand
import org.apache.james.mailbox.model.MailboxACL.Right
import org.apache.james.mailbox.model.MailboxPath.inbox
import org.apache.james.mailbox.model.{MailboxACL, MailboxId, MailboxPath}
import org.apache.james.mime4j.dom.Message
import org.apache.james.modules.{ACLProbeImpl, MailboxProbeImpl}
import org.apache.james.task.{MemoryReferenceTask, Task, TaskId}
import org.apache.james.utils.{DataProbeImpl, WebAdminGuiceProbe}
import org.apache.james.webadmin.WebAdminUtils
import org.hamcrest.Matchers
import org.junit.jupiter.api.{BeforeEach, Test}

object FolderFilteringActionSetMethodContract {
  case class TestContext(bobUsername: Username, andreUsername: Username, teamMailboxName: String)

  private val currentContext: AtomicReference[TestContext] = new AtomicReference[TestContext]()
  private var webAdminApi: RequestSpecification = _
}

trait FolderFilteringActionSetMethodContract {
  import FolderFilteringActionSetMethodContract.webAdminApi

  def bobUsername: Username = FolderFilteringActionSetMethodContract.currentContext.get().bobUsername

  def andreUsername: Username = FolderFilteringActionSetMethodContract.currentContext.get().andreUsername

  def teamMailboxName: String = FolderFilteringActionSetMethodContract.currentContext.get().teamMailboxName

  def errorInvalidMailboxIdMessage(value: String): String

  @BeforeEach
  def setUp(server: GuiceJamesServer): Unit = {
    val uniqueSuffix = UUID.randomUUID().toString.replace("-", "").take(8)
    val bob = Username.fromLocalPartWithDomain(s"bob$uniqueSuffix", DOMAIN)
    val andre = Username.fromLocalPartWithDomain(s"andre$uniqueSuffix", DOMAIN)
    FolderFilteringActionSetMethodContract.currentContext.set(FolderFilteringActionSetMethodContract.TestContext(
      bobUsername = bob,
      andreUsername = andre,
      teamMailboxName = s"marketing$uniqueSuffix"))

    server.getProbe(classOf[DataProbeImpl])
      .fluent()
      .addDomain(DOMAIN.asString())
      .addUser(bob.asString(), BOB_PASSWORD)
      .addUser(andre.asString(), ANDRE_PASSWORD)

    requestSpecification = baseRequestSpecBuilder(server)
      .setAuth(authScheme(UserCredential(bob, BOB_PASSWORD)))
      .addHeader(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .build()

    FolderFilteringActionSetMethodContract.webAdminApi = WebAdminUtils
      .buildRequestSpecification(server.getProbe(classOf[WebAdminGuiceProbe]).getWebAdminPort)
      .setBasePath("/tasks")
      .build()
  }

  private def awaitTaskCompletion(taskId: String): ValidatableResponse =
    awaitTaskStatus(taskId, "completed")

  def createFolderFilteringActionTaskId(server: GuiceJamesServer): String = {
    val mailboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl]).createMailbox(MailboxPath.inbox(bobUsername))

    `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"create": {
           |					"clientId1": {"mailboxId": "${mailboxId.serialize()}"}
           |				}
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .extract()
      .jsonPath()
      .get("methodResponses[0][1].created.clientId1.id").toString
  }

  def createEmailRecoveryTaskId(): String = {
    `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:messages:vault"
           |	],
           |	"methodCalls": [
           |		[
           |			"EmailRecoveryAction/set",
           |			{
           |				"create": {
           |					"clientId1": {
           |						"subject": "subject contains"
           |					}
           |				}
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .extract()
      .jsonPath()
      .get("methodResponses[0][1].created.clientId1.id").toString
  }

  @Test
  def shouldRejectMoreObjectsThanSetMaxSize(): Unit =
    SetMaxSizeFixture.assertMoreObjectsThanSetMaxSizeAreRejected("FolderFilteringAction/set", "com:linagora:params:jmap:filter",
      count => s"""{"create": {"4f29": {"unknown": true}}, "update": {${(1 to count - 1).map(i => s""""id$i": {"status": "canceled"}""").mkString(",")}}}""")

  @Test
  def shouldFailWhenOmittingFilterCapability(): Unit = {
    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "mb1"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .isEqualTo(
        s"""{
           |  "sessionState": "${SESSION_STATE.value}",
           |  "methodResponses": [[
           |    "error",
           |    {
           |      "type": "unknownMethod",
           |      "description":"Missing capability(ies): com:linagora:params:jmap:filter"
           |    },
           |    "c1"]]
           |}""".stripMargin)
  }

  @Test
  def createShouldSubmitTheTaskSuccessfully(server: GuiceJamesServer): Unit = {
    val mailboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl]).createMailbox(MailboxPath.inbox(bobUsername))
    val message: Message = Message.Builder
      .of
      .setSubject("matchedRules")
      .setBody("testmail", StandardCharsets.UTF_8)
      .build
    server.getProbe(classOf[MailboxProbeImpl])
      .appendMessage(bobUsername.asString, MailboxPath.inbox(bobUsername), AppendCommand.from(message))

    // Assume user set rules via Filter/set
    server.getProbe(classOf[JmapGuiceCustomProbe])
      .setRulesForUser(bobUsername,
        Rule.builder
          .id(Rule.Id.of("1"))
          .name("My first rule")
          .conditionGroup(Rule.Condition.of(Rule.Condition.FixedField.SUBJECT, Rule.Condition.Comparator.CONTAINS, "matchedRules"))
          .action(new Rule.Action.Builder().setMoveTo(Optional.of(new Rule.Action.MoveTo("Processed"))))
          .build)

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${mailboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    val taskId: String = JsonPath.from(response).getString("methodResponses[0][1].created.c1.id")
    awaitTaskCompletion(taskId)

    val getResponse: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/get",
           |      {
           |        "ids": ["$taskId"]
           |      },
           |      "#0"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(getResponse)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "FolderFilteringAction/get",
           |  {
           |    "notFound": [],
           |    "list": [{
           |      "id": "$taskId",
           |      "status": "completed",
           |      "processedMessageCount": 1,
           |      "successfulActions": 1,
           |      "failedActions": 0,
           |      "maximumAppliedActionReached": false
           |    }]
           |  },
           |  "#0"
           |]""".stripMargin)
  }

  @Test
  def createShouldSucceedWhenUserHasEmptyRules(server: GuiceJamesServer): Unit = {
    val mailboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl]).createMailbox(MailboxPath.inbox(bobUsername))
    val message: Message = Message.Builder
      .of
      .setSubject("matchedRules")
      .setBody("testmail", StandardCharsets.UTF_8)
      .build
    server.getProbe(classOf[MailboxProbeImpl])
      .appendMessage(bobUsername.asString, MailboxPath.inbox(bobUsername), AppendCommand.from(message))

    // Assume user set no rules

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${mailboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    val taskId: String = JsonPath.from(response).getString("methodResponses[0][1].created.c1.id")
    awaitTaskCompletion(taskId)

    val getResponse: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/get",
           |      {
           |        "ids": ["$taskId"]
           |      },
           |      "#0"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    // no action has been taken
    assertThatJson(getResponse)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "FolderFilteringAction/get",
           |  {
           |    "notFound": [],
           |    "list": [{
           |      "id": "$taskId",
           |      "status": "completed",
           |      "processedMessageCount": 1,
           |      "successfulActions": 0,
           |      "failedActions": 0,
           |      "maximumAppliedActionReached": false
           |    }]
           |  },
           |  "#0"
           |]""".stripMargin)
  }

  @Test
  def createShouldSucceedOnTeamMailboxWhenSharedCapability(server: GuiceJamesServer): Unit = {
    val teamMailbox = TeamMailbox(DOMAIN, TeamMailboxName.fromString(teamMailboxName).toOption.get)
    server.getProbe(classOf[TeamMailboxProbe])
      .create(teamMailbox)
      .addMember(teamMailbox, bobUsername)
    val teamMailboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl])
      .getMailboxId(TEAM_MAILBOX_NAMESPACE, Username.fromLocalPartWithDomain("team-mailbox", DOMAIN).asString(), teamMailboxName)
    val message: Message = Message.Builder
      .of
      .setSubject("matchedRules")
      .setBody("testmail", StandardCharsets.UTF_8)
      .build
    server.getProbe(classOf[MailboxProbeImpl])
      .appendMessage(bobUsername.asString, teamMailbox.mailboxPath, AppendCommand.from(message))

    // Assume user set rules via Filter/set
    server.getProbe(classOf[JmapGuiceCustomProbe])
      .setRulesForUser(bobUsername,
        Rule.builder
          .id(Rule.Id.of("1"))
          .name("My first rule")
          .conditionGroup(Rule.Condition.of(Rule.Condition.FixedField.SUBJECT, Rule.Condition.Comparator.CONTAINS, "matchedRules"))
          .action(new Rule.Action.Builder().setMoveTo(Optional.of(new Rule.Action.MoveTo("Processed"))))
          .build)

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter", "urn:apache:james:params:jmap:mail:shares"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${teamMailboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    val taskId: String = JsonPath.from(response).getString("methodResponses[0][1].created.c1.id")
    awaitTaskCompletion(taskId)
  }

  @Test
  def createShouldFailOnTeamMailboxWhenMissingSharedCapability(server: GuiceJamesServer): Unit = {
    val teamMailbox = TeamMailbox(DOMAIN, TeamMailboxName.fromString(teamMailboxName).toOption.get)
    server.getProbe(classOf[TeamMailboxProbe])
      .create(teamMailbox)
      .addMember(teamMailbox, bobUsername)
    val teamMailboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl])
      .getMailboxId(TEAM_MAILBOX_NAMESPACE, Username.fromLocalPartWithDomain("team-mailbox", DOMAIN).asString(), teamMailboxName)

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${teamMailboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "FolderFilteringAction/set",
           |  {
           |    "notCreated": {
           |      "c1": {
           |        "type": "notFound",
           |        "description": "${teamMailboxId.serialize()} can not be found"
           |      }
           |    }
           |  },
           |  "c1"
           |]""".stripMargin)
  }

  @Test
  def createShouldSucceedOnSharedMailbox(server: GuiceJamesServer): Unit = {
    // Given: andres inbox with a message
    val mailboxProbe: MailboxProbeImpl = server.getProbe(classOf[MailboxProbeImpl])
    val andreInboxId = mailboxProbe.createMailbox(inbox(andreUsername))
    val message: Message = Message.Builder
      .of
      .setSubject("matchedRules")
      .setBody("testmail", StandardCharsets.UTF_8)
      .build
    mailboxProbe.appendMessage(andreUsername.asString, inbox(andreUsername), AppendCommand.from(message)).getMessageId

    // Given: Andre shares rights for Bob to access the share mailbox
    server.getProbe(classOf[ACLProbeImpl])
      .replaceRights(inbox(andreUsername), bobUsername.asString, new MailboxACL.Rfc4314Rights(Right.Lookup, Right.Read, Right.DeleteMessages, Right.PerformExpunge))

    // Assume Bob set rules via Filter/set
    server.getProbe(classOf[JmapGuiceCustomProbe])
      .setRulesForUser(bobUsername,
        Rule.builder
          .id(Rule.Id.of("1"))
          .name("My first rule")
          .conditionGroup(Rule.Condition.of(Rule.Condition.FixedField.SUBJECT, Rule.Condition.Comparator.CONTAINS, "matchedRules"))
          .action(new Rule.Action.Builder().setMoveTo(Optional.of(new Rule.Action.MoveTo("Processed"))))
          .build)

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter", "urn:apache:james:params:jmap:mail:shares"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${andreInboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    val taskId: String = JsonPath.from(response).getString("methodResponses[0][1].created.c1.id")
    awaitTaskCompletion(taskId)

    val getResponse: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/get",
           |      {
           |        "ids": ["$taskId"]
           |      },
           |      "#0"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(getResponse)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "FolderFilteringAction/get",
           |  {
           |    "notFound": [],
           |    "list": [{
           |      "id": "$taskId",
           |      "status": "completed",
           |      "processedMessageCount": 1,
           |      "successfulActions": 1,
           |      "failedActions": 0,
           |      "maximumAppliedActionReached": false
           |    }]
           |  },
           |  "#0"
           |]""".stripMargin)
  }

  @Test
  def createShouldFailOnSharedMailboxWhenMissingShareCapability(server: GuiceJamesServer): Unit = {
    // Given: andres inbox with a message
    val mailboxProbe: MailboxProbeImpl = server.getProbe(classOf[MailboxProbeImpl])
    val andreInboxId = mailboxProbe.createMailbox(inbox(andreUsername))
    val message: Message = Message.Builder
      .of
      .setSubject("matchedRules")
      .setBody("testmail", StandardCharsets.UTF_8)
      .build
    mailboxProbe.appendMessage(andreUsername.asString, inbox(andreUsername), AppendCommand.from(message)).getMessageId

    // Given: Andre shares rights for Bob to access the share mailbox
    server.getProbe(classOf[ACLProbeImpl])
      .replaceRights(inbox(andreUsername), bobUsername.asString, new MailboxACL.Rfc4314Rights(Right.Lookup, Right.DeleteMessages))

    // Assume Bob set rules via Filter/set
    server.getProbe(classOf[JmapGuiceCustomProbe])
      .setRulesForUser(bobUsername,
        Rule.builder
          .id(Rule.Id.of("1"))
          .name("My first rule")
          .conditionGroup(Rule.Condition.of(Rule.Condition.FixedField.SUBJECT, Rule.Condition.Comparator.CONTAINS, "matchedRules"))
          .action(new Rule.Action.Builder().setMoveTo(Optional.of(new Rule.Action.MoveTo("Processed"))))
          .build)

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${andreInboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "FolderFilteringAction/set",
           |  {
           |    "notCreated": {
           |      "c1": {
           |        "type": "notFound",
           |        "description": "${andreInboxId.serialize()} can not be found"
           |      }
           |    }
           |  },
           |  "c1"
           |]""".stripMargin)
  }

  @Test
  def createShouldFailOnSharedMailboxWhenMissingReadRight(server: GuiceJamesServer): Unit = {
    // Given: andres inbox with a message
    val mailboxProbe: MailboxProbeImpl = server.getProbe(classOf[MailboxProbeImpl])
    val andreInboxId = mailboxProbe.createMailbox(inbox(andreUsername))
    val message: Message = Message.Builder
      .of
      .setSubject("matchedRules")
      .setBody("testmail", StandardCharsets.UTF_8)
      .build
    mailboxProbe.appendMessage(andreUsername.asString, inbox(andreUsername), AppendCommand.from(message)).getMessageId

    // Given: Andre shares rights for Bob to access the share mailbox
    server.getProbe(classOf[ACLProbeImpl])
      .replaceRights(inbox(andreUsername), bobUsername.asString, new MailboxACL.Rfc4314Rights(Right.Lookup, Right.DeleteMessages))

    // Assume Bob set rules via Filter/set
    server.getProbe(classOf[JmapGuiceCustomProbe])
      .setRulesForUser(bobUsername,
        Rule.builder
          .id(Rule.Id.of("1"))
          .name("My first rule")
          .conditionGroup(Rule.Condition.of(Rule.Condition.FixedField.SUBJECT, Rule.Condition.Comparator.CONTAINS, "matchedRules"))
          .action(new Rule.Action.Builder().setMoveTo(Optional.of(new Rule.Action.MoveTo("Processed"))))
          .build)

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter", "urn:apache:james:params:jmap:mail:shares"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${andreInboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |    "FolderFilteringAction/set",
           |    {
           |        "notCreated": {
           |            "c1": {
           |                "type": "forbidden",
           |                "description": "Insufficient rights on the shared mailbox to perform a folder filtering action"
           |            }
           |        }
           |    },
           |    "c1"
           |]""".stripMargin)
  }

  @Test
  def createShouldFailOnSharedMailboxWhenMissingDeleteMessageRight(server: GuiceJamesServer): Unit = {
    // Given: andres inbox with a message
    val mailboxProbe: MailboxProbeImpl = server.getProbe(classOf[MailboxProbeImpl])
    val andreInboxId = mailboxProbe.createMailbox(inbox(andreUsername))
    val message: Message = Message.Builder
      .of
      .setSubject("matchedRules")
      .setBody("testmail", StandardCharsets.UTF_8)
      .build
    mailboxProbe.appendMessage(andreUsername.asString, inbox(andreUsername), AppendCommand.from(message)).getMessageId

    // Given: Andre shares rights for Bob to access the share mailbox
    server.getProbe(classOf[ACLProbeImpl])
      .replaceRights(inbox(andreUsername), bobUsername.asString, new MailboxACL.Rfc4314Rights(Right.Lookup, Right.Read))

    // Assume Bob set rules via Filter/set
    server.getProbe(classOf[JmapGuiceCustomProbe])
      .setRulesForUser(bobUsername,
        Rule.builder
          .id(Rule.Id.of("1"))
          .name("My first rule")
          .conditionGroup(Rule.Condition.of(Rule.Condition.FixedField.SUBJECT, Rule.Condition.Comparator.CONTAINS, "matchedRules"))
          .action(new Rule.Action.Builder().setMoveTo(Optional.of(new Rule.Action.MoveTo("Processed"))))
          .build)

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter", "urn:apache:james:params:jmap:mail:shares"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${andreInboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |    "FolderFilteringAction/set",
           |    {
           |        "notCreated": {
           |            "c1": {
           |                "type": "forbidden",
           |                "description": "Insufficient rights on the shared mailbox to perform a folder filtering action"
           |            }
           |        }
           |    },
           |    "c1"
           |]""".stripMargin)
  }

  @Test
  def createShouldFailWhenTargetOtherUserMailbox(server: GuiceJamesServer): Unit = {
    val andreInboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl]).createMailbox(MailboxPath.inbox(andreUsername))

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${andreInboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "FolderFilteringAction/set",
           |  {
           |    "notCreated": {
           |      "c1": {
           |        "type": "notFound",
           |        "description": "${andreInboxId.serialize()} can not be found"
           |      }
           |    }
           |  },
           |  "c1"
           |]""".stripMargin)
  }

  @Test
  def createShouldRejectUnsupportedProperties(server: GuiceJamesServer): Unit = {
    val mailboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl]).createMailbox(MailboxPath.inbox(bobUsername))

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${mailboxId.serialize()}", "status": "completed"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "FolderFilteringAction/set",
           |  {
           |    "notCreated": {
           |      "c1": {
           |        "type": "invalidArguments",
           |        "description": "Unsupported properties: status"
           |      }
           |    }
           |  },
           |  "c1"
           |]""".stripMargin)
  }

  @Test
  def createShouldFailWhenMissingMailboxId(): Unit = {
    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"notCreated": {
           |			"c1": {
           |				"type": "invalidArguments",
           |				"description": "Missing 'mailboxId' property"
           |			}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def createShouldFailWhenMailboxIdInvalid(): Unit = {
    `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "invalidMailboxId"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].notCreated.c1.type", Matchers.is("invalidArguments"))
      .body("methodResponses[0][1].notCreated.c1.description", Matchers.is(s"${errorInvalidMailboxIdMessage("invalidMailboxId")}"))
  }

  @Test
  def updateStatusCanceledShouldCancelTask(server: GuiceJamesServer): Unit = {
    // This makes the run rules task will wait until the hanging task is completed
    val hangingTask : Task = new MemoryReferenceTask(() => {
      Thread.sleep(2000)
      Task.Result.COMPLETED
    })
    server.getProbe(classOf[TaskManagerProbe])
      .submitTask(hangingTask)

    val taskId: String = createFolderFilteringActionTaskId(server)

    val response: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$taskId": { "status": "canceled" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"updated": {
           |			"$taskId": {}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)
    `given`()
      .spec(webAdminApi)
      .get(taskId + "/await")
    .`then`()
      .body("status", Matchers.is("canceled"))
  }

  @Test
  def updateFilteringActionOnTeamMailboxShouldSucceed(server: GuiceJamesServer): Unit = {
    val teamMailbox = TeamMailbox(DOMAIN, TeamMailboxName.fromString(teamMailboxName).toOption.get)
    server.getProbe(classOf[TeamMailboxProbe])
      .create(teamMailbox)
      .addMember(teamMailbox, bobUsername)
    val teamMailboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl])
      .getMailboxId(TEAM_MAILBOX_NAMESPACE, Username.fromLocalPartWithDomain("team-mailbox", DOMAIN).asString(), teamMailboxName)

    // This makes the run rules task will wait until the hanging task is completed
    val hangingTask : Task = new MemoryReferenceTask(() => {
      Thread.sleep(2000)
      Task.Result.COMPLETED
    })
    server.getProbe(classOf[TaskManagerProbe])
      .submitTask(hangingTask)

    val setCreateResponse: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter", "urn:apache:james:params:jmap:mail:shares"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${teamMailboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString
    val taskId: String = JsonPath.from(setCreateResponse).getString("methodResponses[0][1].created.c1.id")

    val setUpdateResponse: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$taskId": { "status": "canceled" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(setUpdateResponse)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"updated": {
           |			"$taskId": {}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)

    `given`()
      .spec(webAdminApi)
      .get(taskId + "/await")
    .`then`()
      .body("status", Matchers.is("canceled"))
  }

  @Test
  def updateFilteringActionOnShareMailboxShouldSucceed(server: GuiceJamesServer): Unit = {
    // This makes the run rules task will wait until the hanging task is completed
    val hangingTask : Task = new MemoryReferenceTask(() => {
      Thread.sleep(2000)
      Task.Result.COMPLETED
    })
    server.getProbe(classOf[TaskManagerProbe])
      .submitTask(hangingTask)

    // Given: andres inbox with a message
    val mailboxProbe: MailboxProbeImpl = server.getProbe(classOf[MailboxProbeImpl])
    val andreInboxId = mailboxProbe.createMailbox(inbox(andreUsername))
    val message: Message = Message.Builder
      .of
      .setSubject("matchedRules")
      .setBody("testmail", StandardCharsets.UTF_8)
      .build
    mailboxProbe.appendMessage(andreUsername.asString, inbox(andreUsername), AppendCommand.from(message)).getMessageId

    // Given: Andre shares rights for Bob to access the share mailbox
    server.getProbe(classOf[ACLProbeImpl])
      .replaceRights(inbox(andreUsername), bobUsername.asString, new MailboxACL.Rfc4314Rights(Right.Lookup, Right.Read, Right.DeleteMessages))

    // Assume Bob set rules via Filter/set
    server.getProbe(classOf[JmapGuiceCustomProbe])
      .setRulesForUser(bobUsername,
        Rule.builder
          .id(Rule.Id.of("1"))
          .name("My first rule")
          .conditionGroup(Rule.Condition.of(Rule.Condition.FixedField.SUBJECT, Rule.Condition.Comparator.CONTAINS, "matchedRules"))
          .action(new Rule.Action.Builder().setMoveTo(Optional.of(new Rule.Action.MoveTo("Processed"))))
          .build)

    val setCreateResponse: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter", "urn:apache:james:params:jmap:mail:shares"],
           |  "methodCalls": [
           |    ["FolderFilteringAction/set",
           |      {
           |        "create": {
           |          "c1": {"mailboxId": "${andreInboxId.serialize()}"}
           |        }
           |      },
           |      "c1"
           |    ]
           |  ]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    val taskId: String = JsonPath.from(setCreateResponse).getString("methodResponses[0][1].created.c1.id")

    val setUpdateResponse: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$taskId": { "status": "canceled" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(setUpdateResponse)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"updated": {
           |			"$taskId": {}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)

    `given`()
      .spec(webAdminApi)
      .get(taskId + "/await")
    .`then`()
      .body("status", Matchers.is("canceled"))
  }

  @Test
  def cancelCompletedTaskShouldReturnInvalidStatusError(server: GuiceJamesServer): Unit = {
    val taskId: String = createFolderFilteringActionTaskId(server)
    awaitTaskCompletion(taskId)

    val response: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$taskId": { "status": "canceled" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |    "FolderFilteringAction/set",
           |    {
           |        "notUpdated": {
           |            "$taskId": {
           |                "type": "invalidStatus",
           |                "description": "The task was in status `completed` and cannot be canceled",
           |                "properties": [
           |                    "status"
           |                ]
           |            }
           |        }
           |    },
           |    "c1"
           |]""".stripMargin)
  }

  @Test
  def updateShouldReturnNotUpdatedWhenInvalidStatus(): Unit = {
    val taskId: String = TaskId.generateTaskId().asString()

    val response: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$taskId": { "status": "invalid" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"notUpdated": {
           |			"$taskId": {
           |				"type": "invalidArguments",
           |				"description": "Unsupported status 'invalid'"
           |			}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def updateShouldReturnNotUpdatedWhenTaskIdNotFound(): Unit = {
    val notFoundTaskId: String = TaskId.generateTaskId().asString()

    val response: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$notFoundTaskId": { "status": "canceled" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"notUpdated": {
           |			"$notFoundTaskId": {
           |				"type": "notFound",
           |				"description": "Task $notFoundTaskId not found"
           |			}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def updateShouldReturnNotUpdatedWhenMissingStatus(): Unit = {
    val taskId: String = TaskId.generateTaskId().asString()

    val response: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$taskId": {  } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"notUpdated": {
           |			"$taskId": {
           |				"type": "invalidArguments",
           |				"description": "Missing '/status' property"
           |			}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def updateShouldFailWhenInvalidTaskId(): Unit = {
    val response: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "!123": { "status": "canceled" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"error",
           |	{
           |		"type": "invalidArguments",
           |		"description": "$${json-unit.ignore}"
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def updateShouldFailWhenCancelTaskOfOtherUser(server: GuiceJamesServer) : Unit = {
    val taskIdOfBob: String = createFolderFilteringActionTaskId(server)

    val responseOfAndre: String = `given`(baseRequestSpecBuilder(server)
      .setAuth(authScheme(UserCredential(andreUsername, ANDRE_PASSWORD)))
      .addHeader(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .build)
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$taskIdOfBob": { "status": "canceled" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(responseOfAndre)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"notUpdated": {
           |			"$taskIdOfBob": {
           |				"type": "notFound",
           |				"description": "Task $taskIdOfBob not found"
           |			}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def updateShouldFailWhenCancelOtherTaskType() : Unit = {
    val emailRecoveryTaskId: String = createEmailRecoveryTaskId()

    val response: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": { "$emailRecoveryTaskId": { "status": "canceled" } }
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"notUpdated": {
           |			"$emailRecoveryTaskId": {
           |				"type": "notFound",
           |				"description": "Task $emailRecoveryTaskId not found"
           |			}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def updateShouldFailWhenUnknownProperty(): Unit = {
    val taskId: String = TaskId.generateTaskId().asString()
    val response: String = `given`
      .body(
        s"""{
           |	"using": [
           |		"urn:ietf:params:jmap:core",
           |		"com:linagora:params:jmap:filter"
           |	],
           |	"methodCalls": [
           |		[
           |			"FolderFilteringAction/set",
           |			{
           |				"update": {
           |					"$taskId": {
           |						"status": "canceled",
           |						"unknownProperty": "will get rejected"
           |					}
           |				}
           |			},
           |			"c1"
           |		]
           |	]
           |}""".stripMargin)
    .when
      .post
    .`then`
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |	"FolderFilteringAction/set",
           |	{
           |		"notUpdated": {
           |			"$taskId": {
           |				"type": "invalidArguments",
           |				"description": "Unsupported properties: unknownProperty"
           |			}
           |		}
           |	},
           |	"c1"
           |]""".stripMargin)
  }

  @Test
  def updateShouldCancelTheTaskCreatedByTheSameCall(server: GuiceJamesServer): Unit = {
    val mailboxId = provisionBobInbox(server)

    val (previousId, response) = withPreviousWaitingTask(server, mailboxId) { previousId =>
      postFolderFilteringRequest(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "createdIds": {"x": "$previousId"},
           |  "methodCalls": [
           |    ["FolderFilteringAction/set", {
           |      "create": {"x": {"mailboxId": "$mailboxId"}},
           |      "update": {"#x": {"status": "canceled"}}
           |    }, "c1"]
           |  ]
           |}""".stripMargin)
    }

    val createdId = createdTaskId(response)
    assertThatJson(response)
      .inPath("methodResponses[0][1].updated")
      .isEqualTo(s"""{"$createdId": {}}""")
    awaitTaskStatus(createdId, "canceled")
    awaitTaskStatus(previousId, "completed")
  }

  @Test
  def updateShouldCancelThePreviousTaskWhenTheSameCallCreationFails(server: GuiceJamesServer): Unit = {
    val mailboxId = provisionBobInbox(server)

    val (previousId, response) = withPreviousWaitingTask(server, mailboxId) { previousId =>
      postFolderFilteringRequest(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "createdIds": {"x": "$previousId"},
           |  "methodCalls": [
           |    ["FolderFilteringAction/set", {
           |      "create": {"x": {"unknown": "property"}},
           |      "update": {"#x": {"status": "canceled"}}
           |    }, "c1"]
           |  ]
           |}""".stripMargin)
    }

    assertThatJson(response)
      .inPath("methodResponses[0][1].notCreated.x.type")
      .isEqualTo("invalidArguments")
    assertThatJson(response)
      .inPath("methodResponses[0][1].updated")
      .isEqualTo(s"""{"$previousId": {}}""")
    awaitTaskStatus(previousId, "canceled")
  }

  @Test
  def updateShouldRejectSeveralKeysTargetingTheSameTask(server: GuiceJamesServer): Unit = {
    val mailboxId = provisionBobInbox(server)

    val (previousId, response) = withPreviousWaitingTask(server, mailboxId) { previousId =>
      postFolderFilteringRequest(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "createdIds": {"x": "$previousId"},
           |  "methodCalls": [
           |    ["FolderFilteringAction/set", {
           |      "create": {"y": {"mailboxId": "$mailboxId"}},
           |      "update": {
           |        "#x": {"status": "canceled"},
           |        "$previousId": {"status": "canceled"}
           |      }
           |    }, "c1"],
           |    ["FolderFilteringAction/get", {"ids": ["#y"]}, "c2"]
           |  ]
           |}""".stripMargin)
    }

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""["error", {
           |  "type": "invalidArguments",
           |  "description": "Multiple update keys resolve to the same folder filtering action: '#x', '$previousId'"
           |}, "c1"]""".stripMargin)
    assertThatJson(response)
      .inPath("methodResponses[1][1].notFound")
      .isEqualTo("""["#y"]""")
    awaitTaskStatus(previousId, "completed")
  }

  @Test
  def updateShouldReportATargetWithAnUnknownCreationId(): Unit = {
    val response = postFolderFilteringRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
         |  "methodCalls": [
         |    ["FolderFilteringAction/set", {"update": {"#unknown": {"status": "canceled"}}}, "c1"]
         |  ]
         |}""".stripMargin)

    assertThatJson(response)
      .inPath("methodResponses[0][1]")
      .isEqualTo(
        s"""{
           |  "notUpdated": {
           |    "#unknown": {
           |      "type": "invalidArguments",
           |      "description": "$${json-unit.regex}Unable to resolve folder filtering action reference '#unknown': .*"
           |    }
           |  }
           |}""".stripMargin)
  }

  @Test
  def createdIdsShouldLetTheNextRequestGetTheCreatedTask(server: GuiceJamesServer): Unit = {
    val mailboxId = provisionBobInbox(server)

    val createResponse = postFolderFilteringRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
         |  "createdIds": {},
         |  "methodCalls": [
         |    ["FolderFilteringAction/set", {"create": {"x": {"mailboxId": "$mailboxId"}}}, "c1"]
         |  ]
         |}""".stripMargin)
    val createdId = createdTaskId(createResponse)
    assertThatJson(createResponse)
      .inPath("createdIds")
      .isEqualTo(s"""{"x": "$createdId"}""")

    val getResponse = postFolderFilteringRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
         |  "createdIds": {"x": "$createdId"},
         |  "methodCalls": [
         |    ["FolderFilteringAction/get", {"ids": ["#x"], "properties": ["id"]}, "c1"]
         |  ]
         |}""".stripMargin)
    assertThatJson(getResponse)
      .inPath("methodResponses[0][1].list")
      .isEqualTo(s"""[{"id": "$createdId"}]""")
  }

  @Test
  def updateShouldAcceptAReferenceToACreationIdOfMaximalLength(server: GuiceJamesServer): Unit = {
    val mailboxId = provisionBobInbox(server)
    val longestCreationId = "x".repeat(255)

    val (previousId, response) = withPreviousWaitingTask(server, mailboxId) { previousId =>
      postFolderFilteringRequest(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
           |  "createdIds": {"$longestCreationId": "$previousId"},
           |  "methodCalls": [
           |    ["FolderFilteringAction/set", {"update": {"#$longestCreationId": {"status": "canceled"}}}, "c1"]
           |  ]
           |}""".stripMargin)
    }

    assertThatJson(response)
      .inPath("methodResponses[0][1].updated")
      .isEqualTo(s"""{"$previousId": {}}""")
  }

  private def provisionBobInbox(server: GuiceJamesServer): String =
    server.getProbe(classOf[MailboxProbeImpl])
      .createMailbox(MailboxPath.inbox(bobUsername))
      .serialize()

  private def withPreviousWaitingTask(server: GuiceJamesServer, mailboxId: String)(scenario: String => String): (String, String) = {
    val scenarioDone = new CountDownLatch(1)
    server.getProbe(classOf[TaskManagerProbe])
      .submitTask(new MemoryReferenceTask(() => {
        scenarioDone.await(1, TimeUnit.MINUTES)
        Task.Result.COMPLETED
      }))

    try {
      val previousId = createTask(mailboxId)
      (previousId, scenario(previousId))
    } finally {
      scenarioDone.countDown()
    }
  }

  private def createTask(mailboxId: String): String =
    createdTaskId(postFolderFilteringRequest(
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:filter"],
         |  "methodCalls": [
         |    ["FolderFilteringAction/set", {"create": {"x": {"mailboxId": "$mailboxId"}}}, "c1"]
         |  ]
         |}""".stripMargin))

  private def postFolderFilteringRequest(request: String): String =
    `given`
      .body(request)
    .when
      .post
    .`then`
      .log().ifValidationFails()
      .statusCode(SC_OK)
      .contentType(JSON)
      .extract
      .body
      .asString

  private def createdTaskId(response: String): String =
    JsonPath.from(response).getString("methodResponses[0][1].created.x.id")

  private def awaitTaskStatus(taskId: String, status: String): ValidatableResponse =
    `given`()
      .spec(webAdminApi)
      .get(taskId + "/await")
    .`then`()
      .body("status", Matchers.is(status))
}
