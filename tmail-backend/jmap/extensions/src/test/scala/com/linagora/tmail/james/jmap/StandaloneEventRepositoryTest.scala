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

package com.linagora.tmail.james.jmap

import java.util

import com.google.common.collect.ImmutableList
import com.linagora.tmail.james.jmap.method.{CalendarEventAttendanceGetMethod, CalendarEventAttendanceGetRequest}
import com.linagora.tmail.james.jmap.model.{CalendarEventAttendanceResults, EventAttendanceStatusEntry}
import eu.timepit.refined.api.Refined
import eu.timepit.refined.types.string.NonEmptyString
import jakarta.mail.Flags
import org.apache.james.jmap.core.Invocation.{Arguments, MethodCallId, MethodName}
import org.apache.james.jmap.core.{AccountId, Invocation}
import org.apache.james.jmap.mail.MDNParse.UnparsedBlobId
import org.apache.james.jmap.mail.{BlobId, BlobIds, PartId}
import org.apache.james.jmap.method.InvocationWithContext
import org.apache.james.jmap.routes.ProcessingContext
import org.apache.james.mailbox.exception.MailboxException
import org.apache.james.mailbox.fixture.MailboxFixture
import org.apache.james.mailbox.fixture.MailboxFixture.ALICE
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources
import org.apache.james.mailbox.model.{FetchGroup, Mailbox, MessageId, TestMessageId}
import org.apache.james.mailbox.store.MessageIdManagerTestSystem
import org.apache.james.mailbox.{MailboxSession, MailboxSessionUtil, MessageUid}
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions
import org.junit.jupiter.api.{BeforeEach, Test}
import play.api.libs.json.Json
import reactor.core.publisher.Mono

import scala.jdk.CollectionConverters._
import scala.util.Random

class StandaloneEventRepositoryTest {
  var session: MailboxSession = _
  var testee: StandaloneEventRepository = _
  var messageIdManagerTestSystem: MessageIdManagerTestSystem = _
  var mailbox: Mailbox = _

  @BeforeEach
  @throws[MailboxException]
  def setUp(): Unit = {
    messageIdManagerTestSystem = createTestSystem
    testee = new StandaloneEventRepository(messageIdManagerTestSystem.getMessageIdManager, messageIdManagerTestSystem.getMailboxManager.getSessionProvider, new TestMessageId.Factory)
    session = MailboxSessionUtil.create(ALICE)
    mailbox = messageIdManagerTestSystem.createMailbox(MailboxFixture.INBOX_ALICE, session)
  }

  @Test
  def givenAcceptedFlagIsLinkedToMailGetAttendanceStatusShouldReturnAccepted(): Unit = {
    val flags: Flags = new Flags("$accepted")
    val messageId: MessageId = createMessage(flags)
    val blobId = createFakeCalendaerEventBlobId(messageId)
    val blobIds = util.List.of(blobId)
    assertThat(Mono.from(testee.getAttendanceStatus(mailbox.getUser, blobIds)).block())
      .isEqualTo(done(blobId, AttendanceStatus.Accepted))
  }

  @Test
  def givenRejectedFlagIsLinkedToMailGetAttendanceStatusShouldReturnDeclined(): Unit = {
    val flags: Flags = new Flags("$rejected")
    val messageId: MessageId = createMessage(flags)
    val blobId = createFakeCalendaerEventBlobId(messageId)
    val blobIds = util.List.of(blobId)
    assertThat(Mono.from(testee.getAttendanceStatus(mailbox.getUser, blobIds)).block())
      .isEqualTo(done(blobId, AttendanceStatus.Declined))
  }

  @Test
  def givenTentativelyAcceptedFlagIsLinkedToMailGetAttendanceStatusShouldReturnTentative(): Unit = {
    val flags: Flags = new Flags("$tentativelyaccepted")
    val messageId: MessageId = createMessage(flags)
    val blobId = createFakeCalendaerEventBlobId(messageId)
    val blobIds = util.List.of(blobId)
    assertThat(Mono.from(testee.getAttendanceStatus(mailbox.getUser, blobIds)).block())
      .isEqualTo(done(blobId, AttendanceStatus.Tentative))
  }

  // It should also print a warning message
  @Test
  def givenMoreThanEventAttendanceFlagIsLinkedToMailGetAttendanceStatusShouldReturnAny(): Unit = {
    val flags: Flags = new Flags("$rejected")
    flags.add("$accepted")
    val messageId: MessageId = createMessage(flags)
    val blobId = createFakeCalendaerEventBlobId(messageId)
    val blobIds = util.List.of(blobId)

    assertThat(util.List.of((blobId, AttendanceStatus.Accepted), done(blobId, AttendanceStatus.Declined))
      .contains(Mono.from(testee.getAttendanceStatus(mailbox.getUser, blobIds)).block()))
  }

  @Test
  def getAttendanceStatusShouldFallbackToNeedsActionWhenNoFlagIsLinkedToMail(): Unit = {
    val flags: Flags = new Flags
    val messageId: MessageId = createMessage(flags)
    val blobId = createFakeCalendaerEventBlobId(messageId)
    val blobIds = ImmutableList.of(blobId)

    assertThat(Mono.from(testee.getAttendanceStatus(mailbox.getUser, blobIds)).block())
      .isEqualTo(done(blobId, AttendanceStatus.NeedsAction))
  }

  @Test
  def getAttendanceStatusShouldReturnEachNotFoundAndNotDoneBlob(): Unit = {
    val accepted = createFakeCalendaerEventBlobId(createMessage(new Flags("$accepted")))
    val notFound = Seq(createFakeCalendaerEventBlobId(TestMessageId.of(1000001)), createFakeCalendaerEventBlobId(TestMessageId.of(1000002)))
    val notDone = Seq(BlobId.of("invalid1_1").get, BlobId.of("invalid2_1").get)

    val results = Mono.from(testee.getAttendanceStatus(mailbox.getUser,
      util.List.of(notFound.head, notDone.head, accepted, notFound(1), notDone(1)))).block()

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(results.done.asJava).isEqualTo(done(accepted, AttendanceStatus.Accepted).done.asJava)
      softly.assertThat(results.notFound.get.value.asJava).containsExactlyInAnyOrder(notFound.map(_.value): _*)
      softly.assertThat(results.notDone.get.value.keySet.asJava).containsExactlyInAnyOrder(notDone.map(_.value): _*)
    })
  }

  @Test
  def attendanceGetShouldReturnTheBlobIdsItCanNotParseAlongTheNotDoneOnes(): Unit = {
    val notParsable: UnparsedBlobId = Refined.unsafeApply("not parsable")
    val notDone: UnparsedBlobId = BlobId.of("invalid_1").get.value
    val name: NonEmptyString = NonEmptyString.unsafeFrom("CalendarEventAttendance/get")
    val method = new CalendarEventAttendanceGetMethod(testee, null, null, null)

    val response = Mono.from(method.doProcess(Set(),
      InvocationWithContext(Invocation(MethodName(name), Arguments(Json.obj()), MethodCallId(name)), ProcessingContext(Map(), Map())),
      session, CalendarEventAttendanceGetRequest(AccountId.from(ALICE).toOption.get, BlobIds(Seq(notParsable, notDone))))).block()

    assertThat(Json.stringify((response.invocation.arguments.value \ "notDone").get))
      .contains("not parsable", "invalid_1")
  }

  @Test
  def setAttendanceStatusShouldSetAcceptedFlag(): Unit = {
    val flags: Flags = new Flags
    val messageId: MessageId = createMessage(flags)
    val calendaerEventBlobId: BlobId = createFakeCalendaerEventBlobId(messageId)

    Mono.from(testee.setAttendanceStatus(mailbox.getUser, AttendanceStatus.Accepted, calendaerEventBlobId)).block

    val updatedFlags: Flags = getFlags(messageId)

    assertThat(updatedFlags.contains("$accepted")).isTrue
  }

  @Test
  def setAttendanceStatusShouldSetDeclinedFlag(): Unit = {
    val flags: Flags = new Flags
    val messageId: MessageId = createMessage(flags)
    val calendaerEventBlobId: BlobId = createFakeCalendaerEventBlobId(messageId)

    Mono.from(testee.setAttendanceStatus(mailbox.getUser, AttendanceStatus.Declined, calendaerEventBlobId)).block
    val updatedFlags: Flags = getFlags(messageId)
    assertThat(updatedFlags.contains("$rejected")).isTrue
  }

  @Test
  def setAttendanceStatusShouldSetTentativeFlag(): Unit = {
    val flags: Flags = new Flags
    val messageId: MessageId = createMessage(flags)
    val calendaerEventBlobId: BlobId = createFakeCalendaerEventBlobId(messageId)

    Mono.from(testee.setAttendanceStatus(mailbox.getUser, AttendanceStatus.Tentative, calendaerEventBlobId)).block
    val updatedFlags: Flags = getFlags(messageId)
    assertThat(updatedFlags.contains("$tentativelyaccepted")).isTrue
  }

  @Test
  def setAttendanceStatusShouldRemoveExistingEventAttendanceFlags(): Unit = {
    val flags: Flags = new Flags("$accepted")
    val messageId: MessageId = createMessage(flags)
    val calendaerEventBlobId: BlobId = createFakeCalendaerEventBlobId(messageId)

    Mono.from(testee.setAttendanceStatus(mailbox.getUser, AttendanceStatus.Declined, calendaerEventBlobId)).block
    val updatedFlags: Flags = getFlags(messageId)
    assertThat(updatedFlags.contains("$accepted")).isFalse
    assertThat(updatedFlags.contains("$rejected")).isTrue
  }

  @Test
  def setAttendanceStatusShouldRemoveExistingEventAttendanceFlagsWhenNeedsActionSet(): Unit = {
    val flags: Flags = new Flags("$rejected")
    val messageId: MessageId = createMessage(flags)
    val calendaerEventBlobId: BlobId = createFakeCalendaerEventBlobId(messageId)

    Mono.from(testee.setAttendanceStatus(mailbox.getUser, AttendanceStatus.NeedsAction, calendaerEventBlobId)).block
    val updatedFlags: Flags = getFlags(messageId)
    assertThat(updatedFlags.contains("$rejected")).isFalse
    assertThat(updatedFlags.contains("$needs-action")).isTrue
  }

  @Test
  def setAttendanceStatusShouldBeIdempotent(): Unit = {
    val flags: Flags = new Flags
    val messageId: MessageId = createMessage(flags)
    val calendaerEventBlobId: BlobId = createFakeCalendaerEventBlobId(messageId)

    Mono.from(testee.setAttendanceStatus(mailbox.getUser, AttendanceStatus.Accepted, calendaerEventBlobId)).block
    Mono.from(testee.setAttendanceStatus(mailbox.getUser, AttendanceStatus.Accepted, calendaerEventBlobId)).block
    val updatedFlags: Flags = getFlags(messageId)
    assertThat(updatedFlags.contains("$accepted")).isTrue
    assertThat(updatedFlags.getUserFlags.length).isEqualTo(1)
  }

  private def getFlags(messageId: MessageId): Flags =
    Mono.from(messageIdManagerTestSystem.getMessageIdManager.getMessagesReactive(util.List.of(messageId), FetchGroup.MINIMAL, session))
      .map(_.getFlags)
      .block

  private def createMessage(flags: Flags): MessageId = {
    val messageId: MessageId = messageIdManagerTestSystem.persist(mailbox.getMailboxId, MessageUid.of(111), flags, session)
    messageId
  }

  private def createFakeCalendaerEventBlobId(messageId: MessageId): BlobId =
    BlobId.of(BlobId.of(messageId).get, PartId.parse(Random.nextInt(1_000_000).toString).get).get

  protected def createTestSystem: MessageIdManagerTestSystem = {
    val messageIdFactory = new TestMessageId.Factory
    val resources = InMemoryIntegrationResources.builder()
      .preProvisionnedFakeAuthenticator()
      .fakeAuthorizator().inVmEventBus
      .defaultAnnotationLimits()
      .defaultMessageParser()
      .scanningSearchIndex()
      .noPreDeletionHooks()
      .storeQuotaManager()
      .build()
    new MessageIdManagerTestSystem(resources.getMessageIdManager, messageIdFactory, resources.getMailboxManager.getMapperFactory, resources.getMailboxManager)
  }

  private def done(blobId: BlobId, attendanceStatus: AttendanceStatus) =
    CalendarEventAttendanceResults.done(
      EventAttendanceStatusEntry(
        blobId.value.value,
        attendanceStatus))
}
