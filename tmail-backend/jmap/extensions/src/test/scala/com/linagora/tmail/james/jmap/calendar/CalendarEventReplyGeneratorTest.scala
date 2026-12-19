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

package com.linagora.tmail.james.jmap.calendar

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.temporal.Temporal
import java.util.stream.Stream

import com.linagora.tmail.james.jmap.model.{AttendeeReply, CalendarEventParsed, CalendarEventReplyGenerator => testee}
import net.fortuna.ical4j.model.component.{VEvent, VTimeZone}
import net.fortuna.ical4j.model.parameter.{Cn, PartStat}
import net.fortuna.ical4j.model.property.Attendee
import net.fortuna.ical4j.model.{Calendar, Component, Parameter, Property}
import org.apache.james.core.MailAddress
import org.assertj.core.api.Assertions.{assertThat, assertThatCode, assertThatThrownBy}
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.assertj.core.api.ThrowableAssert
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.{Arguments, MethodSource, ValueSource}

import scala.jdk.CollectionConverters._
import scala.jdk.OptionConverters._

object CalendarEventReplyGeneratorTest {
  val partStats: Stream[Arguments] = {
    Stream.of(
      Arguments.of(PartStat.ACCEPTED),
      Arguments.of(PartStat.DECLINED),
      Arguments.of(PartStat.TENTATIVE))
  }

  val invitationDtStamp: String = "20240222T204008Z"
  val invitationLastModified: String = "20240222T204008Z"

  val calendarEventRequestTemplate: Calendar = {
    val payload: String =
      s"""BEGIN:VCALENDAR
         |VERSION:2.0
         |PRODID:-//Sabre//Sabre VObject 4.2.2//EN
         |CALSCALE:GREGORIAN
         |METHOD:REQUEST
         |BEGIN:VTIMEZONE
         |TZID:Europe/Paris
         |BEGIN:DAYLIGHT
         |TZOFFSETFROM:+0100
         |TZOFFSETTO:+0200
         |TZNAME:CEST
         |DTSTART:19700329T020000
         |RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU
         |END:DAYLIGHT
         |BEGIN:STANDARD
         |TZOFFSETFROM:+0200
         |TZOFFSETTO:+0100
         |TZNAME:CET
         |DTSTART:19701025T030000
         |RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU
         |END:STANDARD
         |END:VTIMEZONE
         |BEGIN:VEVENT
         |UID:8eae5147-f2df-4853-8fe0-c88678bc8b9f
         |TRANSP:OPAQUE
         |DTSTART;TZID=Europe/Paris:20240223T160000
         |DTEND;TZID=Europe/Paris:20240223T163000
         |CLASS:PUBLIC
         |SUMMARY:Simple event
         |ORGANIZER;CN=Taylor Swift:mailto:comptetest15.linagora@example.com
         |ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:btellier@example.com
         |ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:other@example.com
         |ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:bob@domain.com
         |DTSTAMP:$invitationDtStamp
         |LAST-MODIFIED:$invitationLastModified
         |SEQUENCE:0
         |END:VEVENT
         |END:VCALENDAR""".stripMargin

    CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(payload.getBytes()))
  }
}

class CalendarEventReplyGeneratorTest {
  import CalendarEventReplyGeneratorTest._

  @Test
  def shouldRemoveAllUnrelatedParticipantsInfo(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    val replyAttendee: String = getVEVENT(replyCalendarEvent).getProperties("ATTENDEE").toString

    assertSoftly(softly => {
      softly.assertThat(replyAttendee).doesNotContain("other@example.com")
      softly.assertThat(replyAttendee).doesNotContain("btellier@example.com")
    })
  }

  @Test
  def shouldOverrideDtStampAndLastModified(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    assertSoftly(softly => {
      softly.assertThat(getVEVENT(replyCalendarEvent)
        .getDateTimeStart[Temporal]().getValue)
        .isNotEqualTo(invitationDtStamp)

      softly.assertThat(getVEVENT(replyCalendarEvent)
        .getLastModified
        .getValue)
        .isNotEqualTo(invitationLastModified)
    })
  }

  @Test
  def shouldCreateNewDtStampAndLastModifiedForEveryReply(): Unit = {
    val replyCalendarEvent1: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.ACCEPTED))
    Thread.sleep(1000L) // avoid having the same second (second is the best precision following iCalendar (RFC 5545) BTW)
    val replyCalendarEvent2: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    assertSoftly(softly => {
      softly.assertThat(getVEVENT(replyCalendarEvent1)
          .getDateTimeStamp.getValue)
        .isNotEqualTo(getVEVENT(replyCalendarEvent2)
          .getDateTimeStamp.getValue)

      softly.assertThat(getVEVENT(replyCalendarEvent1)
        .getLastModified
        .getValue)
        .isNotEqualTo(getVEVENT(replyCalendarEvent2)
          .getLastModified
          .getValue)
    })
  }

  @Test
  def shouldCreateNewDtStampAndLastModifiedIfNotPresentInTheInviteIcs(): Unit = {
    val invitationDoesNotContainDtStampAndLastModified: String =
      s"""BEGIN:VCALENDAR
         |VERSION:2.0
         |PRODID:-//Sabre//Sabre VObject 4.2.2//EN
         |CALSCALE:GREGORIAN
         |METHOD:REQUEST
         |BEGIN:VTIMEZONE
         |TZID:Europe/Paris
         |BEGIN:DAYLIGHT
         |TZOFFSETFROM:+0100
         |TZOFFSETTO:+0200
         |TZNAME:CEST
         |DTSTART:19700329T020000
         |RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU
         |END:DAYLIGHT
         |BEGIN:STANDARD
         |TZOFFSETFROM:+0200
         |TZOFFSETTO:+0100
         |TZNAME:CET
         |DTSTART:19701025T030000
         |RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU
         |END:STANDARD
         |END:VTIMEZONE
         |BEGIN:VEVENT
         |UID:8eae5147-f2df-4853-8fe0-c88678bc8b9f
         |TRANSP:OPAQUE
         |DTSTART;TZID=Europe/Paris:20240223T160000
         |DTEND;TZID=Europe/Paris:20240223T163000
         |CLASS:PUBLIC
         |SUMMARY:Simple event
         |ORGANIZER;CN=Taylor Swift:mailto:comptetest15.linagora@example.com
         |ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:btellier@example.com
         |ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:other@example.com
         |ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:bob@domain.com
         |SEQUENCE:0
         |END:VEVENT
         |END:VCALENDAR""".stripMargin
    val invitation: Calendar = CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(invitationDoesNotContainDtStampAndLastModified.getBytes()))

    val replyCalendarEvent: Calendar = testee.generate(invitation, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    assertSoftly(softly => {
      softly.assertThat(getVEVENT(replyCalendarEvent)
          .getDateTimeStart[Temporal]().getValue)
        .isNotNull

      softly.assertThat(getVEVENT(replyCalendarEvent)
        .getLastModified
        .getValue)
        .isNotNull
    })
  }

  @Test
  def shouldAddTheAttendeeToTheReply(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))
    val replyAttendee: String = getVEVENT(replyCalendarEvent).getProperty("ATTENDEE").toString
    assertSoftly(softly => {
      softly.assertThat(replyAttendee).contains("ROLE=REQ-PARTICIPANT")
      softly.assertThat(replyAttendee).contains("PARTSTAT=DECLINED")
      softly.assertThat(replyAttendee).contains("CUTYPE=INDIVIDUAL:mailto:bob@domain.com")
    })
  }

  @Test
  def shouldAddTheAttendeeToTheReplyEvenWhenWasNotInvited(): Unit = {
    val emailWasNotInvited = "not-invited@domain.com";
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress(emailWasNotInvited), PartStat.DECLINED))
    val replyAttendee: Option[Attendee] = getVEVENT(replyCalendarEvent).getProperty[Attendee]("ATTENDEE").toScala
    assertThat(replyAttendee.isDefined).isTrue
    assertThat(replyAttendee.get.getCalAddress.toString).isEqualTo("mailto:" + emailWasNotInvited)
  }

  @Test
  def shouldKeepCalScaleFromRequest(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    assertThat(replyCalendarEvent.getCalendarScale.getValue)
      .isEqualTo(calendarEventRequestTemplate.getCalendarScale.getValue)
  }

  @Test
  def shouldHasMethodReply(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))
    assertThat(replyCalendarEvent.getMethod.getValue)
      .isEqualTo("REPLY")
  }

  @ParameterizedTest
  @MethodSource(value = Array("partStats"))
  def shouldGenerateCorrectPartStat(partStat: PartStat): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), partStat))
    val replyAttendee: Attendee = getVEVENT(replyCalendarEvent).getProperty[Attendee]("ATTENDEE").get()
    assertThat(replyAttendee.getParameter[PartStat]("PARTSTAT").get.getValue)
      .isEqualTo(partStat.getValue)
  }

  @Test
  def shouldKeepAlmostVEventPropertiesOfRequest(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    assertThat(getVEVENT(replyCalendarEvent).toString.replaceAll("\\n|\\r\\n", System.lineSeparator()).trim)
      .matches(
        """BEGIN:VEVENT
          |UID:8eae5147-f2df-4853-8fe0-c88678bc8b9f
          |TRANSP:OPAQUE
          |DTSTART;TZID=Europe/Paris:20240223T160000
          |DTEND;TZID=Europe/Paris:20240223T163000
          |CLASS:PUBLIC
          |SUMMARY:Simple event
          |ORGANIZER;CN=Taylor Swift:mailto:comptetest15.linagora@example.com
          |SEQUENCE:0
          |ATTENDEE;ROLE=REQ-PARTICIPANT;PARTSTAT=DECLINED;CUTYPE=INDIVIDUAL:mailto:bob@domain.com
          |DTSTAMP:\d{8}T\d{6}Z
          |LAST-MODIFIED:\d{8}T\d{6}Z
          |END:VEVENT
          |""".stripMargin.trim)
  }

  @Test
  def shouldThrowWhenMethodIsNotRequest(): Unit = {
    val replyCalendar: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    assertThatThrownBy(() => testee.generate(replyCalendar, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED)))
      .isInstanceOf(classOf[IllegalArgumentException])
  }

  @Test
  def generateShouldRejectCalendarWithoutMethod(): Unit = {
    val withoutMethod: Calendar = CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(
      """BEGIN:VCALENDAR
        |VERSION:2.0
        |PRODID:-//x//EN
        |BEGIN:VEVENT
        |UID:1
        |DTSTAMP:20250101T000000Z
        |DTSTART:20250101T100000Z
        |ORGANIZER:mailto:alice@domain.tld
        |ATTENDEE;PARTSTAT=NEEDS-ACTION:mailto:bob@domain.tld
        |END:VEVENT
        |END:VCALENDAR
        |""".stripMargin.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8)))

    assertThatThrownBy(() => testee.generate(withoutMethod, AttendeeReply(new MailAddress("bob@domain.tld"), PartStat.ACCEPTED))).asInstanceOf[ThrowableAssert[Throwable]]
      .isInstanceOf(classOf[IllegalArgumentException])
      .hasMessage("The method of the event request must be REQUEST")
  }

  @Test
  def shouldNotThrownWhenCalScaleAbsentInRequest(): Unit = {

    val requestDoesNotContainCalScale: String =
      s"""BEGIN:VCALENDAR
         |VERSION:2.0
         |PRODID:-//Sabre//Sabre VObject 4.2.2//EN
         |METHOD:REQUEST
         |BEGIN:VTIMEZONE
         |TZID:Europe/Paris
         |BEGIN:DAYLIGHT
         |TZOFFSETFROM:+0100
         |TZOFFSETTO:+0200
         |TZNAME:CEST
         |DTSTART:19700329T020000
         |RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU
         |END:DAYLIGHT
         |BEGIN:STANDARD
         |TZOFFSETFROM:+0200
         |TZOFFSETTO:+0100
         |TZNAME:CET
         |DTSTART:19701025T030000
         |RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU
         |END:STANDARD
         |END:VTIMEZONE
         |BEGIN:VEVENT
         |UID:8eae5147-f2df-4853-8fe0-c88678bc8b9f
         |TRANSP:OPAQUE
         |DTSTART;TZID=Europe/Paris:20240223T160000
         |DTEND;TZID=Europe/Paris:20240223T163000
         |CLASS:PUBLIC
         |SUMMARY:Simple event
         |ORGANIZER;CN=comptetest15.linagora@domain.tld:mailto:comptetest15.linagora@example.com
         |ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:btellier@example.com
         |ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:other@example.com
         |ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:bob@domain.com
         |DTSTAMP:20240222T204008Z
         |SEQUENCE:0
         |END:VEVENT
         |END:VCALENDAR""".stripMargin

    val calendarRequest: Calendar = CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(requestDoesNotContainCalScale.getBytes()))

    assertThatCode(() => testee.generate(calendarRequest, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED)))
      .doesNotThrowAnyException()
  }

  @Test
  def shouldShowAttendeeCNWhenPresent(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED, Some(new Cn("Tran Van Tung"))))

    val replyAttendee: String = getVEVENT(replyCalendarEvent).getProperties("ATTENDEE").toString

    assertThat(replyAttendee).contains("CN=Tran Van Tung")
  }

  @Test
  def shouldCopyVTimezoneFromRequest(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    assertThat(replyCalendarEvent.getComponent[VTimeZone]("VTIMEZONE"))
      .isEqualTo(calendarEventRequestTemplate.getComponent[VTimeZone]("VTIMEZONE"))
  }

  @Test
  def shouldNotThrowWhenNotInvitedToAttend(): Unit = {
    assertThatCode(() => testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("not-invited@domain.com"), PartStat.DECLINED)))
      .doesNotThrowAnyException()
  }

  @ParameterizedTest
  @ValueSource(strings = Array(
    "DTSTART;TZID=Europe/Paris:20250101T900000",
    "DTSTART;TZID=Unknown/Zone:20250101T090000",
    "DTSTART;TZID=+99:20250101T090000"))
  def generateShouldRejectUnparsableDatesWithIllegalArgumentException(dtStart: String): Unit = {
    val request: Calendar = CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(
      s"""BEGIN:VCALENDAR
        |VERSION:2.0
        |PRODID:-//test//EN
        |METHOD:REQUEST
        |BEGIN:VEVENT
        |UID:1@example.com
        |DTSTAMP:20250101T000000Z
        |$dtStart
        |ORGANIZER:mailto:alice@example.com
        |ATTENDEE;PARTSTAT=NEEDS-ACTION:mailto:bob@james.org
        |END:VEVENT
        |END:VCALENDAR
        |""".stripMargin.getBytes(StandardCharsets.UTF_8)))

    assertThatThrownBy(() => testee.generate(request, AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED)))
      .isInstanceOf(classOf[IllegalArgumentException])
  }

  @Test
  def shouldPercentEncodeQuotedLocalPartOfAttendee(): Unit = {
    val replyCalendarEvent: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("\"quoted local\"@domain.tld"), PartStat.ACCEPTED))
    val replyAttendee: Option[Attendee] = getVEVENT(replyCalendarEvent).getProperty[Attendee]("ATTENDEE").toScala

    assertThat(replyAttendee.get.getCalAddress.toASCIIString).isEqualTo("mailto:%22quoted%20local%22@domain.tld")
  }

  @Test
  def replyShouldOmitDatePropertiesWithoutValue(): Unit = {
    val request: Calendar = CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(
      ("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//x//EN\r\nMETHOD:REQUEST\r\nBEGIN:VEVENT\r\n" +
        "CREATED\u000b20170136Z\r\nDTSTART:20170111T090000Z\r\nORGANIZER:mailto:alice@james.org\r\n" +
        "END:VEVENT\r\nEND:VCALENDAR\r\n").getBytes(StandardCharsets.UTF_8)))

    val reply: String = testee.generate(request, AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED)).toString

    assertSoftly(softly => {
      softly.assertThat(reply).contains("DTSTART:20170111T090000Z")
      softly.assertThat(reply).doesNotContain("CREATED")
    })
  }

  private def requestWithProperty(calendarProperty: String): Calendar =
    CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(
      s"""BEGIN:VCALENDAR
         |VERSION:2.0
         |PRODID:x
         |$calendarProperty
         |METHOD:REQUEST
         |BEGIN:VEVENT
         |UID:1
         |ATTENDEE:mailto:bob@domain.com
         |END:VEVENT
         |END:VCALENDAR
         |""".stripMargin.getBytes(StandardCharsets.UTF_8)))

  private def calendarScales(calendar: Calendar): Seq[String] =
    calendar.toString.linesIterator.filter(_.startsWith("CALSCALE:")).toSeq

  @Test
  def replyShouldContainOnlyOneCalendarScale(): Unit = {
    val reply: Calendar = testee.generate(calendarEventRequestTemplate, AttendeeReply(new MailAddress("bob@domain.com"), PartStat.DECLINED))

    assertThat(calendarScales(reply).asJava).containsExactly("CALSCALE:GREGORIAN")
  }

  @Test
  def replyShouldReplaceTheDefaultCalendarScaleByTheOneOfTheRequest(): Unit = {
    val reply: Calendar = testee.generate(requestWithProperty("CALSCALE:CHINESE"), AttendeeReply(new MailAddress("bob@domain.com"), PartStat.ACCEPTED))

    assertThat(calendarScales(reply).asJava).containsExactly("CALSCALE:CHINESE")
  }

  @Test
  def replyShouldDefaultToGregorianWhenTheRequestHasNoCalendarScale(): Unit = {
    val reply: Calendar = testee.generate(requestWithProperty("X-WR-CALNAME:x"), AttendeeReply(new MailAddress("bob@domain.com"), PartStat.ACCEPTED))

    assertThat(calendarScales(reply).asJava).containsExactly("CALSCALE:GREGORIAN")
  }

  private def requestWithOrganizer(organizer: String): Calendar =
    CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(
      s"BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//x//EN\r\nMETHOD:REQUEST\r\nBEGIN:VEVENT\r\nUID:quote-cn\r\nDTSTART:20270111T090000Z\r\n$organizer\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
        .getBytes(StandardCharsets.UTF_8)))

  private def reparse(calendar: Calendar): Calendar =
    CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendar.toString.getBytes(StandardCharsets.UTF_8)))

  private def organizerParameter(calendar: Calendar, name: String): Option[String] =
    getVEVENT(calendar).getProperty[Property](Property.ORGANIZER).toScala
      .flatMap(organizer => organizer.getParameter[Parameter](name).toScala)
      .map(_.getValue)

  @ParameterizedTest
  @ValueSource(strings = Array(
    "ORGANIZER;CN=\"^'\":mailto:alice@example.com",
    "ORGANIZER;CN=\"^'^'\":mailto:alice@example.com",
    "ORGANIZER;X-UNKNOWN=\"^'\":mailto:alice@example.com",
    "ORGANIZER;CN=\"^'Alice^'\":mailto:alice@example.com"))
  def replyShouldBeParsableWhenOrganizerParameterIsSurroundedByDoubleQuotes(organizer: String): Unit = {
    val reply: Calendar = testee.generate(requestWithOrganizer(organizer), AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED))

    assertThatCode(() => reparse(reply)).doesNotThrowAnyException()
  }

  @Test
  def replyShouldDropOrganizerCnMadeOfADoubleQuote(): Unit = {
    val reply: Calendar = testee.generate(requestWithOrganizer("ORGANIZER;CN=\"^'\":mailto:alice@example.com"),
      AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED))

    assertSoftly(softly => {
      softly.assertThat(organizerParameter(reparse(reply), Parameter.CN).toJava).isEmpty
      softly.assertThat(getVEVENT(reparse(reply)).getProperty[Property](Property.ORGANIZER).get().getValue).isEqualTo("mailto:alice@example.com")
    })
  }

  @Test
  def replyShouldStripDoubleQuotesSurroundingOrganizerCn(): Unit = {
    val reply: Calendar = testee.generate(requestWithOrganizer("ORGANIZER;CN=\"^'Alice^'\":mailto:alice@example.com"),
      AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED))

    assertThat(organizerParameter(reparse(reply), Parameter.CN).toJava).contains("Alice")
  }

  @Test
  def replyShouldKeepInnerDoubleQuotesOfOrganizerCn(): Unit = {
    val reply: Calendar = testee.generate(requestWithOrganizer("ORGANIZER;CN=\"Alice ^'Al^' Smith\":mailto:alice@example.com"),
      AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED))

    assertThat(organizerParameter(reparse(reply), Parameter.CN).toJava).contains("Alice \"Al\" Smith")
  }

  @Test
  def replyShouldStripSurroundingDoubleQuotesOfOrganizerCnInLinearTime(): Unit = {
    val innerDoubleQuotes: String = "^'" * 100000
    val request: Calendar = requestWithOrganizer("ORGANIZER;CN=\"^'x" + innerDoubleQuotes + "x^'\":mailto:alice@example.com")

    val reply: Calendar = assertTimeoutPreemptively(Duration.ofSeconds(5),
      () => testee.generate(request, AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED)))

    assertThat(organizerParameter(reply, Parameter.CN).toJava).contains("x" + "\"" * 100000 + "x")
  }

  @Test
  def replyShouldNotDecodeCaretEscapesOfOrganizerCnTwice(): Unit = {
    val reply: Calendar = testee.generate(requestWithOrganizer("ORGANIZER;CN=\"^'Alice^^^^Bob^'\":mailto:alice@example.com"),
      AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED))

    assertThat(organizerParameter(reply, Parameter.CN).toJava).contains("Alice^^Bob")
  }

  @Test
  def replyShouldNotModifyTheRequestOrganizer(): Unit = {
    val request: Calendar = requestWithOrganizer("ORGANIZER;CN=\"^'Alice^'\":mailto:alice@example.com")

    testee.generate(request, AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED))

    assertThat(organizerParameter(request, Parameter.CN).toJava).contains("\"Alice\"")
  }

  @Test
  def replyShouldBeParsableWhenAttendeeCnIsADoubleQuote(): Unit = {
    val reply: Calendar = testee.generate(requestWithOrganizer("ORGANIZER:mailto:alice@example.com"),
      AttendeeReply(new MailAddress("bob@james.org"), PartStat.ACCEPTED, Some(new Cn("\"\"\""))))

    assertThatCode(() => reparse(reply)).doesNotThrowAnyException()
  }

  private def getVEVENT(calendar: Calendar): VEvent = calendar.getComponents[VEvent](Component.VEVENT).asScala.head
}
