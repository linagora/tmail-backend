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

package com.linagora.tmail.dav;

import static com.linagora.tmail.james.jmap.model.CalendarEventAttendanceResults.AttendanceResult;
import static org.apache.james.util.ReactorUtils.DEFAULT_CONCURRENCY;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import jakarta.inject.Inject;

import org.apache.commons.lang3.Strings;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.jmap.mail.BlobId;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.SessionProvider;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.base.Preconditions;
import com.linagora.tmail.dav.cal.CalendarListResponse;
import com.linagora.tmail.dav.cal.FreeBusyRequest;
import com.linagora.tmail.dav.cal.FreeBusyResponse;
import com.linagora.tmail.dav.xml.DavResponse;
import com.linagora.tmail.james.jmap.AttendanceStatus;
import com.linagora.tmail.james.jmap.CalendarEventCancelledException;
import com.linagora.tmail.james.jmap.CalendarEventNotFoundException;
import com.linagora.tmail.james.jmap.CalendarEventRepository;
import com.linagora.tmail.james.jmap.calendar.CalendarEventModifier;
import com.linagora.tmail.james.jmap.calendar.CalendarEventModifier.AttendeeNotFoundException;
import com.linagora.tmail.james.jmap.calendar.CalendarResolver;
import com.linagora.tmail.james.jmap.model.CalendarEventAttendanceResults;
import com.linagora.tmail.james.jmap.model.CalendarEventParsed;
import com.linagora.tmail.james.jmap.model.CalendarUidField;
import com.linagora.tmail.james.jmap.model.EventAttendanceStatusEntry;
import com.linagora.tmail.james.jmap.model.RecurrenceIdField;

import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.Component;
import net.fortuna.ical4j.model.Property;
import net.fortuna.ical4j.model.component.VEvent;
import net.fortuna.ical4j.model.property.Organizer;
import net.fortuna.ical4j.model.property.Status;
import net.fortuna.ical4j.model.property.immutable.ImmutableMethod;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import scala.jdk.javaapi.OptionConverters;

public class CalDavEventRepository implements CalendarEventRepository {

    private static final Logger LOGGER = LoggerFactory.getLogger(CalDavEventRepository.class);

    public enum FreeBusyStatus {
        BUSY,
        FREE;

        static FreeBusyStatus isBusy(boolean isBusy) {
            if (isBusy) {
                return BUSY;
            }
            return FREE;
        }
    }

    // Declared by decreasing relevance: the most relevant outcome among the calendar objects of an event wins
    private enum UpdateOutcome {
        UPDATED,
        CANCELLED,
        // The user does not attend this copy of the event, eg one held by the calendar of a colleague the user subscribed to
        NOT_ATTENDEE,
        SKIPPED;

        static UpdateOutcome mostRelevant(UpdateOutcome outcome1, UpdateOutcome outcome2) {
            if (outcome1.compareTo(outcome2) <= 0) {
                return outcome1;
            }
            return outcome2;
        }

        Mono<Void> asResult(Username username, CalendarUidField eventUid) {
            return switch (this) {
                case UPDATED -> Mono.empty();
                case CANCELLED -> Mono.error(new CalendarEventCancelledException(username, eventUid));
                case NOT_ATTENDEE -> Mono.error(new AttendeeNotFoundException(username.asString()));
                case SKIPPED -> Mono.error(new CalendarEventNotFoundException(username, eventUid));
            };
        }
    }

    private final DavClient davClient;
    private final SessionProvider sessionProvider;
    private final DavUserProvider davUserProvider;
    private final CalendarResolver calendarResolver;

    @Inject
    public CalDavEventRepository(DavClient davClient,
                                 SessionProvider sessionProvider,
                                 DavUserProvider davUserProvider,
                                 CalendarResolver calendarResolver) {
        this.davClient = davClient;
        this.sessionProvider = sessionProvider;
        this.davUserProvider = davUserProvider;
        this.calendarResolver = calendarResolver;
    }

    @Override
    public Publisher<CalendarEventAttendanceResults> getAttendanceStatus(Username username, List<BlobId> blobIds) {
        return davUserProvider.provide(username)
            .flatMapMany(davUser -> Flux.fromIterable(blobIds)
                .flatMap(blobId -> getAttendanceStatus(davUser, blobId), DEFAULT_CONCURRENCY))
            .reduce(CalendarEventAttendanceResults::merge);
    }

    private Mono<CalendarEventAttendanceResults> getAttendanceStatus(DavUser davUser, BlobId blobId) {
        return fetchCalendarObject(davUser, blobId)
            .flatMap(calendarEventParsed ->
                Mono.justOrEmpty(OptionConverters.toJava(calendarEventParsed.getAttendanceStatus(davUser.username().asString())))
                    .flatMap(attendanceStatus -> freeBusyQuery(davUser, calendarEventParsed)
                        .map(freeBusyStatus -> EventAttendanceStatusEntry.of(blobId, attendanceStatus, FreeBusyStatus.FREE.equals(freeBusyStatus)))))
            .map(AttendanceResult()::done)
            .switchIfEmpty(Mono.just(AttendanceResult().notFound(blobId)))
            .onErrorResume(error -> Mono.just(AttendanceResult().notDone(blobId, error)));
    }

    private Mono<CalendarEventParsed> fetchCalendarObject(DavUser davUser, BlobId blobId) {
        MailboxSession session = sessionProvider.createSystemSession(davUser.username());

        return Mono.from(calendarResolver.resolveRequestCalendar(blobId, session, OptionConverters.toScala(Optional.empty())))
            .flatMap(requestCalendar -> {
                DavUid eventUid = DavUid.fromCalendarUidField(CalendarUidField.getEventUidFromCalendar(requestCalendar));
                Optional<String> recurrenceId = RecurrenceIdField.getRecurrenceIdAsString(requestCalendar);
                return davClient.caldav(davUser.username()).getCalendarObject(davUser, eventUid)
                    .switchIfEmpty(Mono.error(() -> new DavClientException("Unable to find any calendar objects containing VEVENT with id '%s'".formatted(eventUid))))
                    .map(davCalendarObject -> davCalendarObject.parse(recurrenceId));
            });
    }

    public Mono<FreeBusyStatus> freeBusyQuery(DavUser davUser, CalendarEventParsed calendarEventParsed) {
        Function<FreeBusyResponse, Boolean> isBusyFunction = freeBusyResponse -> freeBusyResponse.users()
            .stream().anyMatch(user -> user.calendars()
                .stream().anyMatch(FreeBusyResponse.Calendar::isBusy));

        return Mono.justOrEmpty(FreeBusyRequest.tryFromCalendarEventParsed(calendarEventParsed))
            .map(builder -> builder.user(davUser.userId()).build())
            .flatMap(request -> davClient.caldav(davUser.username()).freeBusyQuery(davUser, request))
            .map(isBusyFunction)
            .map(FreeBusyStatus::isBusy)
            .defaultIfEmpty(FreeBusyStatus.FREE);
    }

    @Override
    public Mono<Void> setAttendanceStatus(Username username, AttendanceStatus attendanceStatus, BlobId eventBlobId) {
        return davUserProvider.provide(username)
            .flatMap(davUser -> setAttendanceStatus(username, eventBlobId, attendanceStatus, sessionProvider.createSystemSession(username)));
    }

    private Mono<Void> setAttendanceStatus(Username username, BlobId blobId, AttendanceStatus attendanceStatus, MailboxSession session) {
        return calendarResolver.resolveRequestCalendar(blobId, session, OptionConverters.toScala(Optional.of(ImmutableMethod.REQUEST))).asJava()
            .flatMap(calendar -> {
                CalendarUidField eventUid = CalendarUidField.getEventUidFromCalendar(calendar);
                CalendarEventModifier eventModifier = CalendarEventModifier.withPartStat(username.asString(), attendanceStatus.toPartStat(), calendar);
                // The event may only be held by calendars the user does not attend, eg a subscribed calendar.
                return updateEvent(username, eventUid, eventModifier)
                    .onErrorResume(error -> error instanceof CalendarEventNotFoundException || error instanceof AttendeeNotFoundException,
                        error -> mayImport(username, eventUid)
                            .flatMap(mayImport -> {
                                if (mayImport) {
                                    return importEventViaITIP(username, calendar)
                                        .then(updateEvent(username, eventUid, eventModifier));
                                }
                                return Mono.error(error);
                            }));
            });
    }

    /**
     * Recheck owned calendars before import: the update lookup skips calendars it cannot query.
     * Existing copies block import, and lookup failures must not be interpreted as absence.
     */
    private Mono<Boolean> mayImport(Username username, CalendarUidField eventUid) {
        DavUid davUid = DavUid.fromCalendarUidField(eventUid);
        CalDavClient calDavClient = davClient.caldav(username);
        return davUserProvider.provide(username)
            .flatMap(davUser -> calDavClient.findUserOwnedCalendars(davUser)
                .flatMapIterable(CalendarListResponse::hrefs)
                .map(href -> ownedCalendarURI(href, davUser))
                .distinct()
                .concatMap(calendar -> calDavClient.queryCalendarByUid(calendar, davUid))
                .any(report -> report.getResponses().stream().anyMatch(response -> mayHoldEvent(response, davUid)))
                .map(held -> !held));
    }

    private URI ownedCalendarURI(String href, DavUser user) {
        try {
            String path = URI.create(href).getRawPath();
            Preconditions.checkArgument(path != null && path.startsWith(CalDavClient.CALENDAR_PATH + user.userId().value() + "/") && path.endsWith(".json"),
                "Expected a calendar in the user's home");
            return URI.create(Strings.CS.removeEnd(path, ".json") + "/");
        } catch (RuntimeException e) {
            throw new DavClientException("Invalid owned calendar href: " + href, e);
        }
    }

    private static boolean mayHoldEvent(DavResponse response, DavUid eventUid) {
        try {
            return DavCalendarObject.fromDavResponse(response)
                .map(calendarObject -> calendarObject.hasVEventWithUid(eventUid))
                .orElse(true);
        } catch (Exception e) {
            // ical4j may throw undeclared checked exceptions; an unreadable copy must block import.
            LOGGER.warn("Unparsable calendar object {} while looking for event '{}': treated as an existing copy",
                response.getHrefValue().orElse(""), eventUid.value(), e);
            return true;
        }
    }

    private Mono<Void> importEventViaITIP(Username username, Calendar calendar) {
        return davUserProvider.provide(username)
            .flatMap(davUser -> {
                try {
                    VEvent vevent = (VEvent) calendar.getComponent(Component.VEVENT)
                        .orElseThrow(() -> new RuntimeException("No VEVENT found in calendar"));

                    String organizerEmail = Optional.ofNullable(vevent.getOrganizer())
                        .map(Organizer::getCalAddress)
                        .map(uri -> uri.getSchemeSpecificPart().isEmpty() ? uri.toString() : uri.getSchemeSpecificPart())
                        .orElse(username.asString());

                    ObjectMapper mapper = new ObjectMapper();
                    ObjectNode node = mapper.createObjectNode();
                    node.put("ical", calendar.toString());
                    node.put("sender", organizerEmail);
                    node.put("recipient", username.asString());
                    node.put("replyTo", organizerEmail);
                    vevent.getUid().ifPresent(uid -> node.put("uid", uid.getValue()));
                    vevent.getDateStamp().ifPresent(ds -> node.put("dtstamp", ds.getValue()));
                    calendar.getProperty(Property.METHOD).ifPresent(m -> node.put("method", m.getValue()));
                    Optional.ofNullable(vevent.getSequence()).ifPresent(seq -> node.put("sequence", seq.getValue()));
                    Optional.ofNullable(vevent.getRecurrenceId()).ifPresent(rid -> node.put("recurrence-id", rid.getValue()));

                    return davClient.caldav(username).sendITIPRequest(
                        URI.create(CalDavClient.CALENDAR_PATH + davUser.userId().value()),
                        mapper.writeValueAsBytes(node));
                } catch (Exception e) {
                    return Mono.error(e);
                }
            });
    }

    // Signals, from within the calendar object updater, that the fetched version is cancelled and must not be written
    private static class CancelledCalendarObjectException extends RuntimeException {
        CancelledCalendarObjectException(URI calendarObjectUri) {
            super("Calendar object '%s' is cancelled".formatted(calendarObjectUri));
        }
    }

    @Override
    public Mono<Void> updateEvent(Username username, CalendarUidField eventUid, CalendarEventModifier eventModifier) {
        return davUserProvider.provide(username)
            .flatMap(davUser -> davClient.caldav(davUser.username()).getCalendarObjects(davUser, DavUid.fromCalendarUidField(eventUid))
                .switchIfEmpty(Flux.error(new CalendarEventNotFoundException(username, eventUid)))
                .flatMap(calendarObject -> doUpdateCalendarObject(davUser, calendarObject, eventModifier))
                .takeUntil(UpdateOutcome.UPDATED::equals)
                .reduce(UpdateOutcome::mostRelevant)
                .flatMap(outcome -> outcome.asResult(username, eventUid)));
    }

    private Mono<UpdateOutcome> doUpdateCalendarObject(DavUser davUser, DavCalendarObject calendarObject, CalendarEventModifier eventModifier) {
        // PermissionDenied remains the only reliable delegated-calendar guard, hence the outcome aggregation in updateEvent.
        return davClient.caldav(davUser.username()).updateCalendarObject(calendarObject, cancellationAwareUpdater(eventModifier))
            .thenReturn(UpdateOutcome.UPDATED)
            .onErrorResume(CancelledCalendarObjectException.class, e -> {
                LOGGER.debug("Skipping calendar object '{}': event is cancelled", calendarObject.uri());
                return Mono.just(UpdateOutcome.CANCELLED);
            })
            .onErrorResume(AttendeeNotFoundException.class, e -> {
                LOGGER.debug("Skipping calendar object '{}': the user does not attend this event", calendarObject.uri());
                return Mono.just(UpdateOutcome.NOT_ATTENDEE);
            })
            .onErrorResume(DavClientException.PermissionDenied.class, e -> {
                LOGGER.debug("Skipping calendar object '{}': permission denied, likely a delegated calendar", calendarObject.uri());
                return Mono.just(UpdateOutcome.SKIPPED);
            });
    }

    // Cancellation is checked on every fetched version, ETag retries included: a cancelled event must be left untouched.
    private UnaryOperator<DavCalendarObject> cancellationAwareUpdater(CalendarEventModifier eventModifier) {
        return calendarObject -> {
            if (isCancelled(calendarObject, eventModifier)) {
                throw new CancelledCalendarObjectException(calendarObject.uri());
            }
            return calendarObject.withUpdatePatches(eventModifier);
        };
    }

    // Inspects the VEVENT the modifier patches, or the one a missing occurrence override is copied from (eg a cancelled series)
    private boolean isCancelled(DavCalendarObject calendarObject, CalendarEventModifier eventModifier) {
        return OptionConverters.toJava(eventModifier.targetedVEvent(calendarObject.calendarData()))
            .map(VEvent::getStatus)
            .map(status -> Status.VALUE_CANCELLED.equals(status.getValue()))
            .orElse(false);
    }

}