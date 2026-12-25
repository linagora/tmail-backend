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
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

import com.google.common.hash.Hashing
import com.linagora.tmail.james.common.EncryptHelper.uploadPublicKey
import com.linagora.tmail.james.common.LinagoraEmailSendMethodContract.{BOB_INBOX_PATH, HTML_BODY, bobSendsAMailToAndre, getBobInboxId}
import com.linagora.tmail.team.{TeamMailbox, TeamMailboxProbe}
import io.netty.handler.codec.http.HttpHeaderNames.ACCEPT
import io.restassured.RestAssured.{`given`, requestSpecification}
import io.restassured.http.ContentType.JSON
import io.restassured.specification.RequestSpecification
import net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson
import net.javacrumbs.jsonunit.core.Option
import org.apache.http.HttpStatus
import org.apache.http.HttpStatus.SC_CREATED
import org.apache.james.GuiceJamesServer
import org.apache.james.core.Username
import org.apache.james.jmap.MessageIdProbe
import org.apache.james.jmap.core.ResponseObject.SESSION_STATE
import org.apache.james.jmap.http.UserCredential
import org.apache.james.jmap.rfc8621.contract.Fixture.{ACCEPT_RFC8621_VERSION_HEADER, ANDRE_PASSWORD, BOB_PASSWORD, DOMAIN, authScheme, baseRequestSpecBuilder}
import org.apache.james.jmap.rfc8621.contract.tags.CategoryTags
import org.apache.james.mailbox.DefaultMailboxes
import org.apache.james.mailbox.model.{MailboxConstants, MailboxId, MailboxPath, MessageId, MessageResult, MultimailboxesSearchQuery, SearchQuery}
import org.apache.james.mime4j.dom.Message
import org.apache.james.modules.MailboxProbeImpl
import org.apache.james.utils.DataProbeImpl
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.awaitility.Awaitility
import org.awaitility.Durations.ONE_HUNDRED_MILLISECONDS
import org.awaitility.core.ConditionFactory
import org.hamcrest.Matchers.{equalTo, notNullValue, nullValue}
import org.junit.jupiter.api.{BeforeEach, Tag, Test}
import play.api.libs.json.{JsObject, JsString, JsValue, Json}

import scala.jdk.CollectionConverters._

object LinagoraEmailSendMethodContract {
  case class TestContext(bobUsername: Username, andreUsername: Username, cedricUsername: Username) {
    val bobAccountId: String = accountId(bobUsername)
    val andreAccountId: String = accountId(andreUsername)
  }

  private val currentContext: AtomicReference[TestContext] = new AtomicReference[TestContext]()

  private def bobUsername: Username = currentContext.get().bobUsername

  private def andreUsername: Username = currentContext.get().andreUsername

  private def accountId(username: Username): String =
    Hashing.sha256().hashString(username.asString(), StandardCharsets.UTF_8).toString

  def MESSAGE: Message = Message.Builder.of
    .setSubject("test")
    .setSender(bobUsername.asString)
    .setFrom(bobUsername.asString)
    .setTo(bobUsername.asString)
    .setBody("test mail", StandardCharsets.UTF_8)
    .build

  val MESSAGE_PREVIEW: String = "test mail"

  def BOB_INBOX_PATH: MailboxPath = MailboxPath.inbox(bobUsername)
  val HTML_BODY: String = "<!DOCTYPE html><html><head><title></title></head><body><div>I have the most <b>brilliant</b> plan. Let me tell you all about it. What we do is, we</div></body></html>"

  def bobSendsAMailToAndre(server: GuiceJamesServer): String =
    bobSendsAMailToAndre(server, bobUsername, andreUsername)

  def bobSendsAMailToAndre(server: GuiceJamesServer, bob: Username, andre: Username): String =
    s"""
       |{
       |  "using": [
       |    "urn:ietf:params:jmap:core",
       |    "urn:ietf:params:jmap:mail",
       |    "urn:ietf:params:jmap:submission",
       |    "com:linagora:params:jmap:pgp"
       |  ],
       |  "methodCalls": [
       |    [
       |      "Email/send",
       |      {
       |        "accountId": "${accountId(bob)}",
       |        "create": {
       |          "K87": {
       |            "email/create": {
       |              "from": [{"email": "${bob.asString}"}],
       |              "mailboxIds": {
       |                "${getInboxId(server, bob).serialize}": true
       |              },
       |              "subject": "World domination",
       |              "htmlBody": [
       |                {
       |                  "partId": "a49d",
       |                  "type": "text/html"
       |                }
       |              ],
       |              "bodyValues": {
       |                "a49d": {
       |                  "value": "$HTML_BODY",
       |                  "isTruncated": false,
       |                  "isEncodingProblem": false
       |                }
       |              }
       |            },
       |            "emailSubmission/set": {
       |              "envelope": {
       |                "mailFrom": {
       |                  "email": "${bob.asString}"
       |                },
       |                "rcptTo": [
       |                  {
       |                    "email": "${andre.asString}"
       |                  }
       |                ]
       |              }
       |            }
       |          }
       |        }
       |      },
       |      "c1"
       |    ]
       |  ]
       |}""".stripMargin

  def getBobInboxId(server: GuiceJamesServer): MailboxId =
    getInboxId(server, bobUsername)

  private def getInboxId(server: GuiceJamesServer, username: Username): MailboxId =
    server.getProbe(classOf[MailboxProbeImpl])
      .getMailboxId(MailboxConstants.USER_NAMESPACE, username.asString, MailboxConstants.INBOX)
}

trait LinagoraEmailSendMethodContract {
  def bobUsername: Username = LinagoraEmailSendMethodContract.currentContext.get().bobUsername

  def bobAccountId: String = LinagoraEmailSendMethodContract.currentContext.get().bobAccountId

  def andreUsername: Username = LinagoraEmailSendMethodContract.currentContext.get().andreUsername

  def andreAccountId: String = LinagoraEmailSendMethodContract.currentContext.get().andreAccountId

  def cedricUsername: Username = LinagoraEmailSendMethodContract.currentContext.get().cedricUsername

  private lazy val slowPacedPollInterval: Duration = ONE_HUNDRED_MILLISECONDS
  private lazy val calmlyAwait: ConditionFactory = Awaitility.`with`
    .pollInterval(slowPacedPollInterval)
    .and.`with`.pollDelay(slowPacedPollInterval)
    .await
  private lazy val awaitAtMostTenSeconds: ConditionFactory = calmlyAwait.atMost(10, TimeUnit.SECONDS)

  @BeforeEach
  def setUp(server: GuiceJamesServer): Unit = {
    val uniqueSuffix = UUID.randomUUID().toString.replace("-", "").take(8)
    val bob = Username.fromLocalPartWithDomain(s"bob$uniqueSuffix", DOMAIN)
    val andre = Username.fromLocalPartWithDomain(s"andre$uniqueSuffix", DOMAIN)
    val cedric = Username.fromLocalPartWithDomain(s"cedric$uniqueSuffix", DOMAIN)
    LinagoraEmailSendMethodContract.currentContext.set(LinagoraEmailSendMethodContract.TestContext(bob, andre, cedric))

    server.getProbe(classOf[DataProbeImpl])
      .fluent()
      .addDomain(DOMAIN.asString)
      .addUser(bobUsername.asString(), BOB_PASSWORD)
      .addUser(andreUsername.asString, ANDRE_PASSWORD)

    requestSpecification = baseRequestSpecBuilder(server)
      .setAuth(authScheme(UserCredential(bobUsername, BOB_PASSWORD)))
      .addHeader(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .build()

    val mailboxProbe: MailboxProbeImpl = server.getProbe(classOf[MailboxProbeImpl])
    mailboxProbe.createMailbox(BOB_INBOX_PATH)
    mailboxProbe.createMailbox(MailboxPath.inbox(andreUsername))

    uploadPublicKey(bobAccountId, requestSpecification)
  }

  def randomMessageId: MessageId

  private def buildAndreRequestSpecification(server: GuiceJamesServer): RequestSpecification =
    baseRequestSpecBuilder(server)
      .setAuth(authScheme(UserCredential(andreUsername, ANDRE_PASSWORD)))
      .addHeader(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .build

  private def listAllMessageResult(guiceJamesServer: GuiceJamesServer, username: Username): List[MessageResult] =
    guiceJamesServer.getProbe(classOf[MailboxProbeImpl])
      .searchMessage(MultimailboxesSearchQuery.from(SearchQuery.of(SearchQuery.all())).build, username.asString(), 100)
      .asScala
      .flatMap(messageId => guiceJamesServer.getProbe(classOf[MessageIdProbe]).getMessages(messageId, username).asScala.headOption)
      .toList

  @Test
  def tooManyCreationsShouldReturnRequestTooLarge(): Unit = {
    val creations: String = (1 to 600)
      .map(index => s""""K$index": {}""")
      .mkString(",")

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail", "urn:ietf:params:jmap:submission", "com:linagora:params:jmap:pgp"],
           |  "methodCalls": [[
           |    "Email/send",
           |    {
           |      "accountId": "$bobAccountId",
           |      "create": { $creations }
           |    },
           |    "c1"
           |  ]]
           |}""".stripMargin)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "error",
           |  {
           |    "type": "requestTooLarge",
           |    "description": "Too many items in an Email/send request. Got 600 items instead of maximum 500."
           |  },
           |  "c1"
           |]""".stripMargin)
  }

  @Test
  def tooManyEmailsToUpdateOnSuccessShouldReturnRequestTooLarge(): Unit =
    assertMoreReferencesThanSetMaxSizeAreRejected("onSuccessUpdateEmail",
      count => (1 to count).map(index => s""""#K$index": {"keywords/flagged": true}""").mkString("{", ",", "}"))

  @Test
  def tooManyEmailsToDestroyOnSuccessShouldReturnRequestTooLarge(): Unit =
    assertMoreReferencesThanSetMaxSizeAreRejected("onSuccessDestroyEmail",
      count => (1 to count).map(index => s""""#K$index"""").mkString("[", ",", "]"))

  private def assertMoreReferencesThanSetMaxSizeAreRejected(property: String, references: Int => String): Unit = {
    // none of the 500 creations is valid: no mail is sent
    val creations: String = (1 to 500).map(index => s""""K$index": {}""").mkString(",")

    val response: String = `given`
      .body(
        s"""{
           |  "using": ["urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail", "urn:ietf:params:jmap:submission", "com:linagora:params:jmap:pgp"],
           |  "methodCalls": [
           |    ["Email/send", {"accountId": "$bobAccountId", "create": {$creations}, "$property": ${references(501)}}, "c1"],
           |    ["Email/send", {"accountId": "$bobAccountId", "create": {$creations}, "$property": ${references(500)}}, "c2"]
           |  ]
           |}""".stripMargin)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .inPath("methodResponses[0]")
      .isEqualTo(
        s"""[
           |  "error",
           |  {
           |    "type": "requestTooLarge",
           |    "description": "Too many items in $property of an Email/send request. Got 501 items instead of maximum 500."
           |  },
           |  "c1"
           |]""".stripMargin)
    assertThatJson(response)
      .inPath("methodResponses[1][0]")
      .isEqualTo("Email/send")
  }

  @Test
  def emailSendShouldReturnSuccess(server: GuiceJamesServer): Unit = {
    val response: String = `given`
      .body(bobSendsAMailToAndre(server))
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(
        s"""
           |{
           |    "sessionState": "${SESSION_STATE.value}",
           |    "methodResponses": [
           |        [
           |            "Email/send",
           |            {
           |                "accountId": "$bobAccountId",
           |                "newState": "$${json-unit.ignore}",
           |                "created": {
           |                    "K87": {
           |                        "emailSubmissionId": "$${json-unit.ignore}",
           |                        "emailId": "$${json-unit.ignore}",
           |                        "blobId": "$${json-unit.ignore}",
           |                        "threadId": "$${json-unit.ignore}",
           |                        "size": "$${json-unit.ignore}"
           |                    }
           |                }
           |            },
           |            "c1"
           |        ]
           |    ]
           |}""".stripMargin)
  }

  @Test
  def emailSendShouldAddAnEmailInTargetMailbox(server: GuiceJamesServer) : Unit = {
    `given`
      .body(bobSendsAMailToAndre(server))
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    awaitAtMostTenSeconds.untilAsserted { () =>
      val listBobMessageResult: List[MessageResult] = listAllMessageResult(server, bobUsername )
      assertThat(listBobMessageResult.size).
        isEqualTo(1)
      assertThat(listBobMessageResult.head.getMailboxId)
        .isEqualTo(getBobInboxId(server))
    }
  }

  @Test
  def emailSendShouldSendMailSuccessfully(server: GuiceJamesServer): Unit = {
    val andreInboxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl])
      .getMailboxId(MailboxConstants.USER_NAMESPACE, andreUsername.asString(), MailboxConstants.INBOX)

    `given`
      .body(bobSendsAMailToAndre(server))
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    awaitAtMostTenSeconds.untilAsserted { () =>
      val listAndreMessageResult: List[MessageResult] = listAllMessageResult(server, andreUsername )

      assertThat(listAndreMessageResult.size)
        .isEqualTo(1)

      assertThat(listAndreMessageResult.head.getMailboxId)
        .isEqualTo(andreInboxId)
    }
  }

  @Test
  def recipientShouldReceiveClearEmailContentWhenTheyDoNotHaveEncryptionEnabled(server: GuiceJamesServer) : Unit = {
    `given`
      .body(bobSendsAMailToAndre(server))
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    awaitAtMostTenSeconds.untilAsserted { () =>
      val listAndreMessageResult: List[MessageResult] = listAllMessageResult(server, andreUsername )

      assertThat(listAndreMessageResult.nonEmpty)
        .isEqualTo(true)

      val andreRequest: String =
        s"""{
           |  "using": [
           |    "urn:ietf:params:jmap:core",
           |    "urn:ietf:params:jmap:mail"],
           |  "methodCalls": [[
           |    "Email/get",
           |    {
           |      "accountId": "$andreAccountId",
           |      "ids": ["${listAndreMessageResult.head.getMessageId.serialize()}"],
           |      "fetchAllBodyValues": true
           |    },
           |    "c1"]]
           |}""".stripMargin

      val andreResponse: String =
        `given`(buildAndreRequestSpecification(server))
          .body(andreRequest)
        .when()
          .post()
        .`then`
          .statusCode(HttpStatus.SC_OK)
          .contentType(JSON)
          .extract()
          .body()
          .asString()

      assertThatJson(andreResponse)
        .inPath("methodResponses[0][1].list[0].bodyValues")
        .isEqualTo(
          s"""{
             |    "2": {
             |        "value": "I have the most brilliant plan. Let me tell you all about it. What we do is, we",
             |        "isEncodingProblem": false,
             |        "isTruncated": false
             |    },
             |    "3": {
             |        "value": "$HTML_BODY",
             |        "isEncodingProblem": false,
             |        "isTruncated": false
             |    }
             |}""".stripMargin)
      }
  }

  @Test
  @Tag(CategoryTags.BASIC_FEATURE)
  def emailSendShouldSuccessWhenMixed(server: GuiceJamesServer) : Unit = {
    val request: String =
      s"""{
         |    "using": [
         |        "urn:ietf:params:jmap:core",
         |        "urn:ietf:params:jmap:mail",
         |        "urn:ietf:params:jmap:submission",
         |        "com:linagora:params:jmap:pgp"
         |    ],
         |    "methodCalls": [
         |        [
         |            "Email/send",
         |            {
         |                "accountId": "$bobAccountId",
         |                "create": {
         |                    "K87": {
         |                        "email/create": {
         |                            "from": [{"email": "${bobUsername.asString}"}],
         |                            "mailboxIds": {
         |                                "${getBobInboxId(server).serialize}": true
         |                            },
         |                            "subject": "World domination",
         |                            "htmlBody": [
         |                                {
         |                                    "partId": "a49d",
         |                                    "type": "text/html"
         |                                }
         |                            ],
         |                            "bodyValues": {
         |                                "a49d": {
         |                                    "value": "$HTML_BODY",
         |                                    "isTruncated": false,
         |                                    "isEncodingProblem": false
         |                                }
         |                            }
         |                        },
         |                        "emailSubmission/set": {
         |                            "envelope": {
         |                                "mailFrom": {
         |                                    "email": "${bobUsername.asString}"
         |                                },
         |                                "rcptTo": [
         |                                    {
         |                                        "email": "${andreUsername.asString}"
         |                                    }
         |                                ]
         |                            }
         |                        }
         |                    },
         |                    "K88": {
         |                        "email/create": {
         |                            "from": [{"email": "${bobUsername.asString}"}],
         |                            "mailboxIds": {
         |                                "${getBobInboxId(server).serialize}": true
         |                            },
         |                            "subject": "World domination 88"
         |                        },
         |                        "emailSubmission/set": {
         |                            "envelope": {
         |                                "mailFrom": {
         |                                    "email": "${bobUsername.asString}"
         |                                },
         |                                "rcptTo": [
         |                                    {
         |                                        "email": "${andreUsername.asString}"
         |                                    }
         |                                ]
         |                            }
         |                        }
         |                    },
         |                    "K89": {
         |                        "email/create": {
         |                            "from": [{"email": "${bobUsername.asString}"}],
         |                            "mailboxIds": {
         |                                "${getBobInboxId(server).serialize}": true
         |                            },
         |                            "subject": "World domination 89"
         |                        },
         |                        "emailSubmission/set": {
         |                            "envelope": {
         |                                "mailFrom": {
         |                                    "email": "${bobUsername.asString}"
         |                                },
         |                                "rcptTo": [
         |                                    {
         |                                        "email": "${andreUsername.asString}"
         |                                    }
         |                                ]
         |                            }
         |                        }
         |                    }
         |                },
         |                "onSuccessUpdateEmail": {
         |                    "#K87": {
         |                        "keywords": {
         |                            "$$sent": true
         |                        }
         |                    }
         |                },
         |                "onSuccessDestroyEmail": ["#K88", "#K89"]
         |            },
         |            "c1"
         |        ]
         |    ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    val messageIds: collection.Seq[JsValue] = ((Json.parse(response)
      \\ "methodResponses")
      .head \\ "created" )
      .head  \\ "emailId"
    val k87MessageId: String = messageIds.head.asInstanceOf[JsString].value
    val k88MessageId: String = messageIds(1).asInstanceOf[JsString].value
    val k89MessageId: String = messageIds(2).asInstanceOf[JsString].value

    assertThatJson(response)
      .when(Option.IGNORING_ARRAY_ORDER)
      .isEqualTo(
        s"""{
           |    "sessionState": "${SESSION_STATE.value}",
           |    "methodResponses": [
           |        [
           |            "Email/send",
           |            {
           |                "accountId": "$bobAccountId",
           |                "newState": "$${json-unit.ignore}",
           |                "created": {
           |                    "K87": {
           |                        "emailSubmissionId": "$${json-unit.ignore}",
           |                        "emailId": "$${json-unit.ignore}",
           |                        "blobId": "$${json-unit.ignore}",
           |                        "threadId": "$${json-unit.ignore}",
           |                        "size": "$${json-unit.ignore}"
           |                    },
           |                    "K88": {
           |                        "emailSubmissionId": "$${json-unit.ignore}",
           |                        "emailId": "$${json-unit.ignore}",
           |                        "blobId": "$${json-unit.ignore}",
           |                        "threadId": "$${json-unit.ignore}",
           |                        "size": "$${json-unit.ignore}"
           |                    },
           |                    "K89": {
           |                        "emailSubmissionId": "$${json-unit.ignore}",
           |                        "emailId": "$${json-unit.ignore}",
           |                        "blobId": "$${json-unit.ignore}",
           |                        "threadId": "$${json-unit.ignore}",
           |                        "size": "$${json-unit.ignore}"
           |                    }
           |                }
           |            },
           |            "c1"
           |        ],
           |        [
           |            "Email/set",
           |            {
           |                "accountId": "$bobAccountId",
           |                "oldState": "$${json-unit.ignore}",
           |                "newState": "$${json-unit.ignore}",
           |                "updated": {
           |                    "$k87MessageId": null
           |                },
           |                "destroyed": [
           |                    "$k88MessageId",
           |                    "$k89MessageId"
           |                ]
           |            },
           |            "c1"
           |        ]
           |    ]
           |}""".stripMargin)
  }

  @Test
  def emailSendShouldSendMailSuccessfullyToSelf(server: GuiceJamesServer): Unit = {
    val bobDraftMailBoxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl])
      .createMailbox( MailboxPath.forUser(bobUsername, DefaultMailboxes.DRAFTS))

    val request: String =
      s"""
         |{
         |  "using": [
         |    "urn:ietf:params:jmap:core",
         |    "urn:ietf:params:jmap:mail",
         |    "urn:ietf:params:jmap:submission",
         |    "com:linagora:params:jmap:pgp"
         |  ],
         |  "methodCalls": [
         |    [
         |      "Email/send",
         |      {
         |        "accountId": "$bobAccountId",
         |        "create": {
         |          "K87": {
         |            "email/create": {
         |              "from": [{"email": "${bobUsername.asString}"}],
         |              "mailboxIds": {
         |                "${bobDraftMailBoxId.serialize}": true
         |              },
         |              "subject": "World domination",
         |              "htmlBody": [
         |                {
         |                  "partId": "a49d",
         |                  "type": "text/html"
         |                }
         |              ],
         |              "bodyValues": {
         |                "a49d": {
         |                  "value": "$HTML_BODY",
         |                  "isTruncated": false,
         |                  "isEncodingProblem": false
         |                }
         |              }
         |            },
         |            "emailSubmission/set": {
         |              "envelope": {
         |                "mailFrom": {
         |                  "email": "${bobUsername.asString}"
         |                },
         |                "rcptTo": [
         |                  {
         |                    "email": "${bobUsername.asString}"
         |                  }
         |                ]
         |              }
         |            }
         |          }
         |        }
         |      },
         |      "c1"
         |    ]
         |  ]
         |}""".stripMargin

    `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    val bobInboxId: MailboxId = getBobInboxId(server)
    awaitAtMostTenSeconds.untilAsserted { () =>
      assertThat(listAllMessageResult(server, bobUsername)
        .map(result => result.getMailboxId)
        .asJava)
        .containsExactlyInAnyOrder(bobDraftMailBoxId, bobInboxId)
    }
  }

  @Test
  def emailSendShouldSendMailSuccessfullyToBothRecipients(server: GuiceJamesServer): Unit = {
    server.getProbe(classOf[DataProbeImpl])
      .addUser(cedricUsername.asString(), "cedricPassword")

    val cedricInBoxId: MailboxId = server.getProbe(classOf[MailboxProbeImpl])
    .createMailbox(MailboxPath.inbox(cedricUsername))
    val request: String =
      s"""
         |{
         |  "using": [
         |    "urn:ietf:params:jmap:core",
         |    "urn:ietf:params:jmap:mail",
         |    "urn:ietf:params:jmap:submission",
         |    "com:linagora:params:jmap:pgp"
         |  ],
         |  "methodCalls": [
         |    [
         |      "Email/send",
         |      {
         |        "accountId": "$bobAccountId",
         |        "create": {
         |          "K87": {
         |            "email/create": {
         |              "from": [{"email": "${bobUsername.asString}"}],
         |              "mailboxIds": {
         |                "${getBobInboxId(server).serialize}": true
         |              },
         |              "subject": "World domination",
         |              "htmlBody": [
         |                {
         |                  "partId": "a49d",
         |                  "type": "text/html"
         |                }
         |              ],
         |              "bodyValues": {
         |                "a49d": {
         |                  "value": "$HTML_BODY",
         |                  "isTruncated": false,
         |                  "isEncodingProblem": false
         |                }
         |              }
         |            },
         |            "emailSubmission/set": {
         |              "envelope": {
         |                "mailFrom": {
         |                  "email": "${bobUsername.asString}"
         |                },
         |                "rcptTo": [
         |                  {
         |                    "email": "${andreUsername.asString}"
         |                  },
         |                  {
         |                    "email": "${cedricUsername.asString}"
         |                  }
         |                ]
         |              }
         |            }
         |          }
         |        }
         |      },
         |      "c1"
         |    ]
         |  ]
         |}""".stripMargin

    `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    awaitAtMostTenSeconds.untilAsserted { () =>
      val listCedricMessageResult: List[MessageResult] = listAllMessageResult(server, cedricUsername )
      val listAndreMessageResult: List[MessageResult] = listAllMessageResult(server, andreUsername )

      assertSoftly(softly => {
        softly.assertThat(listCedricMessageResult.size)
          .isEqualTo(1)
        softly.assertThat(listAndreMessageResult.size)
          .isEqualTo(1)
      })
    }
  }

  @Test
  def emailSendShouldDeliverOnceWhenImplicitEnvelopeHasTheSameAddressInToAndCc(server: GuiceJamesServer): Unit = {
    val emailCreate: String =
      s"""{
         |  "from": [{"email": "${bobUsername.asString}"}],
         |  "to": [{"email": "${andreUsername.asString}"}],
         |  "cc": [{"email": "${andreUsername.asString}"}],
         |  "mailboxIds": {"${getBobInboxId(server).serialize}": true},
         |  "subject": "World domination",
         |  "textBody": [{"partId": "a49d", "type": "text/plain"}],
         |  "bodyValues": {"a49d": {"value": "Hello", "isTruncated": false, "isEncodingProblem": false}}
         |}""".stripMargin

    assertAndreReceivesASingleMail(server, emailCreate, "{}")
  }

  @Test
  def emailSendShouldDeliverOnceWhenExplicitEnvelopeListsARecipientTwice(server: GuiceJamesServer): Unit = {
    val emailCreate: String =
      s"""{
         |  "from": [{"email": "${bobUsername.asString}"}],
         |  "to": [{"email": "${andreUsername.asString}"}],
         |  "mailboxIds": {"${getBobInboxId(server).serialize}": true},
         |  "subject": "World domination",
         |  "textBody": [{"partId": "a49d", "type": "text/plain"}],
         |  "bodyValues": {"a49d": {"value": "Hello", "isTruncated": false, "isEncodingProblem": false}}
         |}""".stripMargin
    val emailSubmission: String =
      s"""{
         |  "envelope": {
         |    "mailFrom": {"email": "${bobUsername.asString}"},
         |    "rcptTo": [{"email": "${andreUsername.asString}"}, {"email": "${andreUsername.asString}"}]
         |  }
         |}""".stripMargin

    assertAndreReceivesASingleMail(server, emailCreate, emailSubmission)
  }

  private def assertAndreReceivesASingleMail(server: GuiceJamesServer, emailCreate: String, emailSubmission: String): Unit = {
    val request: String =
      s"""{
         |  "using": ["urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail", "urn:ietf:params:jmap:submission", "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Email/send", {
         |      "accountId": "$bobAccountId",
         |      "create": {"K87": {"email/create": $emailCreate, "emailSubmission/set": $emailSubmission}}
         |    }, "c1"]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .inPath("methodResponses[0][1].created.K87")
      .isObject

    awaitAtMostTenSeconds.untilAsserted { () =>
      assertThat(listAllMessageResult(server, andreUsername).size).isEqualTo(1)
    }
  }

  @Test
  def emailSendShouldNotCreatedWhenMailboxIdInvalid(): Unit = {
    val request: String =
      s"""
         |{
         |  "using": [
         |    "urn:ietf:params:jmap:core",
         |    "urn:ietf:params:jmap:mail",
         |    "urn:ietf:params:jmap:submission",
         |    "com:linagora:params:jmap:pgp"
         |  ],
         |  "methodCalls": [
         |    [
         |      "Email/send",
         |      {
         |        "accountId": "$bobAccountId",
         |        "create": {
         |          "K87": {
         |            "email/create": {
         |              "mailboxIds": {
         |                "invalid": true
         |              },
         |              "subject": "World domination",
         |              "htmlBody": [
         |                {
         |                  "partId": "a49d",
         |                  "type": "text/html"
         |                }
         |              ],
         |              "bodyValues": {
         |                "a49d": {
         |                  "value": "$HTML_BODY",
         |                  "isTruncated": false,
         |                  "isEncodingProblem": false
         |                }
         |              }
         |            },
         |            "emailSubmission/set": {
         |              "envelope": {
         |                "mailFrom": {
         |                  "email": "${bobUsername.asString}"
         |                },
         |                "rcptTo": [
         |                  {
         |                    "email": "${andreUsername.asString}"
         |                  }
         |                ]
         |              }
         |            }
         |          }
         |        }
         |      },
         |      "c1"
         |    ]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(
        s"""
           |{
           |    "sessionState": "${SESSION_STATE.value}",
           |    "methodResponses": [
           |        [
           |            "Email/send",
           |            {
           |                "accountId": "$bobAccountId",
           |                "newState": "$${json-unit.ignore}",
           |                "notCreated": {
           |                    "K87": {
           |                        "type": "invalidArguments",
           |                        "description": "$${json-unit.ignore}"
           |                    }
           |                }
           |            },
           |            "c1"
           |        ]
           |    ]
           |}""".stripMargin)

    val errorDescription: String = ((Json.parse(response)
      \\ "methodResponses")
      .head \\ "description" )
      .head.asInstanceOf[JsString].value

    assertThat(errorDescription)
      .contains("'/mailboxIds/invalid' property is not valid")
  }

  @Test
  def emailSendShouldNotCreatedWhenEmailCreateRequestCanNotDeserialize(server: GuiceJamesServer) : Unit = {
    val request: String =
      s"""
         |{
         |  "using": [
         |    "urn:ietf:params:jmap:core",
         |    "urn:ietf:params:jmap:mail",
         |    "urn:ietf:params:jmap:submission",
         |    "com:linagora:params:jmap:pgp"
         |  ],
         |  "methodCalls": [
         |    [
         |      "Email/send",
         |      {
         |        "accountId": "$bobAccountId",
         |        "create": {
         |          "K87": {
         |            "email/create": {
         |              "mailboxIds": {
         |                 "${getBobInboxId(server).serialize}": true
         |              },
         |              "unknownProperty": "World domination"
         |            },
         |            "emailSubmission/set": {
         |              "envelope": {
         |                "mailFrom": {
         |                  "email": "${bobUsername.asString}"
         |                },
         |                "rcptTo": [
         |                  {
         |                    "email": "${andreUsername.asString}"
         |                  }
         |                ]
         |              }
         |            }
         |          }
         |        }
         |      },
         |      "c1"
         |    ]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(
        s"""{
           |    "sessionState": "${SESSION_STATE.value}",
           |    "methodResponses": [
           |        [
           |            "Email/send",
           |            {
           |                "accountId": "$bobAccountId",
           |                "newState": "$${json-unit.ignore}",
           |                "notCreated": {
           |                    "K87": {
           |                        "type": "invalidArguments",
           |                        "description": "Some unknown properties were specified",
           |                        "properties": [
           |                            "unknownProperty"
           |                        ]
           |                    }
           |                }
           |            },
           |            "c1"
           |        ]
           |    ]
           |}""".stripMargin)
  }

  @Test
  def emailSendShouldNotCreatedWhenEmailSubmissionSetRequestCanNotDeserialize(server: GuiceJamesServer) : Unit = {
    val request: String =
      s"""
         |{
         |  "using": [
         |    "urn:ietf:params:jmap:core",
         |    "urn:ietf:params:jmap:mail",
         |    "urn:ietf:params:jmap:submission",
         |    "com:linagora:params:jmap:pgp"
         |  ],
         |  "methodCalls": [
         |    [
         |      "Email/send",
         |      {
         |        "accountId": "$bobAccountId",
         |        "create": {
         |          "K87": {
         |            "email/create": {
         |              "mailboxIds": {
         |                 "${getBobInboxId(server).serialize}": true
         |              },
         |              "subject": "World domination"
         |            },
         |            "emailSubmission/set": {
         |              "unknownProperty": "unknown",
         |              "envelope": {
         |                "mailFrom": {
         |                  "email": "${bobUsername.asString}"
         |                },
         |                "rcptTo": [
         |                  {
         |                    "email": "${andreUsername.asString}"
         |                  }
         |                ]
         |              }
         |            }
         |          }
         |        }
         |      },
         |      "c1"
         |    ]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(
        s"""{
           |    "sessionState": "${SESSION_STATE.value}",
           |    "methodResponses": [
           |        [
           |            "Email/send",
           |            {
           |                "accountId": "$bobAccountId",
           |                "newState": "$${json-unit.ignore}",
           |                "notCreated": {
           |                    "K87": {
           |                        "type": "invalidArguments",
           |                        "description": "Some unknown properties were specified",
           |                        "properties": [
           |                            "unknownProperty"
           |                        ]
           |                    }
           |                }
           |            },
           |            "c1"
           |        ]
           |    ]
           |}""".stripMargin)
  }

  @Test
  def envelopeShouldBeOptionalWhenEmailCreateAlreadyDeclare(server: GuiceJamesServer): Unit = {
    val request: String =
      s"""
       |{
       |  "using": [
       |    "urn:ietf:params:jmap:core",
       |    "urn:ietf:params:jmap:mail",
       |    "urn:ietf:params:jmap:submission",
       |    "com:linagora:params:jmap:pgp"
       |  ],
       |  "methodCalls": [
       |    [
       |      "Email/send",
       |      {
       |        "accountId": "$bobAccountId",
       |        "create": {
       |          "K87": {
       |            "email/create": {
       |              "mailboxIds": {
       |                "${getBobInboxId(server).serialize}": true
       |              },
       |              "subject": "World domination",
       |              "to": [{"email": "${andreUsername.asString()}"}],
       |              "from": [{"email": "${bobUsername.asString()}"}],
       |              "sender": [{"email": "${bobUsername.asString()}"}],
       |              "htmlBody": [
       |                {
       |                  "partId": "a49d",
       |                  "type": "text/html"
       |                }
       |              ],
       |              "bodyValues": {
       |                "a49d": {
       |                  "value": "$HTML_BODY",
       |                  "isTruncated": false,
       |                  "isEncodingProblem": false
       |                }
       |              }
       |            },
       |            "emailSubmission/set": {}
       |          }
       |        }
       |      },
       |      "c1"
       |    ]
       |  ]
       |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(
        s"""
           |{
           |    "sessionState": "${SESSION_STATE.value}",
           |    "methodResponses": [
           |        [
           |            "Email/send",
           |            {
           |                "accountId": "$bobAccountId",
           |                "newState": "$${json-unit.ignore}",
           |                "created": {
           |                    "K87": {
           |                        "emailSubmissionId": "$${json-unit.ignore}",
           |                        "emailId": "$${json-unit.ignore}",
           |                        "blobId": "$${json-unit.ignore}",
           |                        "threadId": "$${json-unit.ignore}",
           |                        "size": "$${json-unit.ignore}"
           |                    }
           |                }
           |            },
           |            "c1"
           |        ]
           |    ]
           |}""".stripMargin)
  }

  @Test
  def emailSendShouldRejectForbiddenFrom(server: GuiceJamesServer): Unit =
    assertSendRejected(server, Json.obj("from" -> Json.arr(Json.obj("email" -> "ghost@domain.tld"))),
      Some(validSenderEnvelope), "forbiddenFrom", Seq("from"))

  @Test
  def emailSendShouldRejectForbiddenFromWithImplicitEnvelope(server: GuiceJamesServer): Unit =
    assertSendRejected(server, Json.obj("from" -> Json.arr(Json.obj("email" -> "ghost@domain.tld"))),
      None, "forbiddenFrom", Seq("from"))

  @Test
  def emailSendShouldRejectForbiddenSender(server: GuiceJamesServer): Unit =
    assertSendRejected(server, Json.obj(
      "from" -> Json.arr(Json.obj("email" -> bobUsername.asString)),
      "sender" -> Json.arr(Json.obj("email" -> andreUsername.asString))),
      Some(validSenderEnvelope), "forbiddenFrom", Seq("sender"))

  @Test
  def emailSendShouldReportBothForbiddenHeaders(server: GuiceJamesServer): Unit =
    assertSendRejected(server, Json.obj(
      "from" -> Json.arr(Json.obj("email" -> andreUsername.asString)),
      "sender" -> Json.arr(Json.obj("email" -> andreUsername.asString))),
      Some(validSenderEnvelope), "forbiddenFrom", Seq("from", "sender"))

  @Test
  def emailSendShouldRejectForbiddenEnvelope(server: GuiceJamesServer): Unit =
    assertSendRejected(server, Json.obj("from" -> Json.arr(Json.obj("email" -> bobUsername.asString))),
      Some(validSenderEnvelope ++ Json.obj("mailFrom" -> Json.obj("email" -> "ghost@domain.tld"))),
      "forbiddenMailFrom", Seq("envelope.mailFrom"))

  @Test
  def emailSendShouldPreferForbiddenHeaderOverForbiddenEnvelope(server: GuiceJamesServer): Unit =
    assertSendRejected(server, Json.obj("from" -> Json.arr(Json.obj("email" -> "ghost@domain.tld"))),
      Some(validSenderEnvelope ++ Json.obj("mailFrom" -> Json.obj("email" -> andreUsername.asString))),
      "forbiddenFrom", Seq("from"))

  @Test
  def emailSendShouldRejectMissingFromWithExplicitEnvelope(server: GuiceJamesServer): Unit =
    assertMissingFromRejected(server, Json.obj(), Some(validSenderEnvelope))

  @Test
  def emailSendShouldRejectMissingFromWithImplicitEnvelope(server: GuiceJamesServer): Unit =
    assertMissingFromRejected(server, Json.obj(), None)

  @Test
  def emailSendShouldRejectMissingFromEvenWhenSenderIsPresent(server: GuiceJamesServer): Unit =
    assertMissingFromRejected(server, Json.obj("sender" -> Json.arr(Json.obj("email" -> bobUsername.asString))),
      Some(validSenderEnvelope))

  @Test
  def emailSendShouldRejectEmptyFrom(server: GuiceJamesServer): Unit =
    assertMissingFromRejected(server, Json.obj("from" -> Json.arr()), Some(validSenderEnvelope))

  @Test
  def emailSendShouldRejectNoRecipients(server: GuiceJamesServer): Unit =
    assertSendRejected(server, Json.obj("from" -> Json.arr(Json.obj("email" -> bobUsername.asString))),
      Some(validSenderEnvelope ++ Json.obj("rcptTo" -> Json.arr())), "noRecipients", Seq.empty)

  @Test
  def emailSendShouldRejectADomainFollowingACommentInFrom(server: GuiceJamesServer): Unit =
    // The domain is written as given: mime4j reads bob@domain.tld.evil while jakarta.mail reads bob@domain.tld
    assertSendRejected(server, Json.obj("from" -> Json.arr(Json.obj("email" -> s"${bobUsername.asString}(c).evil"))),
      Some(validSenderEnvelope), "forbiddenFrom", Seq("from"))

  @Test
  def emailSendShouldRejectALocalPartHoldingAnotherAddress(server: GuiceJamesServer): Unit =
    // mime4j reads '<bob@domain.tld> andre@domain.tld', which is not a valid address
    assertSendRejected(server, Json.obj("from" -> Json.arr(Json.obj("email" -> s"<${bobUsername.asString}> ${andreUsername.asString}"))),
      Some(validSenderEnvelope), "forbiddenFrom", Seq("from"))

  @Test
  def emailSendShouldRejectASenderThatDoesNotParse(server: GuiceJamesServer): Unit =
    // MIME4J writes the domain as is, while jakarta.mail rejects a domain ending with a dot.
    // ('bob@domain.tld>' no longer fits: since MIME4J 0.8.16, formatting it drops the '>')
    assertSendRejected(server, Json.obj(
      "from" -> Json.arr(Json.obj("email" -> bobUsername.asString)),
      "sender" -> Json.arr(Json.obj("email" -> s"${bobUsername.asString}."))),
      Some(validSenderEnvelope), "forbiddenFrom", Seq("sender"))

  @Test
  def emailSendShouldRejectAFromFieldNameHoldingAComment(server: GuiceJamesServer): Unit =
    // mime4j reads "From(x):" as a From field while jakarta.mail does not
    assertSendRejected(server, Json.obj(
      "header:From(x):asRaw" -> s" ${andreUsername.asString}",
      "header:From:asAddresses" -> Json.arr(Json.obj("email" -> bobUsername.asString))),
      Some(validSenderEnvelope), "invalidArguments", Seq("header:From(x):asRaw", "header:From:asAddresses"))

  @Test
  def emailSendShouldRejectASenderFieldNameHoldingAComment(server: GuiceJamesServer): Unit =
    assertSendRejected(server, Json.obj(
      "from" -> Json.arr(Json.obj("email" -> bobUsername.asString)),
      "header:Sender(x):asRaw" -> s" ${andreUsername.asString}"),
      Some(validSenderEnvelope), "invalidArguments", Seq("header:Sender(x):asRaw"))

  private def assertMissingFromRejected(server: GuiceJamesServer, headers: JsObject, envelope: scala.Option[JsObject]): Unit = {
    assertSendRejected(server, headers, envelope, "invalidEmail", Seq("from"))

    val request = Json.obj(
      "using" -> Json.arr("urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail"),
      "methodCalls" -> Json.arr(Json.arr("Mailbox/get", Json.obj(
        "accountId" -> bobAccountId,
        "ids" -> Json.arr(getBobInboxId(server).serialize),
        "properties" -> Json.arr("id", "totalEmails")), "c1")))
    val response = `given`.body(request.toString).when.post.`then`
      .statusCode(HttpStatus.SC_OK).contentType(JSON).extract.asString
    assertThatJson(response).inPath("methodResponses[0][1].list[0].totalEmails").isEqualTo(0)
  }

  @Test
  def emailSendShouldDiscloseTheDelegateeWhenRestrictedToSendingOnBehalf(server: GuiceJamesServer): Unit = {
    delegateBobAccountToAndre(sendAs = Some(false))

    val response = sendAsAndreInBobAccount(server, Json.obj())

    assertThatJson(response).inPath("methodResponses[0][1].created.K87").isObject
    awaitAtMostTenSeconds.untilAsserted { () =>
      assertThatJson(senderReceivedByAndre(server))
        .isEqualTo(s"""[{"name": null, "email": "${andreUsername.asString}"}]""")
    }
  }

  @Test
  def emailSendShouldNotDiscloseTheDelegateeByDefault(server: GuiceJamesServer): Unit = {
    delegateBobAccountToAndre(sendAs = None)

    val response = sendAsAndreInBobAccount(server, Json.obj())

    assertThatJson(response).inPath("methodResponses[0][1].created.K87").isObject
    awaitAtMostTenSeconds.untilAsserted { () =>
      assertThatJson(senderReceivedByAndre(server)).isEqualTo("null")
    }
  }

  @Test
  def emailSendShouldAcceptTheDelegateeAsSender(server: GuiceJamesServer): Unit = {
    delegateBobAccountToAndre(sendAs = None)

    val response = sendAsAndreInBobAccount(server, Json.obj("sender" -> Json.arr(Json.obj("email" -> andreUsername.asString))))

    assertThatJson(response).inPath("methodResponses[0][1].created.K87").isObject
  }

  @Test
  def emailSendShouldRejectAnotherSenderWhenRestrictedToSendingOnBehalf(server: GuiceJamesServer): Unit = {
    delegateBobAccountToAndre(sendAs = Some(false))

    val response = sendAsAndreInBobAccount(server, Json.obj("sender" -> Json.arr(Json.obj("email" -> bobUsername.asString))))

    assertThatJson(response).inPath("methodResponses[0][1].notCreated.K87.type").isEqualTo("forbiddenFrom")
    assertThatJson(response).inPath("methodResponses[0][1].notCreated.K87.properties").isEqualTo("""["sender"]""")
  }

  private def delegateBobAccountToAndre(sendAs: scala.Option[Boolean]): Unit = {
    val creation = Json.obj("username" -> andreUsername.asString) ++
      sendAs.map(value => Json.obj("sendAs" -> value)).getOrElse(Json.obj())
    val request = Json.obj(
      "using" -> Json.arr("urn:ietf:params:jmap:core", "urn:apache:james:params:jmap:delegation"),
      "methodCalls" -> Json.arr(Json.arr("Delegate/set", Json.obj(
        "accountId" -> bobAccountId,
        "create" -> Json.obj("d1" -> creation)), "c1")))

    val response = `given`.body(request.toString).when.post.`then`
      .statusCode(HttpStatus.SC_OK).contentType(JSON).extract.asString
    assertThatJson(response).inPath("methodResponses[0][1].created.d1").isObject
  }

  // Andre, acting in Bob's account, sends a mail from Bob to Andre
  private def sendAsAndreInBobAccount(server: GuiceJamesServer, headers: JsObject): String = {
    val email = Json.obj(
      "mailboxIds" -> Json.obj(getBobInboxId(server).serialize -> true),
      "from" -> Json.arr(Json.obj("email" -> bobUsername.asString)),
      "to" -> Json.arr(Json.obj("email" -> andreUsername.asString)),
      "subject" -> "Delegated sending",
      "bodyValues" -> Json.obj("text" -> Json.obj("value" -> "testmail")),
      "textBody" -> Json.arr(Json.obj("partId" -> "text", "type" -> "text/plain"))) ++ headers
    val request = Json.obj(
      "using" -> Json.arr("urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail",
        "urn:ietf:params:jmap:submission", "com:linagora:params:jmap:pgp"),
      "methodCalls" -> Json.arr(Json.arr("Email/send", Json.obj(
        "accountId" -> bobAccountId,
        "create" -> Json.obj("K87" -> Json.obj(
          "email/create" -> email,
          "emailSubmission/set" -> Json.obj("envelope" -> validSenderEnvelope)))), "c1")))

    `given`(buildAndreRequestSpecification(server))
      .body(request.toString)
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract
      .asString
  }

  // The Sender of the single mail Andre received
  private def senderReceivedByAndre(server: GuiceJamesServer): String = {
    val request = Json.obj(
      "using" -> Json.arr("urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail"),
      "methodCalls" -> Json.arr(
        Json.arr("Email/query", Json.obj("accountId" -> andreAccountId,
          "filter" -> Json.obj("inMailbox" -> LinagoraEmailSendMethodContract.getInboxId(server, andreUsername).serialize)), "c1"),
        Json.arr("Email/get", Json.obj("accountId" -> andreAccountId, "properties" -> Json.arr("sender"),
          "#ids" -> Json.obj("resultOf" -> "c1", "name" -> "Email/query", "path" -> "/ids")), "c2")))

    val response = `given`(buildAndreRequestSpecification(server))
      .body(request.toString)
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract
      .asString

    assertThatJson(response).inPath("methodResponses[1][1].list").isArray.hasSize(1)
    Json.stringify((Json.parse(response) \ "methodResponses" \ 1 \ 1 \ "list" \ 0 \ "sender").get)
  }

  private def validSenderEnvelope: JsObject = Json.obj(
    "mailFrom" -> Json.obj("email" -> bobUsername.asString),
    "rcptTo" -> Json.arr(Json.obj("email" -> andreUsername.asString)))

  private def emailSend(server: GuiceJamesServer, creationId: String, headers: JsObject, envelope: scala.Option[JsObject]): String = {
    val email = Json.obj(
      "mailboxIds" -> Json.obj(getBobInboxId(server).serialize -> true),
      "to" -> Json.arr(Json.obj("email" -> andreUsername.asString)),
      "subject" -> "Sender validation",
      "bodyValues" -> Json.obj("text" -> Json.obj("value" -> "testmail")),
      "textBody" -> Json.arr(Json.obj("partId" -> "text", "type" -> "text/plain"))) ++ headers
    val submission = envelope.map(value => Json.obj("envelope" -> value)).getOrElse(Json.obj())
    val request = Json.obj(
      "using" -> Json.arr("urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail",
        "urn:ietf:params:jmap:submission", "com:linagora:params:jmap:pgp"),
      "methodCalls" -> Json.arr(Json.arr("Email/send", Json.obj(
        "accountId" -> bobAccountId,
        "create" -> Json.obj(creationId -> Json.obj("email/create" -> email, "emailSubmission/set" -> submission))), "c1")))

    `given`.body(request.toString).when.post.`then`
      .statusCode(HttpStatus.SC_OK).contentType(JSON).extract.asString
  }

  private def assertSendRejected(server: GuiceJamesServer, headers: JsObject, envelope: scala.Option[JsObject],
                                 errorType: String, properties: Seq[String]): Unit = {
    val response = emailSend(server, "rejected", headers, envelope)
    assertThatJson(response).inPath("methodResponses[0][1].created").isAbsent()
    assertThatJson(response).inPath("methodResponses[0][1].notCreated.rejected.type").isEqualTo(errorType)
    if (properties.nonEmpty) {
      assertThatJson(response).when(Option.IGNORING_ARRAY_ORDER)
        .inPath("methodResponses[0][1].notCreated.rejected.properties").isEqualTo(Json.toJson(properties).toString)
    } else {
      assertThatJson(response).inPath("methodResponses[0][1].notCreated.rejected.properties").isAbsent()
    }
  }

  @Test
  def emailSendShouldAcceptTeamMailboxOfWhichUserIsMember(server: GuiceJamesServer): Unit = {
    val teamMailbox = createTeamMailbox(server)
    server.getProbe(classOf[TeamMailboxProbe]).addMember(teamMailbox, bobUsername)

    assertSendAccepted(server, teamMailbox.asMailAddress.asString)
  }

  @Test
  def emailSendShouldAcceptTeamMailboxAlias(server: GuiceJamesServer): Unit = {
    val teamMailbox = createTeamMailbox(server)
    server.getProbe(classOf[TeamMailboxProbe]).addMember(teamMailbox, bobUsername)
    val alias = s"${teamMailbox.mailboxName.asString()}-alias"
    server.getProbe(classOf[DataProbeImpl]).addUserAliasMapping(alias, DOMAIN.asString, teamMailbox.asMailAddress.asString)

    assertSendAccepted(server, s"$alias@${DOMAIN.asString}")
  }

  @Test
  def emailSendShouldAcceptTeamMailboxOfWhichUserIsExtraSender(server: GuiceJamesServer): Unit = {
    val teamMailbox = createTeamMailbox(server)
    server.getProbe(classOf[TeamMailboxProbe]).addExtraSender(teamMailbox, bobUsername)

    assertSendAccepted(server, teamMailbox.asMailAddress.asString)
  }

  @Test
  def emailSendShouldRejectTeamMailboxOfWhichUserIsReader(server: GuiceJamesServer): Unit = {
    val teamMailbox = createTeamMailbox(server)
    server.getProbe(classOf[TeamMailboxProbe]).addReader(teamMailbox, bobUsername)
    val teamMailboxAddress = teamMailbox.asMailAddress.asString

    assertSendRejected(server, Json.obj("from" -> Json.arr(Json.obj("email" -> teamMailboxAddress))),
      Some(validSenderEnvelope ++ Json.obj("mailFrom" -> Json.obj("email" -> teamMailboxAddress))),
      "forbiddenFrom", Seq("from"))
  }

  private def createTeamMailbox(server: GuiceJamesServer): TeamMailbox = {
    val teamMailbox = TeamMailbox.fromJava(DOMAIN, s"marketing-${UUID.randomUUID().toString.take(8)}").get
    server.getProbe(classOf[TeamMailboxProbe]).create(teamMailbox)
    teamMailbox
  }

  private def assertSendAccepted(server: GuiceJamesServer, from: String): Unit = {
    val response = emailSend(server, "accepted", Json.obj("from" -> Json.arr(Json.obj("email" -> from))),
      Some(validSenderEnvelope ++ Json.obj("mailFrom" -> Json.obj("email" -> from))))

    assertThatJson(response).inPath("methodResponses[0][1].notCreated").isAbsent()
    assertThatJson(response).inPath("methodResponses[0][1].created.accepted.emailSubmissionId").isString
  }

  @Test
  @Tag(CategoryTags.BASIC_FEATURE)
  def emailSendShouldSupportAttachment(server: GuiceJamesServer) : Unit = {
    val payload: Array[Byte] = "123456789\r\n".getBytes(StandardCharsets.UTF_8)

    val uploadResponse: String = `given`
      .basePath("")
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .contentType("text/plain")
      .body(payload)
    .when
      .post(s"/upload/$bobAccountId")
    .`then`
      .statusCode(SC_CREATED)
      .extract
      .body
      .asString

    val blobId: String = Json.parse(uploadResponse).\("blobId").get.asInstanceOf[JsString].value

    val request: String =
      s"""
         |{
         |  "using": [
         |    "urn:ietf:params:jmap:core",
         |    "urn:ietf:params:jmap:mail",
         |    "urn:ietf:params:jmap:submission",
         |    "com:linagora:params:jmap:pgp"
         |  ],
         |  "methodCalls": [
         |    [
         |      "Email/send",
         |      {
         |        "accountId": "$bobAccountId",
         |        "create": {
         |          "K87": {
         |            "email/create": {
         |              "from": [{"email": "${bobUsername.asString}"}],
         |              "mailboxIds": {
         |                "${getBobInboxId(server).serialize}": true
         |              },
         |              "subject": "World domination",
         |              "attachments": [
         |               {
         |                  "blobId": "$blobId",
         |                  "type":"text/plain",
         |                  "charset":"UTF-8",
         |                  "disposition": "attachment"
         |                }
         |              ],
         |              "htmlBody": [
         |                {
         |                  "partId": "a49d",
         |                  "type": "text/html"
         |                }
         |              ],
         |              "bodyValues": {
         |                "a49d": {
         |                  "value": "$HTML_BODY",
         |                  "isTruncated": false,
         |                  "isEncodingProblem": false
         |                }
         |              }
         |            },
         |            "emailSubmission/set": {
         |              "envelope": {
         |                "mailFrom": {
         |                  "email": "${bobUsername.asString}"
         |                },
         |                "rcptTo": [
         |                  {
         |                    "email": "${andreUsername.asString}"
         |                  }
         |                ]
         |              }
         |            }
         |          }
         |        }
         |      },
         |      "c1"
         |    ]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(
        s"""{
           |    "sessionState": "${SESSION_STATE.value}",
           |    "methodResponses": [
           |        [
           |            "Email/send",
           |            {
           |                "accountId": "$bobAccountId",
           |                "newState": "$${json-unit.ignore}",
           |                "created": {
           |                    "K87": {
           |                        "emailSubmissionId": "$${json-unit.ignore}",
           |                        "emailId": "$${json-unit.ignore}",
           |                        "blobId": "$${json-unit.ignore}",
           |                        "threadId": "$${json-unit.ignore}",
           |                        "size": "$${json-unit.ignore}"
           |                    }
           |                }
           |            },
           |            "c1"
           |        ]
           |    ]
           |}""".stripMargin)
  }

  //region onSuccessUpdateEmail & onSuccessDestroyEmail checking
  @Test
  def onSuccessUpdateEmailShouldTriggerAnImplicitEmailSetCall(server: GuiceJamesServer): Unit = {
    val request: String =
      s"""{
         |    "using": [
         |        "urn:ietf:params:jmap:core",
         |        "urn:ietf:params:jmap:mail",
         |        "urn:ietf:params:jmap:submission",
         |        "com:linagora:params:jmap:pgp"
         |    ],
         |    "methodCalls": [
         |        [
         |            "Email/send",
         |            {
         |                "accountId": "$bobAccountId",
         |                "create": {
         |                    "K87": {
         |                        "email/create": {
         |                            "from": [{"email": "${bobUsername.asString}"}],
         |                            "mailboxIds": {
         |                                "${getBobInboxId(server).serialize}": true
         |                            },
         |                            "subject": "World domination",
         |                            "htmlBody": [
         |                                {
         |                                    "partId": "a49d",
         |                                    "type": "text/html"
         |                                }
         |                            ],
         |                            "bodyValues": {
         |                                "a49d": {
         |                                    "value": "$HTML_BODY",
         |                                    "isTruncated": false,
         |                                    "isEncodingProblem": false
         |                                }
         |                            }
         |                        },
         |                        "emailSubmission/set": {
         |                            "envelope": {
         |                                "mailFrom": {
         |                                    "email": "${bobUsername.asString}"
         |                                },
         |                                "rcptTo": [
         |                                    {
         |                                        "email": "${andreUsername.asString}"
         |                                    }
         |                                ]
         |                            }
         |                        }
         |                    }
         |                },
         |                "onSuccessUpdateEmail": {
         |                    "#K87": {
         |                        "keywords": {
         |                            "$$sent": true
         |                        }
         |                    }
         |                }
         |            },
         |            "c1"
         |        ]
         |    ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    val messageIdResult: String = ((Json.parse(response)
      \\ "methodResponses")
      .head \\ "emailId" )
      .head.asInstanceOf[JsString].value

    assertThatJson(response)
      .inPath("methodResponses[1]")
      .isEqualTo(
        s"""
           |[
           |    "Email/set",
           |    {
           |        "accountId": "$bobAccountId",
           |        "oldState": "$${json-unit.ignore}",
           |        "newState": "$${json-unit.ignore}",
           |        "updated": {
           |            "$messageIdResult": null
           |        }
           |    },
           |    "c1"
           |]""".stripMargin)
  }

  @Test
  def emailSendShouldFailWhenOnSuccessUpdateEmailMissesTheCreationIdSharp(): Unit = {
    val request: String =
      s"""
         |{
         |  "using": ["urn:ietf:params:jmap:core",
         |            "urn:ietf:params:jmap:mail",
         |            "urn:ietf:params:jmap:submission",
         |            "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Email/send", {
         |      "accountId": "$bobAccountId",
         |      "create": {
         |        "K87": {
         |            "email/create": {
         |            },
         |            "emailSubmission/set": {
         |            }
         |        }
         |      },
         |      "onSuccessUpdateEmail": {
         |        "notStored": {
         |          "keywords": {"$$sent":true}
         |        }
         |      }
         |    },
         |
         |     "c1"]
         |  ]
         |}
         |""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(s"""{
                    |    "sessionState": "${SESSION_STATE.value}",
                    |    "methodResponses": [
                    |        [
                    |            "error",
                    |            {
                    |                "type": "invalidArguments",
                    |                "description": "notStored cannot be retrieved as storage for Email/send is not yet implemented"
                    |            },
                    |            "c1"
                    |        ]
                    |    ]
                    |}""".stripMargin)
  }

  @Test
  def emailSendShouldFailWhenOnSuccessUpdateEmailDoesNotReferenceACreationWithinThisCall(): Unit = {
    val request: String =
      s"""
         |{
         |  "using": ["urn:ietf:params:jmap:core",
         |            "urn:ietf:params:jmap:mail",
         |            "urn:ietf:params:jmap:submission",
         |            "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Email/send", {
         |      "accountId": "$bobAccountId",
         |      "create": {
         |        "K87": {
         |            "email/create": {
         |            },
         |            "emailSubmission/set": {
         |            }
         |        }
         |      },
         |      "onSuccessUpdateEmail": {
         |        "#badReference": {
         |          "keywords": {"$$sent":true}
         |        }
         |      }
         |    },
         |
         |     "c1"]
         |  ]
         |}
         |""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(s"""{
                    |    "sessionState": "${SESSION_STATE.value}",
                    |    "methodResponses": [
                    |        [
                    |            "error",
                    |            {
                    |                "type": "invalidArguments",
                    |                "description": "#badReference cannot be referenced in current method call"
                    |            },
                    |            "c1"
                    |        ]
                    |    ]
                    |}""".stripMargin)
  }

  @Test
  def onSuccessDestroyEmailShouldTriggerAnImplicitEmailSetCall(server: GuiceJamesServer): Unit = {
    val request: String =
      s"""{
         |    "using": [
         |        "urn:ietf:params:jmap:core",
         |        "urn:ietf:params:jmap:mail",
         |        "urn:ietf:params:jmap:submission",
         |        "com:linagora:params:jmap:pgp"
         |    ],
         |    "methodCalls": [
         |        [
         |            "Email/send",
         |            {
         |                "accountId": "$bobAccountId",
         |                "create": {
         |                    "K87": {
         |                        "email/create": {
         |                            "from": [{"email": "${bobUsername.asString}"}],
         |                            "mailboxIds": {
         |                                "${getBobInboxId(server).serialize}": true
         |                            },
         |                            "subject": "World domination",
         |                            "htmlBody": [
         |                                {
         |                                    "partId": "a49d",
         |                                    "type": "text/html"
         |                                }
         |                            ],
         |                            "bodyValues": {
         |                                "a49d": {
         |                                    "value": "$HTML_BODY",
         |                                    "isTruncated": false,
         |                                    "isEncodingProblem": false
         |                                }
         |                            }
         |                        },
         |                        "emailSubmission/set": {
         |                            "envelope": {
         |                                "mailFrom": {
         |                                    "email": "${bobUsername.asString}"
         |                                },
         |                                "rcptTo": [
         |                                    {
         |                                        "email": "${andreUsername.asString}"
         |                                    }
         |                                ]
         |                            }
         |                        }
         |                    }
         |                },
         |                "onSuccessDestroyEmail": ["#K87"]
         |            },
         |            "c1"
         |        ]
         |    ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    val messageIdResult: String = ((Json.parse(response)
      \\ "methodResponses")
      .head \\ "emailId" )
      .head.asInstanceOf[JsString].value

    assertThatJson(response)
      .inPath("methodResponses[1]")
      .isEqualTo(
        s"""
           |[
           |    "Email/set",
           |    {
           |        "accountId": "$bobAccountId",
           |        "oldState": "$${json-unit.ignore}",
           |        "newState": "$${json-unit.ignore}",
           |        "destroyed": ["$messageIdResult"]
           |    },
           |    "c1"
           |]""".stripMargin)
  }

  @Test
  def emailSendShouldFailWhenOnSuccessDestroyEmailMissesTheCreationIdSharp(): Unit = {
    val request: String =
      s"""
         |{
         |  "using": ["urn:ietf:params:jmap:core",
         |            "urn:ietf:params:jmap:mail",
         |            "urn:ietf:params:jmap:submission",
         |            "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Email/send", {
         |      "accountId": "$bobAccountId",
         |      "create": {
         |        "K87": {
         |            "email/create": {
         |            },
         |            "emailSubmission/set": {
         |            }
         |        }
         |      },
         |      "onSuccessDestroyEmail": ["notFound"]
         |    }, "c1"]
         |  ]
         |}
         |""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(s"""{
                    |    "sessionState": "${SESSION_STATE.value}",
                    |    "methodResponses": [
                    |        [
                    |            "error",
                    |            {
                    |                "type": "invalidArguments",
                    |                "description": "notFound cannot be retrieved as storage for Email/send is not yet implemented"
                    |            },
                    |            "c1"
                    |        ]
                    |    ]
                    |}""".stripMargin)
  }

  @Test
  def emailSendShouldFailWhenOnSuccessDestroyEmailDoesNotReferenceACreationWithinThisCall(): Unit = {
    val request: String =
      s"""
         |{
         |  "using": ["urn:ietf:params:jmap:core",
         |            "urn:ietf:params:jmap:mail",
         |            "urn:ietf:params:jmap:submission",
         |            "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Email/send", {
         |      "accountId": "$bobAccountId",
         |      "create": {
         |        "K87": {
         |            "email/create": {
         |            },
         |            "emailSubmission/set": {
         |            }
         |        }
         |      },
         |      "onSuccessDestroyEmail": ["#notReference"]
         |    }, "c1"]
         |  ]
         |}
         |""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .isEqualTo(s"""{
                    |    "sessionState": "${SESSION_STATE.value}",
                    |    "methodResponses": [
                    |        [
                    |            "error",
                    |            {
                    |                "type": "invalidArguments",
                    |                "description": "#notReference cannot be referenced in current method call"
                    |            },
                    |            "c1"
                    |        ]
                    |    ]
                    |}""".stripMargin)
  }

  @Test
  def implicitSetShouldNotBeAttemptedWhenNotSpecified(server: GuiceJamesServer): Unit = {
    val request : String =
      s"""
         |{
         |  "using": [
         |    "urn:ietf:params:jmap:core",
         |    "urn:ietf:params:jmap:mail",
         |    "urn:ietf:params:jmap:submission",
         |    "com:linagora:params:jmap:pgp"
         |  ],
         |  "methodCalls": [
         |    [
         |      "Email/send",
         |      {
         |        "accountId": "$bobAccountId",
         |        "create": {
         |          "K87": {
         |            "email/create": {
         |              "from": [{"email": "${bobUsername.asString}"}],
         |              "mailboxIds": {
         |                "${getBobInboxId(server).serialize}": true
         |              },
         |              "subject": "World domination",
         |              "htmlBody": [
         |                {
         |                  "partId": "a49d",
         |                  "type": "text/html"
         |                }
         |              ],
         |              "bodyValues": {
         |                "a49d": {
         |                  "value": "$HTML_BODY",
         |                  "isTruncated": false,
         |                  "isEncodingProblem": false
         |                }
         |              }
         |            },
         |            "emailSubmission/set": {
         |              "envelope": {
         |                "mailFrom": {
         |                  "email": "${bobUsername.asString}"
         |                },
         |                "rcptTo": [
         |                  {
         |                    "email": "${andreUsername.asString}"
         |                  }
         |                ]
         |              }
         |            }
         |          }
         |        }
         |      },
         |      "c1"
         |    ]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .inPath("methodResponses[1]")
      .isAbsent()
  }

  @Test
  def tooBigEmailsShouldBeRejected(server: GuiceJamesServer): Unit = {
    val request: String =
      s"""
         |{
         |  "using": [
         |    "urn:ietf:params:jmap:core",
         |    "urn:ietf:params:jmap:mail",
         |    "urn:ietf:params:jmap:submission",
         |    "com:linagora:params:jmap:pgp"
         |  ],
         |  "methodCalls": [
         |    [
         |      "Email/send",
         |      {
         |        "accountId": "$bobAccountId",
         |        "create": {
         |          "K87": {
         |            "email/create": {
         |              "mailboxIds": {
         |                "${getBobInboxId(server).serialize}": true
         |              },
         |              "subject": "World domination",
         |              "htmlBody": [
         |                {
         |                  "partId": "a49d",
         |                  "type": "text/html"
         |                }
         |              ],
         |              "bodyValues": {
         |                "a49d": {
         |                  "value": "${"0123456789\\r\\n".repeat(1024 * 1024)}",
         |                  "isTruncated": false,
         |                  "isEncodingProblem": false
         |                }
         |              }
         |            },
         |            "emailSubmission/set": {
         |              "envelope": {
         |                "mailFrom": {
         |                  "email": "${bobUsername.asString}"
         |                },
         |                "rcptTo": [
         |                  {
         |                    "email": "${bobUsername.asString}"
         |                  }
         |                ]
         |              }
         |            }
         |          }
         |        }
         |      },
         |      "c1"
         |    ]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_BAD_REQUEST)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response)
      .whenIgnoringPaths("detail")
      .isEqualTo(
        s"""{
           |    "type": "urn:ietf:params:jmap:error:limit",
           |    "status": 400,
           |    "limit": "maxSizeRequest"
           |}""".stripMargin)

    val description = assertThatJson(response)
      .inPath("detail")
      .asString()
    description.endsWith("but maximum allowed is 10000000")
    description.startsWith("Request size is exceeded.")
  }

  private def uploadBlob(payload: Array[Byte]): String = {
    val uploadResponse: String = `given`
      .basePath("")
      .header(ACCEPT.toString, ACCEPT_RFC8621_VERSION_HEADER)
      .contentType("text/plain")
      .body(payload)
    .when
      .post(s"/upload/$bobAccountId")
    .`then`
      .statusCode(SC_CREATED)
      .extract
      .body
      .asString

    Json.parse(uploadResponse).\("blobId").get.asInstanceOf[JsString].value
  }

  private def creationWithAttachments(server: GuiceJamesServer, blobIds: Seq[String]): String =
    s"""{
       |  "email/create": {
       |    "from": [{"email": "${bobUsername.asString}"}],
       |    "mailboxIds": {"${getBobInboxId(server).serialize}": true},
       |    "subject": "Attachments",
       |    "attachments": [${blobIds.map(blobId => s"""{"blobId": "$blobId", "type": "text/plain", "disposition": "attachment"}""").mkString(",")}]
       |  },
       |  "emailSubmission/set": {
       |    "envelope": {
       |      "mailFrom": {"email": "${bobUsername.asString}"},
       |      "rcptTo": [{"email": "${andreUsername.asString}"}]
       |    }
       |  }
       |}""".stripMargin

  private def attachments(blobIds: Seq[String]): String =
    if (blobIds.isEmpty) {
      ""
    } else {
      s""",
         |    "attachments": [${blobIds.map(blobId => s"""{"blobId": "$blobId", "type": "text/plain", "disposition": "attachment"}""").mkString(",")}]""".stripMargin
    }

  private def creationWithTextBodyBlob(server: GuiceJamesServer, blobId: String, attachmentBlobIds: Seq[String] = Seq()): String =
    s"""{
       |  "email/create": {
       |    "from": [{"email": "${bobUsername.asString}"}],
       |    "mailboxIds": {"${getBobInboxId(server).serialize}": true},
       |    "subject": "Blob based text body",
       |    "textBody": [{"blobId": "$blobId", "type": "text/plain"}]${attachments(attachmentBlobIds)}
       |  },
       |  "emailSubmission/set": {
       |    "envelope": {
       |      "mailFrom": {"email": "${bobUsername.asString}"},
       |      "rcptTo": [{"email": "${andreUsername.asString}"}]
       |    }
       |  }
       |}""".stripMargin

  private def emailSendThenCount(server: GuiceJamesServer, creations: Map[String, String]): String =
    s"""{
       |  "using": ["urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail", "urn:ietf:params:jmap:submission", "com:linagora:params:jmap:pgp"],
       |  "methodCalls": [
       |    ["Email/send", {
       |      "accountId": "$bobAccountId",
       |      "create": {${creations.map { case (creationId, creation) => s""""$creationId": $creation""" }.mkString(",")}}
       |    }, "c1"],
       |    ["Mailbox/get", {
       |      "accountId": "$bobAccountId",
       |      "ids": ["${getBobInboxId(server).serialize}"],
       |      "properties": ["totalEmails"]
       |    }, "c2"]
       |  ]
       |}""".stripMargin

  @Test
  def emailSendShouldRejectASmallBlobReferencedUntilTheAttachmentSizeLimitIsExceeded(server: GuiceJamesServer): Unit = {
    val blobId = uploadBlob(Array.fill[Byte](100_000)('a'.toByte))

    `given`
      .body(emailSendThenCount(server, Map("K87" -> creationWithAttachments(server, Seq.fill(21)(blobId)))))
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].notCreated.K87.type", equalTo("tooLarge"))
      .body("methodResponses[0][1].notCreated.K87.description",
        equalTo("Attachments of this email exceed the maximum allowed total size of 2000000 bytes (maxSizeAttachmentsPerEmail)"))
      .body("methodResponses[0][1].created", nullValue())
      .body("methodResponses[1][1].list[0].totalEmails", equalTo(0))
  }

  @Test
  def emailSendShouldAcceptAttachmentsUnderTheSizeLimit(server: GuiceJamesServer): Unit = {
    val blobId = uploadBlob(Array.fill[Byte](100_000)('a'.toByte))

    `given`
      .body(emailSendThenCount(server, Map("K87" -> creationWithAttachments(server, Seq.fill(5)(blobId)))))
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].created.K87.emailSubmissionId", notNullValue())
      .body("methodResponses[0][1].notCreated", nullValue())
      .body("methodResponses[1][1].list[0].totalEmails", equalTo(1))
  }

  @Test
  def emailSendShouldAcceptABlobBasedTextBodyUnderTheSizeLimit(server: GuiceJamesServer): Unit = {
    val blobId = uploadBlob("Hello from a blob".getBytes(StandardCharsets.UTF_8))

    `given`
      .body(emailSendThenCount(server, Map("K87" -> creationWithTextBodyBlob(server, blobId))))
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].created.K87.emailSubmissionId", notNullValue())
      .body("methodResponses[0][1].notCreated", nullValue())
      .body("methodResponses[1][1].list[0].totalEmails", equalTo(1))
  }

  @Test
  def emailSendShouldCountABlobBasedTextBodyInTheSizeLimit(server: GuiceJamesServer): Unit = {
    // The attachments alone are exactly at the limit: the one byte body exceeds it
    val attachmentBlobId = uploadBlob(Array.fill[Byte](100_000)('a'.toByte))
    val bodyBlobId = uploadBlob("a".getBytes(StandardCharsets.UTF_8))

    `given`
      .body(emailSendThenCount(server, Map("K87" -> creationWithTextBodyBlob(server, bodyBlobId, Seq.fill(20)(attachmentBlobId)))))
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].notCreated.K87.type", equalTo("tooLarge"))
      .body("methodResponses[0][1].notCreated.K87.description",
        equalTo("Attachments of this email exceed the maximum allowed total size of 2000000 bytes (maxSizeAttachmentsPerEmail)"))
      .body("methodResponses[0][1].created", nullValue())
      .body("methodResponses[1][1].list[0].totalEmails", equalTo(0))
  }

  @Test
  def emailSendShouldRejectASingleAttachmentOverTheSizeLimit(server: GuiceJamesServer): Unit = {
    val blobId = uploadBlob(Array.fill[Byte](2_000_001)('a'.toByte))

    `given`
      .body(emailSendThenCount(server, Map("K87" -> creationWithAttachments(server, Seq(blobId)))))
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].notCreated.K87.type", equalTo("tooLarge"))
      .body("methodResponses[0][1].notCreated.K87.description",
        equalTo("Attachments of this email exceed the maximum allowed total size of 2000000 bytes (maxSizeAttachmentsPerEmail)"))
      .body("methodResponses[1][1].list[0].totalEmails", equalTo(0))
  }

  @Test
  def emailSendShouldProcessOtherCreationsWhenOneExceedsTheAttachmentSizeLimit(server: GuiceJamesServer): Unit = {
    val blobId = uploadBlob(Array.fill[Byte](100_000)('a'.toByte))

    `given`
      .body(emailSendThenCount(server, Map(
        "K87" -> creationWithAttachments(server, Seq(blobId)),
        "K88" -> creationWithAttachments(server, Seq.fill(21)(blobId)))))
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].created.K87.emailSubmissionId", notNullValue())
      .body("methodResponses[0][1].notCreated.K88.type", equalTo("tooLarge"))
      .body("methodResponses[0][1].notCreated.K88.description",
        equalTo("Attachments of this email exceed the maximum allowed total size of 2000000 bytes (maxSizeAttachmentsPerEmail)"))
      .body("methodResponses[1][1].list[0].totalEmails", equalTo(1))
  }

  @Test
  def emailSendShouldAcceptTheMaximumAttachmentCount(server: GuiceJamesServer): Unit = {
    val blobId = uploadBlob("a".getBytes(StandardCharsets.UTF_8))

    `given`
      .body(emailSendThenCount(server, Map("K87" -> creationWithAttachments(server, Seq.fill(256)(blobId)))))
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].created.K87.emailSubmissionId", notNullValue())
      .body("methodResponses[1][1].list[0].totalEmails", equalTo(1))
  }

  @Test
  def emailSendShouldRejectMoreAttachmentsThanTheMaximumCount(server: GuiceJamesServer): Unit = {
    val blobId = uploadBlob("a".getBytes(StandardCharsets.UTF_8))

    `given`
      .body(emailSendThenCount(server, Map(
        "K87" -> creationWithAttachments(server, Seq.fill(257)(blobId)),
        "K88" -> creationWithAttachments(server, Seq(blobId)))))
    .when
      .post
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .body("methodResponses[0][1].notCreated.K87.type", equalTo("tooLarge"))
      .body("methodResponses[0][1].notCreated.K87.description", equalTo("This email has 257 attachments while the maximum allowed is 256"))
      .body("methodResponses[0][1].created.K88.emailSubmissionId", notNullValue())
      .body("methodResponses[1][1].list[0].totalEmails", equalTo(1))
  }

  //endregion

  //region basic valid request
  @Test
  def methodShouldReturnFailWhenMissingOneCapability(): Unit = {
    val request: String =
      s"""{
         |  "using": ["urn:ietf:params:jmap:core"],
         |  "methodCalls": [
         |    ["Email/send", {
         |      "accountId": "$bobAccountId",
         |      "create": {
         |        "K87": {
         |            "email/create": {
         |            },
         |            "emailSubmission/set": {
         |            }
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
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
         |      "description": "Missing capability(ies): urn:ietf:params:jmap:mail, urn:ietf:params:jmap:submission, com:linagora:params:jmap:pgp"
         |    },"c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def methodShouldReturnFailWhenMissingAllCapabilities(): Unit = {
    val request: String =
      s"""{
         |  "using": [],
         |  "methodCalls": [
         |    ["Email/send", {
         |      "accountId": "$bobAccountId",
         |      "create": {
         |        "K87": {
         |            "email/create": {
         |            },
         |            "emailSubmission/set": {
         |            }
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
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
         |      "description": "Missing capability(ies): urn:ietf:params:jmap:core, urn:ietf:params:jmap:mail, urn:ietf:params:jmap:submission, com:linagora:params:jmap:pgp"
         |    },"c1"]
         |  ]
         |}""".stripMargin)
  }

  @Test
  def methodShouldFailWhenWrongAccountId(): Unit = {
    val request: String =
      s"""{
         |  "using": ["urn:ietf:params:jmap:core",
         |            "urn:ietf:params:jmap:mail",
         |            "urn:ietf:params:jmap:submission",
         |            "com:linagora:params:jmap:pgp"],
         |  "methodCalls": [
         |    ["Email/send", {
         |      "accountId": "unknownAccountId",
         |      "create": {
         |        "K87": {
         |            "email/create": {
         |            },
         |            "emailSubmission/set": {
         |            }
         |        }
         |      }
         |    }, "c1"]
         |  ]
         |}""".stripMargin

    val response: String = `given`
      .body(request)
    .when()
      .post()
    .`then`
      .statusCode(HttpStatus.SC_OK)
      .contentType(JSON)
      .extract()
      .body()
      .asString()

    assertThatJson(response).isEqualTo(
      s"""{
         |    "sessionState": "${SESSION_STATE.value}",
         |    "methodResponses": [[
         |            "error",
         |            {
         |                "type": "accountNotFound"
         |            },
         |            "c1"
         |        ]]
         |}""".stripMargin)
  }

  @Test
  def methodShouldRejectOtherAccountIds(server: GuiceJamesServer) : Unit = {

  }

  @Test
  def methodShouldRejectExtraProperties(server: GuiceJamesServer) : Unit = {

  }
  //endregion
}
