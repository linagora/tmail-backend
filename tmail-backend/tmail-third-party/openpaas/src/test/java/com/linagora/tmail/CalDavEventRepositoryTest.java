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

package com.linagora.tmail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;

import org.apache.james.core.Username;
import org.apache.james.jmap.mail.BlobId;
import org.apache.james.jmap.mail.PartId;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mime4j.dom.Message;
import org.apache.james.mime4j.stream.RawField;
import org.assertj.core.api.SoftAssertions;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.linagora.tmail.api.OpenPaasRestClient;
import com.linagora.tmail.configuration.DavConfiguration;
import com.linagora.tmail.dav.CalDavClient;
import com.linagora.tmail.dav.CalDavEventRepository;
import com.linagora.tmail.dav.CalendarEventImportRefusedException;
import com.linagora.tmail.dav.DavClientException;
import com.linagora.tmail.dav.DavCalendarObject;
import com.linagora.tmail.dav.DavClient;
import com.linagora.tmail.dav.DavUser;
import com.linagora.tmail.dav.DavUid;
import com.linagora.tmail.dav.OpenPaasDavUserProvider;
import com.linagora.tmail.dav.cal.CalendarListResponse;
import com.linagora.tmail.dav.xml.DavMultistatus;
import com.linagora.tmail.dav.xml.XMLUtil;
import com.linagora.tmail.james.jmap.AttendanceStatus;
import com.linagora.tmail.james.jmap.CalendarEventCancelledException;
import com.linagora.tmail.james.jmap.CalendarEventNotFoundException;
import com.linagora.tmail.james.jmap.calendar.CalendarEventHelper;
import com.linagora.tmail.james.jmap.calendar.CalendarEventModifier;
import com.linagora.tmail.james.jmap.calendar.CalendarEventTimingUpdatePatch;
import com.linagora.tmail.james.jmap.calendar.CalendarEventUpdatePatch;
import com.linagora.tmail.james.jmap.calendar.CalendarResolver;
import com.linagora.tmail.james.jmap.calendar.OrganizerValidator;
import com.linagora.tmail.james.jmap.model.CalendarEventAttendanceResults;
import com.linagora.tmail.james.jmap.model.CalendarEventParsed;
import com.linagora.tmail.james.jmap.model.CalendarUidField;
import com.linagora.tmail.james.jmap.model.EventAttendanceStatusEntry;
import com.rabbitmq.client.BuiltinExchangeType;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.parameter.PartStat;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scala.publisher.SMono;
import reactor.netty.ByteBufFlux;
import reactor.netty.http.client.HttpClient;
import scala.jdk.javaapi.CollectionConverters;
import scala.jdk.javaapi.OptionConverters;

class CalDavEventRepositoryTest {

    @RegisterExtension
    static DockerOpenPaasExtension dockerOpenPaasExtension = new DockerOpenPaasExtension(DockerOpenPaasSetup.SINGLETON);

    private static final String ORGANIZER = "user_8f960db2-199e-42d2-97ac-65ddc344b96e@open-paas.org";

    private static OpenPaasUser openPaasUser;
    private static OpenPaasUser aliceOpenPaasUser;

    private DavClient davClient;
    private CalDavEventRepository testee;
    private InMemoryIntegrationResources resources;
    private static final ConditionFactory CALMLY_AWAIT = Awaitility.with()
        .pollInterval(Duration.ofMillis(200))
        .and()
        .with()
        .pollDelay(Duration.ofMillis(200))
        .await()
        .atMost(Duration.ofSeconds(30));

    private final List<AutoCloseable> closeables = new ArrayList<>();
    private Username testUser;
    private CalendarResolver calendarResolver;

    @BeforeEach
    void setUp() throws Exception {
        davClient = new DavClient(dockerOpenPaasExtension.dockerOpenPaasSetup().davConfiguration());
        OpenPaasRestClient openPaasRestClient = new OpenPaasRestClient(dockerOpenPaasExtension.dockerOpenPaasSetup().openPaasConfiguration());

        resources = InMemoryIntegrationResources.defaultResources();
        calendarResolver = mock(CalendarResolver.class);
        when(calendarResolver.resolveRequestCalendar(any(), any(), any())).thenReturn(SMono.empty());
        testee = new CalDavEventRepository(davClient,
            resources.getMailboxManager().getSessionProvider(),
            new OpenPaasDavUserProvider(openPaasRestClient, davClient),
            calendarResolver,
            resources.getMessageIdManager(),
            resources.getMessageIdFactory(),
            username -> Flux.empty());

        setupNewTestUser();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (AutoCloseable closeable : closeables) {
            closeable.close();
        }
        closeables.clear();
    }

    private void setupNewTestUser() {
        openPaasUser = dockerOpenPaasExtension.newTestUser();
        testUser = openPaasUser.email();
        aliceOpenPaasUser = dockerOpenPaasExtension.newTestUser();
    }

    private BlobId setupCalendarResolver(String eventUid) {
        return setupCalendarResolver(eventUid, Optional.empty());
    }

    private BlobId setupCalendarResolver(String eventUid, Optional<String> recurrenceIdField) {
        String requestCalendar = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "METHOD:REQUEST\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250409T110000\n" +
            "DTEND;TZID=Europe/Paris:20250409T120000\n" +
            "ORGANIZER;CN=John1 Doe1:" + ORGANIZER + "\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250331T083652Z\n" + recurrenceIdField.map(rci -> rci + "\n").orElse("") +
            "SEQUENCE:1\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        Calendar calendar = CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(requestCalendar.getBytes(StandardCharsets.UTF_8)));

        when(calendarResolver.resolveRequestCalendar(any(), any(), any()))
            .thenReturn(SMono.just(calendar));

        return mailHoldingTheEvent(ORGANIZER);
    }

    private BlobId mailHoldingTheEvent(String from) {
        try {
            var mailboxManager = resources.getMailboxManager();
            MailboxSession session = mailboxManager.createSystemSession(testUser);
            MailboxPath inbox = MailboxPath.inbox(testUser);
            if (!Mono.from(mailboxManager.mailboxExists(inbox, session)).block()) {
                mailboxManager.createMailbox(inbox, session);
            }
            Message.Builder builder = Message.Builder.of().setSubject("Invitation").setBody("An invitation", StandardCharsets.UTF_8);
            if (from != null) {
                builder.addField(new RawField("From", from));
            }
            var appended = mailboxManager.getMailbox(inbox, session)
                .appendMessage(MessageManager.AppendCommand.from(builder), session);
            return BlobId.of(BlobId.of(appended.getId().getMessageId()).get(), PartId.parse("2").get()).get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static Stream<PartStat> providePartStat() {
        return Stream.of(PartStat.ACCEPTED, PartStat.DECLINED, PartStat.TENTATIVE, PartStat.NEEDS_ACTION);
    }

    private void pushCalendarToDav(String username, CalendarEventHelper calendarEvent) {
        URI davCalendarUri = URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + calendarEvent.uid() + ".ics");
        davClient.caldav(Username.of(username)).createCalendar(davCalendarUri, calendarEvent.asCalendar()).block();
    }

    @ParameterizedTest
    @MethodSource("providePartStat")
    void getAttendanceStatusShouldReturnCorrectData(PartStat partStat) {
        // Given a calendar event
        ZonedDateTime startDate = ZonedDateTime.parse("2025-03-14T14:00:00Z");
        CalendarEventHelper calendarEvent = new CalendarEventHelper(openPaasUser.email().asString(), partStat, startDate, startDate.plusHours(1));
        pushCalendarToDav(openPaasUser.email().asString(), calendarEvent);

        // When getAttendanceStatus
        BlobId blobId = setupCalendarResolver(calendarEvent.uid());

        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(blobId))).block();

        // Then
        assertThat(calendarEventAttendanceResults).isNotNull();
        assertThat(calendarEventAttendanceResults.done().size()).isEqualTo(1);

        EventAttendanceStatusEntry attendanceStatusEntry = CollectionConverters.asJava(calendarEventAttendanceResults.done()).getFirst();

        SoftAssertions.assertSoftly(soflty -> {
            soflty.assertThat(attendanceStatusEntry.eventAttendanceStatus().toPartStat())
                .isEqualTo(partStat);
            soflty.assertThat(OptionConverters.toJava(attendanceStatusEntry.isFree()))
                .isEqualTo(Optional.of(true));
            soflty.assertThat(attendanceStatusEntry.blobId())
                .isEqualTo(blobId.value().toString());
        });
    }

    @Test
    void getAttendanceStatusShouldReturnRecurrenceEventStatusWhenRecurrenceIdIsPresent() {
        // Given a calendar event with recurrence id
        String eventUid = UUID.randomUUID().toString();
        String recurrenceIdValue = "RECURRENCE-ID:20250409T080000Z";
        String calendarAsString = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "CALSCALE:GREGORIAN\n" +
            "BEGIN:VTIMEZONE\n" +
            "TZID:Europe/Paris\n" +
            "BEGIN:STANDARD\n" +
            "TZOFFSETFROM:+0700\n" +
            "TZOFFSETTO:+0700\n" +
            "TZNAME:WIB\n" +
            "DTSTART:19700101T000000\n" +
            "END:STANDARD\n" +
            "END:VTIMEZONE\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "TRANSP:OPAQUE\n" +
            "DTSTART;TZID=Europe/Paris:20250401T150000\n" +
            "DTEND;TZID=Europe/Paris:20250401T153000\n" +
            "CLASS:PUBLIC\n" +
            "SUMMARY:Loop3\n" +
            "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:user1@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVI\n" +
            " DUAL;CN=John2 Doe2:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:u\n" +
            " ser1@open-paas.org\n" +
            "DTSTAMP:20250331T075231Z\n" +
            "SEQUENCE:0\n" +
            "END:VEVENT\n" +
            "BEGIN:VEVENT\n" +
            "UID:"+ eventUid + "\n" +
            "TRANSP:OPAQUE\n" +
            "DTSTART;TZID=Europe/Paris:20250409T170000\n" +
            "DTEND;TZID=Europe/Paris:20250409T173000\n" +
            "CLASS:PUBLIC\n" +
            "SUMMARY:Loop3\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:user1@open-paas.org\n" +
            "DTSTAMP:20250331T075231Z\n" +
            recurrenceIdValue + "\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVI\n" +
            " DUAL;CN=John2 Doe2:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL;CN=John1\n" +
            "  Doe1:mailto:user1@open-paas.org\n" +
            "SEQUENCE:1\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        // Push calendar to Dav
        URI davCalendarUri = URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics");
        davClient.caldav(openPaasUser.email()).createCalendar(davCalendarUri, stringAsCalendar(calendarAsString)).block();

        // Setup blobId for the event, with recurrence id
        BlobId blobId = setupCalendarResolver(eventUid, Optional.of(recurrenceIdValue));

        // When get AttendanceStatus
        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(blobId))).block();

        // Then it should return the correct data
        assertThat(calendarEventAttendanceResults).isNotNull();
        assertThat(calendarEventAttendanceResults.done().size()).isEqualTo(1);
        assertThat(CollectionConverters.asJava(calendarEventAttendanceResults.done()).getFirst().eventAttendanceStatus())
            .isEqualTo(AttendanceStatus.NeedsAction);
    }

    @Test
    void getAttendanceStatusShouldReturnOriginalEventStatusWhenRecurrenceIdIsAbsent() {
        // Given a calendar event with recurrence id
        String eventUid = UUID.randomUUID().toString();
        String recurrenceIdValue = "RECURRENCE-ID:20250409T080000Z";
        String calendarAsString = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "CALSCALE:GREGORIAN\n" +
            "BEGIN:VTIMEZONE\n" +
            "TZID:Europe/Paris\n" +
            "BEGIN:STANDARD\n" +
            "TZOFFSETFROM:+0700\n" +
            "TZOFFSETTO:+0700\n" +
            "TZNAME:WIB\n" +
            "DTSTART:19700101T000000\n" +
            "END:STANDARD\n" +
            "END:VTIMEZONE\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "TRANSP:OPAQUE\n" +
            "DTSTART;TZID=Europe/Paris:20250401T150000\n" +
            "DTEND;TZID=Europe/Paris:20250401T153000\n" +
            "CLASS:PUBLIC\n" +
            "SUMMARY:Loop3\n" +
            "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:user1@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVI\n" +
            " DUAL;CN=John2 Doe2:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:u\n" +
            " ser1@open-paas.org\n" +
            "DTSTAMP:20250331T075231Z\n" +
            "SEQUENCE:0\n" +
            "END:VEVENT\n" +
            "BEGIN:VEVENT\n" +
            "UID:"+ eventUid + "\n" +
            "TRANSP:OPAQUE\n" +
            "DTSTART;TZID=Europe/Paris:20250409T170000\n" +
            "DTEND;TZID=Europe/Paris:20250409T173000\n" +
            "CLASS:PUBLIC\n" +
            "SUMMARY:Loop3\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:user1@open-paas.org\n" +
            "DTSTAMP:20250331T075231Z\n" +
            recurrenceIdValue + "\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVI\n" +
            " DUAL;CN=John2 Doe2:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL;CN=John1\n" +
            "  Doe1:mailto:user1@open-paas.org\n" +
            "SEQUENCE:1\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        // Push calendar to Dav
        URI davCalendarUri = URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics");
        davClient.caldav(openPaasUser.email()).createCalendar(davCalendarUri, stringAsCalendar(calendarAsString)).block();

        // Setup blobId for the event, with empty recurrence id
        BlobId blobId = setupCalendarResolver(eventUid, Optional.empty());

        // When get AttendanceStatus
        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(blobId))).block();

        // Then it should return the correct data
        assertThat(calendarEventAttendanceResults).isNotNull();
        assertThat(calendarEventAttendanceResults.done().size()).isEqualTo(1);
        assertThat(CollectionConverters.asJava(calendarEventAttendanceResults.done()).getFirst().eventAttendanceStatus())
            .isEqualTo(AttendanceStatus.Accepted);
    }

    @Test
    void getAttendanceStatusShouldReturnIsFreeFalseWhenTimeSlotConflicts() {
        // Given a calendar event A, already ACCEPTED
        ZonedDateTime startDateOfEventA = ZonedDateTime.parse("2025-03-14T14:00:00Z");
        ZonedDateTime endDateOfEventA = startDateOfEventA.plusHours(2);
        CalendarEventHelper calendarEventA = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.ACCEPTED, startDateOfEventA, endDateOfEventA);
        pushCalendarToDav(openPaasUser.email().asString(), calendarEventA);

        // And a calendar event B has the conflict with time slot with event A
        ZonedDateTime startDateOfEventB = startDateOfEventA.plusHours(1);
        assertThat(startDateOfEventB.isBefore(endDateOfEventA)).isTrue();
        CalendarEventHelper calendarEventB = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.NEEDS_ACTION, startDateOfEventB, startDateOfEventB.plusHours(1));
        pushCalendarToDav(openPaasUser.email().asString(), calendarEventB);

        // When getAttendanceStatus of event B
        BlobId blobId = setupCalendarResolver(calendarEventB.uid());

        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(blobId))).block();

        // Then `isFree` should be false
        assertThat(calendarEventAttendanceResults).isNotNull();
        assertThat(calendarEventAttendanceResults.done().size()).isEqualTo(1);
        assertThat(OptionConverters.toJava(CollectionConverters.asJava(calendarEventAttendanceResults.done()).getFirst().isFree()))
            .isEqualTo(Optional.of(false));
    }

    @Test
    void getAttendanceStatusShouldReturnIsFreeTrueWhenTimeSlotDoesNotConflicts() {
        // Given a calendar event A, already ACCEPTED
        ZonedDateTime startDateOfEventA = ZonedDateTime.parse("2025-03-14T14:00:00Z");
        ZonedDateTime endDateOfEventA = startDateOfEventA.plusHours(2);
        CalendarEventHelper calendarEventA = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.ACCEPTED, startDateOfEventA, endDateOfEventA);
        pushCalendarToDav(openPaasUser.email().asString(), calendarEventA);

        // And a calendar event B has not the conflict with time slot with event A
        ZonedDateTime startDateOfEventB = endDateOfEventA.plusHours(2);
        CalendarEventHelper calendarEventB = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.NEEDS_ACTION, startDateOfEventB, startDateOfEventB.plusHours(1));
        pushCalendarToDav(openPaasUser.email().asString(), calendarEventB);

        // When getAttendanceStatus of event B
        BlobId blobId = setupCalendarResolver(calendarEventB.uid());

        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(blobId))).block();

        // Then `isFree` should be true
        assertThat(calendarEventAttendanceResults).isNotNull();
        assertThat(calendarEventAttendanceResults.done().size()).isEqualTo(1);
        assertThat(OptionConverters.toJava(CollectionConverters.asJava(calendarEventAttendanceResults.done()).getFirst().isFree()))
            .isEqualTo(Optional.of(true));
    }

    @Test
    void getAttendanceStatusShouldReturnIsFreeTrueWhenEventHasZeroDuration() {
        // Given a calendar event A, already ACCEPTED
        ZonedDateTime startDateOfEventA = ZonedDateTime.parse("2025-03-14T14:00:00Z");
        CalendarEventHelper calendarEventA = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.ACCEPTED, startDateOfEventA, startDateOfEventA.plusHours(2));
        pushCalendarToDav(openPaasUser.email().asString(), calendarEventA);

        // And a zero length calendar event B within the time slot of event A
        ZonedDateTime startDateOfEventB = startDateOfEventA.plusHours(1);
        CalendarEventHelper calendarEventB = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.TENTATIVE, startDateOfEventB, startDateOfEventB);
        pushCalendarToDav(openPaasUser.email().asString(), calendarEventB);

        // When getAttendanceStatus of event B
        BlobId blobId = setupCalendarResolver(calendarEventB.uid());

        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(blobId))).block();

        // Then the entry is done, free, with the known PARTSTAT
        assertThat(calendarEventAttendanceResults).isNotNull();
        assertThat(calendarEventAttendanceResults.done().size()).isEqualTo(1);

        EventAttendanceStatusEntry attendanceStatusEntry = CollectionConverters.asJava(calendarEventAttendanceResults.done()).getFirst();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(attendanceStatusEntry.eventAttendanceStatus().toPartStat())
                .isEqualTo(PartStat.TENTATIVE);
            softly.assertThat(OptionConverters.toJava(attendanceStatusEntry.isFree()))
                .isEqualTo(Optional.of(true));
        });
    }

    @Test
    void shouldReturnNotDoneWhenEventIdIsMissingInDavServer() {
        BlobId blobId = setupCalendarResolver(UUID.randomUUID().toString());

        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(blobId))).block();

        assertThat(calendarEventAttendanceResults).isNotNull();

        assertThat(OptionConverters.toJava(calendarEventAttendanceResults.notDone()))
            .isPresent()
            .satisfies(result -> assertThat(CollectionConverters.asJava(result.get().value()).keySet().stream()
                .map(Object::toString)
                .toList()).containsExactly(blobId.value().toString()));
    }

    @Test
    void shouldReturnNotFoundWhenMessagePartMismatch() {
        // Given not found blobId
        BlobId notFoundBlobId = BlobId.of(BlobId.of(resources.getMessageIdFactory().generate()).get(), PartId.parse(new Random().nextInt(1_000_000) + "").get()).get();
        // When
        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(notFoundBlobId))).block();
        // Then
        assertThat(calendarEventAttendanceResults).isNotNull();

        assertThat(OptionConverters.toJava(calendarEventAttendanceResults.notFound()))
            .isPresent()
            .satisfies(result -> assertThat(CollectionConverters.asJava(result.get().value()).stream()
                .map(Object::toString)
                .toList()).containsExactly(notFoundBlobId.value().toString()));
    }

    @Test
    void freeBusyQueryShouldRespectTimezoneOfCalendar() {
        // Given a calendar event A with Europe/Paris timezone, already ACCEPTED
        String eventUidA = UUID.randomUUID().toString();
        String calendarWithFrancesTimeZone = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "DTSTART;TZID=Europe/Paris:20250314T150000\n" +
            "DTEND;TZID=Europe/Paris:20250314T170000\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:user2@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:user2@open-paas.org\n" +
            "DTSTAMP:20250313T113032\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUidA + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithFrancesTimeZone.getBytes(StandardCharsets.UTF_8))))
            .block();

        String eventUidB = UUID.randomUUID().toString();
        /*
        DTSTART;TZID=Europe/Paris:20250314T150000
        21:00 Jakarta (+07:00) ➝ 15:00 Paris (+01:00)
        DTEND;TZID=Europe/Paris:20250314T170000:
        23:00 Jakarta (+07:00) ➝ 17:00 Paris (+01:00)
         */
        String calendarWithVietnamTimeZone = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidB + "\n" +
            "DTSTART;TZID=Asia/Jakarta:20250314T210000\n" +
            "DTEND;TZID=Asia/Jakarta:20250314T230000\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:user2@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:user2@open-paas.org\n" +
            "DTSTAMP:20250313T113032\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUidB + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithVietnamTimeZone.getBytes(StandardCharsets.UTF_8))))
            .block();

        // When getAttendanceStatus of event calendarWithVietnamTimeZone
        BlobId blobId = setupCalendarResolver(eventUidB);

        CalendarEventAttendanceResults calendarEventAttendanceResults = Mono.from(testee.getAttendanceStatus(testUser, List.of(blobId))).block();

        // Then `isFree` should be true
        assertThat(calendarEventAttendanceResults).isNotNull();
        assertThat(calendarEventAttendanceResults.done().size()).isEqualTo(1);
        assertThat(OptionConverters.toJava(CollectionConverters.asJava(calendarEventAttendanceResults.done()).getFirst().isFree()))
            .isEqualTo(Optional.of(false));
    }

    @Test
    void updateEventOnOrganizerCalendarShouldScheduleAttendeeUpdate() throws Exception {
        String eventUidA = UUID.randomUUID().toString();
        String calendarAsString = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "CALSCALE:GREGORIAN\n" +
            "BEGIN:VTIMEZONE\n" +
            "TZID:Europe/Paris\n" +
            "BEGIN:STANDARD\n" +
            "TZOFFSETFROM:+0700\n" +
            "TZOFFSETTO:+0700\n" +
            "TZNAME:WIB\n" +
            "DTSTART:19700101T000000\n" +
            "END:STANDARD\n" +
            "END:VTIMEZONE\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "TRANSP:OPAQUE\n" +
            "DTSTART;TZID=Europe/Paris:20250401T150000\n" +
            "DTEND;TZID=Europe/Paris:20250401T153000\n" +
            "CLASS:PUBLIC\n" +
            "SUMMARY:Loop3\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVI\n" +
            " DUAL;CN=John2 Doe2:mailto:" + aliceOpenPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250331T075231Z\n" +
            "SEQUENCE:0\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        Calendar calendar = CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarAsString.getBytes(StandardCharsets.UTF_8)));
        LocalDeliveryListener localDeliveries = new LocalDeliveryListener(dockerOpenPaasExtension.dockerOpenPaasSetup().rabbitMqUri());
        closeables.add(localDeliveries);

        // Create the event on organizer (OpenPaas user) calendar
        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUidA + ".ics"),
                calendar)
            .block();
        // Create the event on attendee (Alice) calendar
        davClient.caldav(aliceOpenPaasUser.email()).createCalendar(
                URI.create("/calendars/" + aliceOpenPaasUser.id().value() + "/" + aliceOpenPaasUser.id().value() + "/" + eventUidA + ".ics"),
                calendar)
            .block();

        // Alice proposes a counter to OpenPaas user to modify the event start time
        String newStartTime = "20250320T160000";
        ZonedDateTime proposedStartDate = LocalDateTime.parse(newStartTime, DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            .atZone(ZoneId.of("Europe/Paris"));
        ZonedDateTime proposedEndDate = proposedStartDate.plusHours(2);
        String counterEvent = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "METHOD:COUNTER\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "DTSTART;TZID=Europe/Paris:" + proposedStartDate.format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")) + "\n" +
            "DTEND;TZID=Europe/Paris:" + proposedEndDate.format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")) + "\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2:mailto:" + aliceOpenPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250331T075231Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";
        CalendarEventModifier calendarEventModifier = CalendarEventModifier.of(
            CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(counterEvent.getBytes(StandardCharsets.UTF_8))), 
            testUser);

        // OpenPaas user accepts the counter proposal
        assertThatCode(() -> testee.updateEvent(openPaasUser.email(), new CalendarUidField(eventUidA), calendarEventModifier).block())
            .doesNotThrowAnyException();

        DavCalendarObject openPaasUserCalendar = davClient.caldav(openPaasUser.email()).getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(eventUidA)).block();
        assertThat(openPaasUserCalendar.calendarData().toString()).contains(newStartTime);

        // Sabre no longer writes attendee calendars synchronously: it publishes an iTIP REQUEST on AMQP that
        // Twake Calendar Side Service fans out to attendees. Check that the organizer update triggers it for Alice.
        CALMLY_AWAIT.untilAsserted(() -> assertThat(localDeliveries.poll())
            .anySatisfy(delivery -> {
                assertThat(delivery.get("uid").asText()).isEqualTo(eventUidA);
                assertThat(delivery.get("method").asText()).isEqualTo("REQUEST");
                assertThat(delivery.get("recipients").toString()).contains("mailto:" + aliceOpenPaasUser.email().asString());
                assertThat(delivery.get("message").asText()).contains(newStartTime);
            }));
    }

    @Test
    void rescheduledTimingShouldChangeEvent() {
        String eventUidA = UUID.randomUUID().toString();
        String calendarWithFrancesTimeZone = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "DTSTART;TZID=Europe/Paris:20250314T150000\n" +
            "DTEND;TZID=Europe/Paris:20250314T170000\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250313T113032\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUidA + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithFrancesTimeZone.getBytes(StandardCharsets.UTF_8))))
            .block();

        ZonedDateTime proposedStartDate = LocalDateTime.parse("20250320T160000", DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            .atZone(ZoneId.of("Europe/Paris"));
        ZonedDateTime proposedEndDate = proposedStartDate.plusHours(2);

        assertThatCode(() -> testee.updateEvent(testUser, new CalendarUidField(eventUidA), createRescheduledTimingModifier(proposedStartDate, proposedEndDate)).block())
            .doesNotThrowAnyException();

        DavCalendarObject davCalendarObject = davClient.caldav(openPaasUser.email()).getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(eventUidA)).block();

        String updatedCalendar = davCalendarObject.calendarData().toString();
        assertThat(updatedCalendar).contains("DTSTART;TZID=Europe/Paris:20250320T160000");
        assertThat(updatedCalendar).contains("DTEND;TZID=Europe/Paris:20250320T180000");
    }

    @Test
    void rescheduledTimingShouldThrowWhenIdempotent() {
        String eventUidA = UUID.randomUUID().toString();
        String calendarWithFrancesTimeZone = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "DTSTART;TZID=Europe/Paris:20250314T150000\n" +
            "DTEND;TZID=Europe/Paris:20250314T170000\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250313T113032\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUidA + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithFrancesTimeZone.getBytes(StandardCharsets.UTF_8))))
            .block();

        ZonedDateTime proposedStartDate = LocalDateTime.parse("20250320T160000", DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            .atZone(ZoneId.of("Europe/Paris"));
        ZonedDateTime proposedEndDate = proposedStartDate.plusHours(2);

        assertThatCode(() -> testee.updateEvent(testUser, new CalendarUidField(eventUidA), createRescheduledTimingModifier(proposedStartDate, proposedEndDate)).block())
            .doesNotThrowAnyException();

        assertThatThrownBy(() -> testee.updateEvent(testUser, new CalendarUidField(eventUidA), createRescheduledTimingModifier(proposedStartDate, proposedEndDate)).block())
            .isInstanceOf(CalendarEventModifier.NoUpdateRequiredException.class);
    }

    @Test
    void rescheduledTimingShouldThrowWhenEventNotFound() {
        String nonExistentEventUid = UUID.randomUUID().toString();

        ZonedDateTime proposedStartDate = ZonedDateTime.now();
        ZonedDateTime proposedEndDate = proposedStartDate.plusHours(2);

        assertThatThrownBy(() -> testee.updateEvent(testUser, new CalendarUidField(nonExistentEventUid), createRescheduledTimingModifier(proposedStartDate, proposedEndDate)).block())
            .isInstanceOf(CalendarEventNotFoundException.class)
            .hasMessageContaining("Calendar event not found");
    }

    @Test
    void rescheduledTimingShouldThrowWhenUserIsNotOrganizer() {
        String eventUidA = UUID.randomUUID().toString();
        String organizerEmail = UUID.randomUUID() + "@example.com";
        String calendarWithDifferentOrganizer = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "DTSTART;TZID=Europe/Paris:20250314T150000\n" +
            "DTEND;TZID=Europe/Paris:20250314T170000\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:" + organizerEmail + "\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250313T113032\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUidA + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithDifferentOrganizer.getBytes(StandardCharsets.UTF_8))))
            .block();

        ZonedDateTime proposedStartDate = ZonedDateTime.now();
        ZonedDateTime proposedEndDate = proposedStartDate.plusHours(2);

        CalendarEventModifier eventModifier = new CalendarEventModifier(
            CollectionConverters.asScala(List.<CalendarEventUpdatePatch>of(new CalendarEventTimingUpdatePatch(proposedStartDate, proposedEndDate))).toSeq(),
            OptionConverters.toScala(Optional.empty()),
            calendar -> { },
            new OrganizerValidator(testUser.asString()));

        assertThatThrownBy(() -> testee.updateEvent(testUser, new CalendarUidField(eventUidA), eventModifier).block())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Can not update event");
    }

    @Test
    void updateRecurrenceEventShouldSuccess() {
        String eventUidA = UUID.randomUUID().toString();
        String calendarWithFrancesTimeZone = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "DTSTART;TZID=Europe/Paris:20250328T090000\n" +
            "DTEND;TZID=Europe/Paris:20250328T100000\n" +
            "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250313T113032\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUidA + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithFrancesTimeZone.getBytes(StandardCharsets.UTF_8))))
            .block();

        String counterEvent = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "METHOD:COUNTER\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
            "DTSTART;TZID=Europe/Paris:20250409T110000\n" +
            "DTEND;TZID=Europe/Paris:20250409T120000\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:" + openPaasUser.email().asString() +"\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250313T113032\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        CalendarEventModifier calendarEventModifier = CalendarEventModifier.of(CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(counterEvent.getBytes(StandardCharsets.UTF_8))), testUser);

        assertThatCode(() ->  testee.updateEvent(testUser, new CalendarUidField(eventUidA), calendarEventModifier).block())
            .doesNotThrowAnyException();

        DavCalendarObject davCalendarObject = davClient.caldav(openPaasUser.email()).getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(eventUidA)).block();

        String updatedCalendar = davCalendarObject.calendarData().toString();
        assertThat(withoutServerManagedFields(updatedCalendar))
            .isEqualToNormalizingNewlines("BEGIN:VCALENDAR\n" +
                "VERSION:2.0\n" +
                "BEGIN:VEVENT\n" +
                "UID:" + eventUidA + "\n" +
                "DTSTART;TZID=Europe/Paris:20250328T090000\n" +
                "DTEND;TZID=Europe/Paris:20250328T100000\n" +
                "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
                "ORGANIZER;CN=John1 Doe1:mailto:" + openPaasUser.email().asString() +"\n" +
                "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2:mailto:" + openPaasUser.email().asString() +"\n" +
                "END:VEVENT\n" +
                "BEGIN:VEVENT\n" +
                "UID:" + eventUidA + "\n" +
                "DTSTART;TZID=Europe/Paris:20250409T110000\n" +
                "DTEND;TZID=Europe/Paris:20250409T120000\n" +
                "ORGANIZER;CN=John1 Doe1:mailto:" + openPaasUser.email().asString() +"\n" +
                "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2:mailto:" + openPaasUser.email().asString() +"\n" +
                "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
                "SEQUENCE:1\n" +
                "END:VEVENT\n" +
                "END:VCALENDAR\n".trim());
    }

    // Records the iTIP messages Sabre publishes for Twake Calendar Side Service to deliver to attendees
    private static class LocalDeliveryListener implements AutoCloseable {
        private static final String LOCAL_DELIVERY_EXCHANGE = "calendar:itip:localDelivery";
        private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

        private final Connection connection;
        private final Channel channel;
        private final String queue;
        private final List<JsonNode> received = new ArrayList<>();

        LocalDeliveryListener(URI amqpUri) throws Exception {
            ConnectionFactory connectionFactory = new ConnectionFactory();
            connectionFactory.setUri(amqpUri);
            connection = connectionFactory.newConnection();
            channel = connection.createChannel();
            channel.exchangeDeclare(LOCAL_DELIVERY_EXCHANGE, BuiltinExchangeType.FANOUT, true);
            queue = channel.queueDeclare().getQueue();
            channel.queueBind(queue, LOCAL_DELIVERY_EXCHANGE, "");
        }

        List<JsonNode> poll() throws Exception {
            GetResponse response;
            while ((response = channel.basicGet(queue, true)) != null) {
                received.add(OBJECT_MAPPER.readTree(response.getBody()));
            }
            return received;
        }

        @Override
        public void close() throws Exception {
            connection.close();
        }
    }

    // DTSTAMP, PRODID and SCHEDULE-STATUS are generated by Sabre and vary across versions
    private static String withoutServerManagedFields(String calendar) {
        return calendar.replaceAll("(?m)^(DTSTAMP|PRODID):.*\\R?", "")
            .replaceAll(";SCHEDULE-STATUS=[0-9.]+", "")
            .trim();
    }

    private CalendarEventModifier createRescheduledTimingModifier(ZonedDateTime proposedStartDate, ZonedDateTime proposedEndDate) {
        return CalendarEventModifier.of(new CalendarEventTimingUpdatePatch(proposedStartDate, proposedEndDate));
    }

    @Test
     void davClientShouldCreateNewCalendar() {
        ZonedDateTime startDateOfEventA = ZonedDateTime.parse("2025-03-14T14:00:00Z");
        ZonedDateTime endDateOfEventA = startDateOfEventA.plusHours(2);
        CalendarEventHelper calendarEventA = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.ACCEPTED, startDateOfEventA, endDateOfEventA);
        URI davCalendarUri = URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + calendarEventA.uid() + ".ics");
        davClient.caldav(openPaasUser.email()).createCalendar(davCalendarUri, calendarEventA.asCalendar()).block();

        DavCalendarObject result = davClient.caldav(openPaasUser.email()).getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(calendarEventA.uid())).block();
        assertThat(result).isNotNull();
    }

    @Test
    void davClientShouldDeleteCalendar() {
        ZonedDateTime startDateOfEventA = ZonedDateTime.parse("2025-03-14T14:00:00Z");
        ZonedDateTime endDateOfEventA = startDateOfEventA.plusHours(2);
        CalendarEventHelper calendarEventA = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.ACCEPTED, startDateOfEventA, endDateOfEventA);
        URI davCalendarUri = URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + calendarEventA.uid() + ".ics");
        davClient.caldav(openPaasUser.email()).createCalendar(davCalendarUri, calendarEventA.asCalendar()).block();
        davClient.caldav(openPaasUser.email()).deleteCalendar(davCalendarUri).block();

        DavCalendarObject result = davClient.caldav(openPaasUser.email()).getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(calendarEventA.uid())).block();
        assertThat(result).isNull();
    }

    @Test
    void setAttendanceStatusShouldUpdateDavCalendar() {
        ZonedDateTime startDate = ZonedDateTime.parse("2025-03-14T14:00:00Z");
        CalendarEventHelper calendarEvent = new CalendarEventHelper(openPaasUser.email().asString(), PartStat.NEEDS_ACTION, startDate, startDate.plusHours(1));
        pushCalendarToDav(openPaasUser.email().asString(), calendarEvent);

        BlobId blobId = setupCalendarResolver(calendarEvent.uid(), Optional.empty());

        assertThatCode(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.fromPartStat(PartStat.ACCEPTED).get(),
            blobId).block())
            .doesNotThrowAnyException();

        DavCalendarObject davCalendarObject = davClient.caldav(openPaasUser.email()).getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(calendarEvent.uid())).block();

        assertThat(davCalendarObject.calendarData().toString())
            .contains("ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:user2@open-paas.org");
    }

    @Test
    void setAttendanceStatusShouldSupportRecurrenceEvent() {
        String eventUidA = UUID.randomUUID().toString();
        String calendar = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "DTSTART;TZID=Europe/Paris:20250328T090000\n" +
            "DTEND;TZID=Europe/Paris:20250328T100000\n" +
            "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
            "ORGANIZER;CN=John1 Doe1;SCHEDULE-STATUS=3.7:user_8f960db2-199e-42d2-97ac-65ddc344b96e@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "END:VEVENT\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUidA + "\n" +
            "DTSTART;TZID=Europe/Paris:20250409T110000\n" +
            "DTEND;TZID=Europe/Paris:20250409T120000\n" +
            "ORGANIZER;CN=John1 Doe1:" + ORGANIZER + "\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;SCHEDULE-STATUS=1.2:mailto:" + openPaasUser.email().asString() +"\n" +
            "DTSTAMP:20250331T083652Z\n" +
            "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
            "SEQUENCE:1\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUidA + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendar.getBytes(StandardCharsets.UTF_8))))
            .block();

        BlobId blobId = setupCalendarResolver(eventUidA, Optional.of("RECURRENCE-ID;TZID=Europe/Paris:20250409T090000"));

        assertThatCode(() -> testee.setAttendanceStatus(testUser,
            AttendanceStatus.Accepted, blobId).block()).doesNotThrowAnyException();

        DavCalendarObject davCalendarObject = davClient.caldav(openPaasUser.email()).getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(eventUidA)).block();
        String updatedCalendar = davCalendarObject.calendarData().toString();
        assertThat(withoutServerManagedFields(updatedCalendar))
            .isEqualToNormalizingNewlines("BEGIN:VCALENDAR\n" +
                "VERSION:2.0\n" +
                "BEGIN:VEVENT\n" +
                "UID:" + eventUidA + "\n" +
                "DTSTART;TZID=Europe/Paris:20250328T090000\n" +
                "DTEND;TZID=Europe/Paris:20250328T100000\n" +
                "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
                "ORGANIZER;CN=John1 Doe1:" + ORGANIZER + "\n" +
                "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2:mailto:" + openPaasUser.email().asString() +"\n" +
                "END:VEVENT\n" +
                "BEGIN:VEVENT\n" +
                "UID:" + eventUidA + "\n" +
                "DTSTART;TZID=Europe/Paris:20250409T110000\n" +
                "DTEND;TZID=Europe/Paris:20250409T120000\n" +
                "ORGANIZER;CN=John1 Doe1:" + ORGANIZER + "\n" +
                "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
                "SEQUENCE:2\n" +
                "ATTENDEE;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2;PARTSTAT=ACCEPTED:mailto:" + openPaasUser.email().asString() +"\n" +
                "END:VEVENT\n" +
                "END:VCALENDAR\n".trim());
    }

    @Test
    void setAttendanceStatusShouldSucceedWhenEventMissingFromCalDAVByImportingViaITIP() {
        // Event is in the resolver (blob) but has NOT been pushed to CalDAV yet
        String eventUid = UUID.randomUUID().toString();
        BlobId blobId = setupCalendarResolver(eventUid);

        assertThatCode(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .doesNotThrowAnyException();

        DavCalendarObject davCalendarObject = davClient.caldav(openPaasUser.email())
            .getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(eventUid)).block();

        assertThat(davCalendarObject).isNotNull();
        assertThat(davCalendarObject.calendarData().toString()).contains("PARTSTAT=ACCEPTED");
    }

    @Test
    void setAttendanceStatusShouldImportEventWhenOnlyHeldByASubscribedCalendarTheUserDoesNotAttend() {
        // Some organizers (eg Webex) send each invitee its own copy of the event, listing that invitee as the sole attendee:
        // Alice's copy does not list the user, yet the user sees it through its subscription to Alice's calendar
        String eventUid = UUID.randomUUID().toString();
        String aliceCalendar = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250409T110000\n" +
            "DTEND;TZID=Europe/Paris:20250409T120000\n" +
            "ORGANIZER;CN=John1 Doe1:mailto:organizer@external.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + aliceOpenPaasUser.email().asString() + "\n" +
            "DTSTAMP:20250331T083652Z\n" +
            "SEQUENCE:1\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";
        davClient.caldav(aliceOpenPaasUser.email()).createCalendar(
                URI.create("/calendars/" + aliceOpenPaasUser.id().value() + "/" + aliceOpenPaasUser.id().value() + "/" + eventUid + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(aliceCalendar.getBytes(StandardCharsets.UTF_8))))
            .block();
        subscribeToDefaultCalendar(openPaasUser, aliceOpenPaasUser);
        DavUser davUser = new DavUser(openPaasUser.id(), openPaasUser.email());
        assertThat(davClient.caldav(openPaasUser.email()).getCalendarObjects(davUser, new DavUid(eventUid)).collectList().block())
            .as("the user sees Alice's copy through its subscription")
            .isNotEmpty();
        BlobId blobId = setupCalendarResolver(eventUid);

        assertThatCode(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .doesNotThrowAnyException();

        String ownCalendarPath = "/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/";
        List<DavCalendarObject> calendarObjects = davClient.caldav(openPaasUser.email()).getCalendarObjects(davUser, new DavUid(eventUid)).collectList().block();
        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(calendarObjects)
                .filteredOn(calendarObject -> calendarObject.uri().getPath().startsWith(ownCalendarPath))
                .singleElement()
                .satisfies(calendarObject -> assertThat(calendarObject.calendarData().toString())
                    .contains("PARTSTAT=ACCEPTED")
                    .contains("mailto:" + openPaasUser.email().asString()));
            softly.assertThat(davClient.caldav(aliceOpenPaasUser.email())
                    .getCalendarObject(new DavUser(aliceOpenPaasUser.id(), aliceOpenPaasUser.email()), new DavUid(eventUid)).block()
                    .calendarData().toString())
                .doesNotContain(openPaasUser.email().asString())
                .doesNotContain("PARTSTAT=ACCEPTED");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"event-", "réunion-会議-📅-"})
    void setAttendanceStatusShouldNotImportOverACopyOfTheUserThatDoesNotListIt(String uidPrefix) {
        String uid = uidPrefix + UUID.randomUUID();
        pushRawCalendarToDav(UUID.randomUUID().toString(), calendarForImportGuard(uid, "organizer@external.org", "list@open-paas.org"));
        BlobId blobId = forgedRequestForImportGuard(uid, "organizer@external.org");

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventModifier.AttendeeNotFoundException.class);

        assertThat(storedEventForImportGuard(uid))
            .contains("LOCATION:Meeting room")
            .contains("DTSTART;TZID=Europe/Paris:20250409T110000")
            .doesNotContain("Forged location")
            .doesNotContain("PARTSTAT=ACCEPTED");
    }

    @Test
    void setAttendanceStatusShouldNotImportOverAnEventTheUserOrganizes() {
        String uid = UUID.randomUUID().toString();
        pushRawCalendarToDav(uid, calendarForImportGuard(uid, testUser.asString(), "attendee@external.org"));
        BlobId blobId = forgedRequestForImportGuard(uid, testUser.asString());

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventModifier.AttendeeNotFoundException.class);

        assertThat(storedEventForImportGuard(uid))
            .contains("LOCATION:Meeting room")
            .contains("mailto:attendee@external.org")
            .doesNotContain("Forged location");
    }

    @Test
    void setAttendanceStatusShouldNotImportWhenAnOwnedCalendarCannotBeQueried() throws Exception {
        String uid = UUID.randomUUID().toString();
        pushRawCalendarToDav(uid, calendarForImportGuard(uid, "organizer@external.org", testUser.asString()));
        BlobId blobId = forgedRequestForImportGuard(uid, "organizer@external.org");
        DavClient failingClient = spy(davClient);
        doAnswer(invocation -> {
            CalDavClient calDavClient = spy((CalDavClient) invocation.callRealMethod());
            doReturn(Flux.empty()).when(calDavClient).getCalendarObjects(any(), any());
            doReturn(Mono.error(new DavClientException("REPORT failed"))).when(calDavClient).queryCalendarByUid(any(), any());
            return calDavClient;
        }).when(failingClient).caldav(any());
        CalDavEventRepository failingRepository = new CalDavEventRepository(failingClient,
            resources.getMailboxManager().getSessionProvider(),
            username -> Mono.just(new DavUser(openPaasUser.id(), testUser)), calendarResolver,
            resources.getMessageIdManager(), resources.getMessageIdFactory(), username -> Flux.empty());

        assertThatThrownBy(() -> failingRepository.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(DavClientException.class)
            .hasMessageContaining("REPORT failed");

        assertThat(storedEventForImportGuard(uid)).doesNotContain("PARTSTAT=ACCEPTED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/unrelated/calendar.json", "/calendars/OTHER/calendar.json", "not a URI", "/calendars/%s/calendar"})
    void setAttendanceStatusShouldRejectAnInvalidOwnedCalendarHref(String href) {
        String uid = UUID.randomUUID().toString();
        BlobId blobId = forgedRequestForImportGuard(uid, "organizer@external.org");
        CalDavEventRepository repository = repositoryWithImportResponses(new CalendarListResponse(List.of(href.formatted(openPaasUser.id().value()))),
            XMLUtil.parse("<d:multistatus xmlns:d=\"DAV:\"/>", DavMultistatus.class));

        assertThatThrownBy(() -> repository.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(DavClientException.class)
            .hasMessageContaining("Invalid owned calendar href");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not an iCalendar"})
    void setAttendanceStatusShouldNotImportWhenAReportedCopyCannotBeRead(String data) {
        String uid = UUID.randomUUID().toString();
        BlobId blobId = forgedRequestForImportGuard(uid, "organizer@external.org");
        CalDavEventRepository repository = repositoryWithImportResponses(ownedCalendarResponse(), reportWithCalendarData(data));

        assertThatThrownBy(() -> repository.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventNotFoundException.class);

        assertThat(davClient.caldav(testUser).getCalendarObjects(new DavUser(openPaasUser.id(), testUser), new DavUid(uid)).collectList().block())
            .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"prefix-event", "EVENT"})
    void setAttendanceStatusShouldImportWhenTheReportOnlyContainsAnotherUid(String otherUid) {
        String uid = "event";
        BlobId blobId = forgedRequestForImportGuard(uid, "organizer@external.org");
        String otherCalendar = calendarForImportGuard(otherUid, "organizer@external.org", testUser.asString());
        CalDavEventRepository repository = repositoryWithImportResponses(ownedCalendarResponse(), reportWithCalendarData(otherCalendar));

        assertThatCode(() -> repository.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .doesNotThrowAnyException();

        assertThat(storedEventForImportGuard(uid)).contains("PARTSTAT=ACCEPTED");
    }

    private CalendarListResponse ownedCalendarResponse() {
        return new CalendarListResponse(List.of("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + ".json"));
    }

    private DavMultistatus reportWithCalendarData(String data) {
        return XMLUtil.parse("""
            <d:multistatus xmlns:d="DAV:" xmlns:cal="urn:ietf:params:xml:ns:caldav">
              <d:response><d:href>/calendar/event.ics</d:href><d:propstat><d:prop>
                <cal:calendar-data><![CDATA[%s]]></cal:calendar-data>
              </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            </d:multistatus>
            """.formatted(data), DavMultistatus.class);
    }

    private CalDavEventRepository repositoryWithImportResponses(CalendarListResponse listing, DavMultistatus report) {
        CalDavClient calDavClient = spy(davClient.caldav(testUser));
        doReturn(Mono.just(listing)).when(calDavClient).findUserOwnedCalendars(any());
        doReturn(Mono.just(report)).when(calDavClient).queryCalendarByUid(any(), any());
        DavClient client = spy(davClient);
        doReturn(calDavClient).when(client).caldav(testUser);
        return new CalDavEventRepository(client, resources.getMailboxManager().getSessionProvider(),
            username -> Mono.just(new DavUser(openPaasUser.id(), testUser)), calendarResolver,
            resources.getMessageIdManager(), resources.getMessageIdFactory(), username -> Flux.empty());
    }

    @Test
    void setAttendanceStatusShouldNotImportWhenTheBlobIsNotPartOfAMail() {
        String uid = UUID.randomUUID().toString();
        setupCalendarResolver(uid);
        BlobId uploadedBlob = BlobId.of("uploaded-" + UUID.randomUUID()).get();

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, uploadedBlob).block())
            .isInstanceOf(CalendarEventImportRefusedException.class);

        assertThat(davClient.caldav(testUser).getCalendarObjects(new DavUser(openPaasUser.id(), testUser), new DavUid(uid)).collectList().block())
            .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-an-email", "broken <address", "organizer@open-paas.org <organizer@open-paas.org>",
        "Organizer (team <organizer@open-paas.org>", "Organizer \"team <organizer@open-paas.org>"})
    void setAttendanceStatusShouldNotImportWhenTheMailHasAnInvalidFrom(String from) {
        String uid = UUID.randomUUID().toString();
        setupCalendarResolver(uid);
        BlobId blobId = mailHoldingTheEvent(from);

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventImportRefusedException.class);
    }

    @Test
    void setAttendanceStatusShouldNotImportWhenTheMailHasNoFrom() {
        String uid = UUID.randomUUID().toString();
        setupCalendarResolver(uid);
        BlobId blobId = mailHoldingTheEvent(null);

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventImportRefusedException.class);
    }

    @Test
    void setAttendanceStatusShouldImportWhenTheFromIncludesADisplayName() {
        String uid = UUID.randomUUID().toString();
        setupCalendarResolver(uid);
        BlobId blobId = mailHoldingTheEvent("Organizer <organizer@open-paas.org>");

        assertThatCode(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .doesNotThrowAnyException();

        assertThat(storedEventForImportGuard(uid)).contains("PARTSTAT=ACCEPTED");
    }

    @Test
    void setAttendanceStatusShouldImportRecordingTheSenderWhenItIsNotTheOrganizer() {
        String uid = UUID.randomUUID().toString();
        setupCalendarResolver(uid);
        BlobId blobId = mailHoldingTheEvent("attacker@evil.org");

        assertThatCode(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .doesNotThrowAnyException();

        assertThat(storedEventForImportGuard(uid).replace("\r\n ", ""))
            .contains("PARTSTAT=ACCEPTED")
            .containsPattern("ORGANIZER;[^\\r\\n]*SENT-BY=\"mailto:attacker@evil.org\"[^\\r\\n]*:(?i:mailto:)?" + ORGANIZER);
    }

    @Test
    void setAttendanceStatusShouldPreserveAnAlignedOrganizer() {
        String uid = UUID.randomUUID().toString();
        BlobId blobId = setupCalendarResolver(uid);

        testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block();

        assertThat(storedEventForImportGuard(uid)).contains("PARTSTAT=ACCEPTED").doesNotContain("SENT-BY");
    }

    @ParameterizedTest
    @CsvSource({
        "sales%team@evil.org, mailto:sales%25team@evil.org",
        "sales#team@evil.org, mailto:sales%23team@evil.org",
        "sales?team@evil.org, mailto:sales%3Fteam@evil.org"
    })
    void setAttendanceStatusShouldImportRecordingAnEncodedSender(String sender, String expectedSentBy) {
        String uid = UUID.randomUUID().toString();
        setupCalendarResolver(uid);
        BlobId blobId = mailHoldingTheEvent(sender);

        testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block();

        assertThat(storedEventForImportGuard(uid).replace("\r\n ", ""))
            .contains("PARTSTAT=ACCEPTED")
            .contains("SENT-BY=\"" + expectedSentBy + "\"");
    }

    @Test
    void setAttendanceStatusShouldRecordASenderSharingTheDomainOfTheOrganizer() {
        String uid = UUID.randomUUID().toString();
        setupCalendarResolver(uid);
        BlobId blobId = mailHoldingTheEvent("calendar@open-paas.org");

        testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block();

        assertThat(storedEventForImportGuard(uid).replace("\r\n ", ""))
            .contains("SENT-BY=\"mailto:calendar@open-paas.org\"");
    }

    @Test
    void setAttendanceStatusShouldKeepTheAlignedSentByDelegate() {
        String uid = UUID.randomUUID().toString();
        Calendar request = stringAsCalendar(calendarForImportGuard(uid, "organizer@external.org", testUser.asString())
            .replace("BEGIN:VEVENT", "METHOD:REQUEST\nBEGIN:VEVENT")
            .replace("ORGANIZER:", "ORGANIZER;SENT-BY=\"mailto:assistant@external.org\":"));
        when(calendarResolver.resolveRequestCalendar(any(), any(), any())).thenReturn(SMono.just(request));
        BlobId blobId = mailHoldingTheEvent("assistant@external.org");

        testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block();

        assertThat(storedEventForImportGuard(uid).replace("\r\n ", ""))
            .contains("SENT-BY=\"mailto:assistant@external.org\"");
    }

    @Test
    void setAttendanceStatusShouldReplaceAnUnalignedSentByAndPreserveTheRequest() {
        String uid = UUID.randomUUID().toString();
        Calendar request = stringAsCalendar(calendarForImportGuard(uid, "organizer@external.org", testUser.asString())
            .replace("BEGIN:VEVENT", "METHOD:REQUEST\nBEGIN:VEVENT")
            .replace("ORGANIZER:", "ORGANIZER;SENT-BY=\"mailto:assistant@external.org\":"));
        String originalRequest = request.toString();
        when(calendarResolver.resolveRequestCalendar(any(), any(), any())).thenReturn(SMono.just(request));
        BlobId blobId = mailHoldingTheEvent("attacker@evil.org");

        testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block();

        assertThat(storedEventForImportGuard(uid).replace("\r\n ", ""))
            .contains("SENT-BY=\"mailto:attacker@evil.org\"")
            .doesNotContain("assistant@external.org");
        assertThat(request.toString()).isEqualTo(originalRequest);
    }

    @Test
    void setAttendanceStatusShouldImportAnEventWithoutOrganizer() {
        String uid = UUID.randomUUID().toString();
        Calendar request = stringAsCalendar(calendarForImportGuard(uid, "organizer@external.org", testUser.asString())
            .replace("BEGIN:VEVENT", "METHOD:REQUEST\nBEGIN:VEVENT")
            .replace("ORGANIZER:mailto:organizer@external.org\n", ""));
        when(calendarResolver.resolveRequestCalendar(any(), any(), any())).thenReturn(SMono.just(request));
        BlobId blobId = mailHoldingTheEvent(ORGANIZER);

        testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block();

        assertThat(storedEventForImportGuard(uid)).contains("PARTSTAT=ACCEPTED");
    }

    private String calendarForImportGuard(String uid, String organizer, String attendee) {
        return """
            BEGIN:VCALENDAR
            VERSION:2.0
            PRODID:-//Twake Mail//EN
            BEGIN:VEVENT
            UID:%s
            SUMMARY:Original meeting
            DTSTART;TZID=Europe/Paris:20250409T110000
            DTEND;TZID=Europe/Paris:20250409T120000
            LOCATION:Meeting room
            ORGANIZER:mailto:%s
            ATTENDEE;PARTSTAT=NEEDS-ACTION:mailto:%s
            DTSTAMP:20250331T083652Z
            SEQUENCE:1
            END:VEVENT
            END:VCALENDAR
            """.formatted(uid, organizer, attendee);
    }

    private BlobId forgedRequestForImportGuard(String uid, String organizer) {
        BlobId blobId = setupCalendarResolver(uid);
        String request = calendarForImportGuard(uid, organizer, testUser.asString())
            .replace("BEGIN:VEVENT", "METHOD:REQUEST\nBEGIN:VEVENT")
            .replace("LOCATION:Meeting room", "LOCATION:Forged location")
            .replace("20250409", "20250410")
            .replace("SEQUENCE:1", "SEQUENCE:5");
        when(calendarResolver.resolveRequestCalendar(any(), any(), any())).thenReturn(SMono.just(stringAsCalendar(request)));
        return blobId;
    }

    private String storedEventForImportGuard(String uid) {
        return davClient.caldav(testUser).getCalendarObject(new DavUser(openPaasUser.id(), testUser), new DavUid(uid)).block()
            .calendarData().toString();
    }

    // The owner publishes its default calendar, which the subscriber then subscribes to, as Twake Calendar does
    private void subscribeToDefaultCalendar(OpenPaasUser subscriber, OpenPaasUser owner) {
        String ownerCalendar = "/calendars/" + owner.id().value() + "/" + owner.id().value() + ".json";
        assertThat(sendDavJsonRequest(owner, HttpMethod.valueOf("ACL"), ownerCalendar, """
            {"public_right": "{DAV:}read"}"""))
            .isEqualTo(200);

        assertThat(sendDavJsonRequest(subscriber, HttpMethod.POST, "/calendars/" + subscriber.id().value() + ".json", """
            {
              "id": "%s",
              "dav:name": "Owner calendar",
              "calendarserver:source": { "href": "%s" }
            }""".formatted(UUID.randomUUID(), ownerCalendar)))
            .isEqualTo(201);
    }

    private int sendDavJsonRequest(OpenPaasUser user, HttpMethod method, String uri, String body) {
        DavConfiguration davConfiguration = dockerOpenPaasExtension.dockerOpenPaasSetup().davConfiguration();

        return HttpClient.create()
            .baseUrl(davConfiguration.baseUrl().toString())
            .headers(headers -> headers.add(HttpHeaderNames.AUTHORIZATION, davConfiguration.authenticationToken(user.email().asString()))
                .add(HttpHeaderNames.CONTENT_TYPE, "application/json")
                .add(HttpHeaderNames.ACCEPT, "application/json"))
            .request(method)
            .uri(uri)
            .send(ByteBufFlux.fromString(Mono.just(body)))
            .response()
            .map(response -> response.status().code())
            .block();
    }

    @Test
    void setAttendanceStatusShouldSucceedForITIPImportedRecurrenceOverrideWithoutMasterEvent() {
        // The attendee only got invited to a single occurrence: the ITIP REQUEST carries a RECURRENCE-ID but no master event.
        String eventUid = UUID.randomUUID().toString();
        String requestCalendar = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 5.0.0//EN\n" +
            "CALSCALE:GREGORIAN\n" +
            "METHOD:REQUEST\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "TRANSP:OPAQUE\n" +
            "DTSTART;TZID=Europe/Paris:20261013T100000\n" +
            "DTEND;TZID=Europe/Paris:20261013T103000\n" +
            "CLASS:PUBLIC\n" +
            "SEQUENCE:5\n" +
            "SUMMARY:Daily\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "RECURRENCE-ID;TZID=Europe/Paris:20261013T100000\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:other@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "ATTENDEE;PARTSTAT=ACCEPTED;RSVP=FALSE;ROLE=CHAIR;CUTYPE=INDIVIDUAL:mailto:organizer@open-paas.org\n" +
            "DTSTAMP:20261012T093540Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";
        when(calendarResolver.resolveRequestCalendar(any(), any(), any()))
            .thenReturn(SMono.just(stringAsCalendar(requestCalendar)));
        BlobId blobId = mailHoldingTheEvent("organizer@open-paas.org");

        // First reply imports the event via ITIP: CalDAV then stores the lone override, without master event
        assertThatCode(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .doesNotThrowAnyException();
        // Replying again on the already ITIP-imported event
        assertThatCode(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Declined, blobId).block())
            .doesNotThrowAnyException();

        DavCalendarObject davCalendarObject = davClient.caldav(openPaasUser.email())
            .getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(eventUid)).block();
        assertThat(davCalendarObject.calendarData().toString().replace("\r\n ", ""))
            .contains("RECURRENCE-ID;TZID=Europe/Paris:20261013T100000")
            .containsPattern("PARTSTAT=DECLINED[^\r\n]*:mailto:" + openPaasUser.email().asString());
    }

    @Test
    void setAttendanceStatusShouldThrowWhenEventIsCancelled() {
        String eventUid = UUID.randomUUID().toString();
        String cancelledCalendar = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20260424T123000\n" +
            "DTEND;TZID=Europe/Paris:20260424T133000\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2:mailto:" + openPaasUser.email().asString() + "\n" +
            "STATUS:CANCELLED\n" +
            "DTSTAMP:20260420T134701Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(cancelledCalendar.getBytes(StandardCharsets.UTF_8))))
            .block();

        BlobId blobId = setupCalendarResolver(eventUid);

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventCancelledException.class)
            .hasMessageContaining("Calendar event is cancelled");
    }

    @Test
    void setAttendanceStatusShouldNotModifyCancelledEvent() {
        String eventUid = UUID.randomUUID().toString();
        String cancelledCalendar = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20260424T123000\n" +
            "DTEND;TZID=Europe/Paris:20260424T133000\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL;CN=John2 Doe2:mailto:" + openPaasUser.email().asString() + "\n" +
            "STATUS:CANCELLED\n" +
            "DTSTAMP:20260420T134701Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(cancelledCalendar.getBytes(StandardCharsets.UTF_8))))
            .block();
        String calendarDataBeforeReply = readCalendarData(eventUid);

        BlobId blobId = setupCalendarResolver(eventUid);

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Declined, blobId).block())
            .isInstanceOf(CalendarEventCancelledException.class);
        assertThat(readCalendarData(eventUid))
            .isEqualTo(calendarDataBeforeReply)
            .doesNotContain("PARTSTAT=DECLINED");
    }

    @Test
    void setAttendanceStatusShouldNotModifyCancelledRecurrenceOverride() {
        String eventUid = UUID.randomUUID().toString();
        String calendarWithCancelledOverride = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250328T090000\n" +
            "DTEND;TZID=Europe/Paris:20250328T100000\n" +
            "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "END:VEVENT\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250409T090000\n" +
            "DTEND;TZID=Europe/Paris:20250409T100000\n" +
            "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "STATUS:CANCELLED\n" +
            "DTSTAMP:20250401T000000Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithCancelledOverride.getBytes(StandardCharsets.UTF_8))))
            .block();
        String calendarDataBeforeReply = readCalendarData(eventUid);

        BlobId blobId = setupCalendarResolver(eventUid, Optional.of("RECURRENCE-ID;TZID=Europe/Paris:20250409T090000"));

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Declined, blobId).block())
            .isInstanceOf(CalendarEventCancelledException.class);
        assertThat(readCalendarData(eventUid))
            .isEqualTo(calendarDataBeforeReply)
            .doesNotContain("PARTSTAT=DECLINED");
    }

    @Test
    void setAttendanceStatusShouldThrowWhenTargetedRecurrenceOverrideIsCancelled() {
        String eventUid = UUID.randomUUID().toString();
        String calendarWithCancelledOverride = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250328T090000\n" +
            "DTEND;TZID=Europe/Paris:20250328T100000\n" +
            "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "END:VEVENT\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250409T090000\n" +
            "DTEND;TZID=Europe/Paris:20250409T100000\n" +
            "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "STATUS:CANCELLED\n" +
            "DTSTAMP:20250401T000000Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithCancelledOverride.getBytes(StandardCharsets.UTF_8))))
            .block();

        BlobId blobId = setupCalendarResolver(eventUid, Optional.of("RECURRENCE-ID;TZID=Europe/Paris:20250409T090000"));

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventCancelledException.class)
            .hasMessageContaining("Calendar event is cancelled");
    }

    @Test
    void setAttendanceStatusShouldDetectCancelledOverrideNextToAnOverrideWithAnUnknownTimeZone() {
        String eventUid = UUID.randomUUID().toString();
        pushRawCalendarToDav(eventUid, calendarWithAnUnknownTimeZoneOverride(eventUid, "STATUS:CANCELLED\n"));

        BlobId blobId = setupCalendarResolver(eventUid, Optional.of("RECURRENCE-ID;TZID=Europe/Paris:20250409T090000"));

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventCancelledException.class);
    }

    @Test
    void setAttendanceStatusShouldRejectCalendarWithAnOverrideWithAnUnknownTimeZone() {
        String eventUid = UUID.randomUUID().toString();
        pushRawCalendarToDav(eventUid, calendarWithAnUnknownTimeZoneOverride(eventUid, ""));

        BlobId blobId = setupCalendarResolver(eventUid, Optional.of("RECURRENCE-ID;TZID=Europe/Paris:20250409T090000"));

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("RECURRENCE-ID");
    }

    private String calendarWithAnUnknownTimeZoneOverride(String eventUid, String validOverrideExtraLines) {
        return "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250402T090000\n" +
            "DTEND;TZID=Europe/Paris:20250402T100000\n" +
            "RECURRENCE-ID;TZID=Europe/Pa:20250402T090000\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "DTSTAMP:20250401T000000Z\n" +
            "END:VEVENT\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250409T090000\n" +
            "DTEND;TZID=Europe/Paris:20250409T100000\n" +
            "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            validOverrideExtraLines +
            "DTSTAMP:20250401T000000Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";
    }

    // ical4j can not serialize a RECURRENCE-ID with an unknown TZID: the raw calendar is pushed as is
    private void pushRawCalendarToDav(String eventUid, String rawCalendar) {
        DavConfiguration davConfiguration = dockerOpenPaasExtension.dockerOpenPaasSetup().davConfiguration();

        Integer statusCode = HttpClient.create()
            .baseUrl(davConfiguration.baseUrl().toString())
            .headers(headers -> headers.add(HttpHeaderNames.AUTHORIZATION, davConfiguration.authenticationToken(openPaasUser.email().asString()))
                .add(HttpHeaderNames.CONTENT_TYPE, "text/calendar"))
            .put()
            .uri("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics")
            .send(ByteBufFlux.fromString(Mono.just(rawCalendar)))
            .response()
            .map(response -> response.status().code())
            .block();

        assertThat(statusCode).isEqualTo(201);
    }

    @Test
    void setAttendanceStatusShouldSucceedForMasterWhenOnlyOverrideIsCancelled() {
        String eventUid = UUID.randomUUID().toString();
        String calendarWithCancelledOverride = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250328T090000\n" +
            "DTEND;TZID=Europe/Paris:20250328T100000\n" +
            "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "END:VEVENT\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250409T090000\n" +
            "DTEND;TZID=Europe/Paris:20250409T100000\n" +
            "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "STATUS:CANCELLED\n" +
            "DTSTAMP:20250401T000000Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(calendarWithCancelledOverride.getBytes(StandardCharsets.UTF_8))))
            .block();

        // No RECURRENCE-ID in the resolver: targets the master event, which is not cancelled
        BlobId blobId = setupCalendarResolver(eventUid);

        assertThatCode(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .doesNotThrowAnyException();
    }

    @Test
    void setAttendanceStatusShouldNotModifyOccurrenceOfCancelledSeries() {
        String eventUid = UUID.randomUUID().toString();
        String cancelledSeries = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250328T090000\n" +
            "DTEND;TZID=Europe/Paris:20250328T100000\n" +
            "RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=WE\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "STATUS:CANCELLED\n" +
            "DTSTAMP:20250401T000000Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(cancelledSeries.getBytes(StandardCharsets.UTF_8))))
            .block();
        String calendarDataBeforeReply = readCalendarData(eventUid);

        BlobId blobId = setupCalendarResolver(eventUid, Optional.of("RECURRENCE-ID;TZID=Europe/Paris:20250402T090000"));

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventCancelledException.class);
        assertThat(readCalendarData(eventUid))
            .isEqualTo(calendarDataBeforeReply)
            .doesNotContain("PARTSTAT=ACCEPTED");
    }

    @Test
    void setAttendanceStatusShouldNotModifyLoneCancelledOverrideWhenNoRecurrenceId() {
        String eventUid = UUID.randomUUID().toString();
        String loneCancelledOverride = "BEGIN:VCALENDAR\n" +
            "VERSION:2.0\n" +
            "PRODID:-//Sabre//Sabre VObject 4.5.7//EN\n" +
            "BEGIN:VEVENT\n" +
            "UID:" + eventUid + "\n" +
            "DTSTART;TZID=Europe/Paris:20250409T090000\n" +
            "DTEND;TZID=Europe/Paris:20250409T100000\n" +
            "RECURRENCE-ID;TZID=Europe/Paris:20250409T090000\n" +
            "ORGANIZER;CN=organizer:mailto:organizer@open-paas.org\n" +
            "ATTENDEE;PARTSTAT=NEEDS-ACTION;RSVP=TRUE;ROLE=REQ-PARTICIPANT;CUTYPE=INDIVIDUAL:mailto:" + openPaasUser.email().asString() + "\n" +
            "STATUS:CANCELLED\n" +
            "DTSTAMP:20250401T000000Z\n" +
            "END:VEVENT\n" +
            "END:VCALENDAR\n";

        davClient.caldav(openPaasUser.email()).createCalendar(
                URI.create("/calendars/" + openPaasUser.id().value() + "/" + openPaasUser.id().value() + "/" + eventUid + ".ics"),
                CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(loneCancelledOverride.getBytes(StandardCharsets.UTF_8))))
            .block();
        String calendarDataBeforeReply = readCalendarData(eventUid);

        BlobId blobId = setupCalendarResolver(eventUid, Optional.empty());

        assertThatThrownBy(() -> testee.setAttendanceStatus(testUser, AttendanceStatus.Accepted, blobId).block())
            .isInstanceOf(CalendarEventCancelledException.class);
        assertThat(readCalendarData(eventUid))
            .isEqualTo(calendarDataBeforeReply)
            .doesNotContain("PARTSTAT=ACCEPTED");
    }

    private String readCalendarData(String eventUid) {
        return davClient.caldav(openPaasUser.email())
            .getCalendarObject(new DavUser(openPaasUser.id(), openPaasUser.email()), new DavUid(eventUid))
            .block()
            .calendarData()
            .toString();
    }

    private Calendar stringAsCalendar(String input) {
        return CalendarEventParsed.parseICal4jCalendar(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
    }
}
