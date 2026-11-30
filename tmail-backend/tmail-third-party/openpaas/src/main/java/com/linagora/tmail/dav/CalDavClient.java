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

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

import org.apache.http.client.utils.URIBuilder;
import org.apache.james.core.Username;
import org.apache.james.util.ReactorUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Preconditions;
import com.linagora.tmail.dav.cal.CalendarEventsQueryResponse;
import com.linagora.tmail.dav.cal.CalendarListResponse;
import com.linagora.tmail.dav.cal.FreeBusyRequest;
import com.linagora.tmail.dav.cal.FreeBusyResponse;
import com.linagora.tmail.dav.request.GetCalendarByEventIdRequestBody;
import com.linagora.tmail.dav.xml.DavMultistatus;
import com.linagora.tmail.dav.xml.XMLUtil;
import com.linagora.tmail.james.jmap.model.CalendarEventParsed;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import net.fortuna.ical4j.model.Calendar;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.client.HttpClientResponse;
import reactor.util.retry.Retry;

public class CalDavClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(CalDavClient.class);
    private static final String ACCEPT_XML = "application/xml";
    private static final String CONTENT_TYPE_JSON = "application/json";
    private static final String PRINCIPAL_BODY_REQUEST = """
        <d:propfind xmlns:d="DAV:">
          <d:prop>
             <d:current-user-principal />
          </d:prop>
        </d:propfind>""";

    // Every readable calendar listed in the user calendar home: own calendars, accepted delegations (whatever the owner:
    // user, team or resource) and public subscriptions. Calendars the user can not write are skipped upon update.
    private static final String EVENT_LOOKUP_SOURCES = "ownCalendar=true&sharedCalendars=true&teamCalendars=true&resourceCalendars=true&publicSubscriptions=true";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static final int MAX_CALENDAR_OBJECT_UPDATE_RETRIES = 5;
    public static final String CALENDAR_PATH = "/calendars/";

    private static final Duration calendarObjectUpdateRetryBackoff = Optional.ofNullable(System.getProperty("MIN_CALENDAR_OBJECT_UPDATE_RETRY_BACKOFF_IN_MILLS"))
        .map(Long::parseLong)
        .map(Duration::ofMillis)
        .orElse(Duration.ofMillis(100));

    private final HttpClient client;

    CalDavClient(HttpClient client) {
        this.client = client;
    }

    private static Mono<ByteBuf> asByteBuf(String s) {
        return Mono.just(Unpooled.wrappedBuffer(s.getBytes(StandardCharsets.UTF_8)));
    }

    public Mono<Void> updateCalendarObject(URI calendarObjectUri, UnaryOperator<DavCalendarObject> calendarObjectUpdater) {
        return updateCalendarObject(getCalendarObjectByUri(calendarObjectUri), calendarObjectUpdater);
    }

    /**
     * The first attempt reuses the already known calendar object, eg the one answered by a REPORT, when its ETag is known:
     * the If-Match of the PUT then guards against concurrent modifications. On an ETag mismatch, or without known ETag,
     * the latest version is fetched before each attempt.
     */
    public Mono<Void> updateCalendarObject(DavCalendarObject knownCalendarObject, UnaryOperator<DavCalendarObject> calendarObjectUpdater) {
        if (!knownCalendarObject.hasETag()) {
            return updateCalendarObject(knownCalendarObject.uri(), calendarObjectUpdater);
        }
        return Mono.defer(() -> updateCalendarObject(knownThenLatestVersion(knownCalendarObject), calendarObjectUpdater));
    }

    // Emits the known calendar object on the first subscription, then the latest fetched version on each resubscription (retries)
    private Mono<DavCalendarObject> knownThenLatestVersion(DavCalendarObject knownCalendarObject) {
        AtomicBoolean firstAttempt = new AtomicBoolean(true);
        return Mono.defer(() -> {
            if (firstAttempt.getAndSet(false)) {
                return Mono.just(knownCalendarObject);
            }
            return getCalendarObjectByUri(knownCalendarObject.uri());
        });
    }

    private Mono<Void> updateCalendarObject(Mono<DavCalendarObject> calendarObjectSupplier, UnaryOperator<DavCalendarObject> calendarObjectUpdater) {
        return calendarObjectSupplier
            .map(calendarObjectUpdater)
            .flatMap(this::doUpdateCalendarObject)
            .retryWhen(Retry.backoff(MAX_CALENDAR_OBJECT_UPDATE_RETRIES, calendarObjectUpdateRetryBackoff)
                .filter(RetriableDavClientException.class::isInstance)
                .onRetryExhaustedThrow((retryBackoffSpec, retrySignal) ->
                    new DavClientException("Max retries exceeded for calendar update", retrySignal.failure())));
    }

    public Mono<Void> doUpdateCalendarObject(DavCalendarObject updatedCalendarObject) {
        return client.headers(headers -> headers.add(HttpHeaderNames.ACCEPT, ACCEPT_XML)
                .add(HttpHeaderNames.IF_MATCH, updatedCalendarObject.eTag()))
            .request(HttpMethod.PUT)
            .uri(updatedCalendarObject.uri().toString())
            .send(asByteBuf(updatedCalendarObject.calendarData().toString()))
            .responseSingle((response, responseContent) -> handleCalendarObjectUpdateResponse(updatedCalendarObject, response));
    }

    private static Mono<Void> handleCalendarObjectUpdateResponse(DavCalendarObject updatedCalendarObject, HttpClientResponse response) {
        // Statuses are compared by code: the reason phrase sent by the DAV server can differ from the Netty constant one
        if (HttpResponseStatus.NO_CONTENT.equals(response.status())) {
            return ReactorUtils.logAsMono(() -> LOGGER.info("Calendar object '{}' updated successfully.", updatedCalendarObject.uri()));
        } else if (HttpResponseStatus.PRECONDITION_FAILED.equals(response.status())) {
            return Mono.error(new RetriableDavClientException(
                String.format("Precondition failed (ETag mismatch) when updating calendar object '%s'. Retry may be needed.", updatedCalendarObject.uri())));
        } else if (HttpResponseStatus.FORBIDDEN.equals(response.status())) {
            return Mono.error(new DavClientException.PermissionDenied(
                String.format("Permission denied (403) when updating calendar object '%s'", updatedCalendarObject.uri())));
        } else {
            return Mono.error(new DavClientException(
                String.format("Unexpected status code: %d when updating calendar object '%s'", response.status().code(), updatedCalendarObject.uri())));
        }
    }

    public Mono<Void> grantCalendarDelegation(DavUser calendarOwner, Username delegatedTo) {
        String uri = CALENDAR_PATH + calendarOwner.userId().value() + "/" + calendarOwner.userId().value() + ".json";
        String payload = """
            {
              "share": {
                "set": [
                  {
                    "dav:href": "mailto:%s",
                    "dav:read": true
                  }
                ],
                "remove": []
              }
            }
            """.formatted(delegatedTo.asString());

        return client.headers(headers -> headers
                .add(HttpHeaderNames.CONTENT_TYPE, "application/json;charset=UTF-8")
                .add(HttpHeaderNames.ACCEPT, "application/json, text/plain, */*"))
            .request(HttpMethod.POST)
            .uri(uri)
            .send(asByteBuf(payload))
            .responseSingle((response, responseContent) -> {
                if (response.status().code() == 200) {
                    return Mono.empty();
                }
                return DavClientHelper.unexpectedStatus(response, responseContent, "granting calendar delegation to '%s'".formatted(delegatedTo.asString()));
            });
    }

    public Mono<Void> createCalendarCollection(URI uri) {
        String mkcalendarBody = """
            <?xml version="1.0" encoding="utf-8" ?>
            <C:mkcalendar xmlns:D="DAV:" xmlns:C="urn:ietf:params:xml:ns:caldav">
              <D:set>
                <D:prop>
                  <D:displayname>Secondary Calendar</D:displayname>
                </D:prop>
              </D:set>
            </C:mkcalendar>
            """;

        return client.headers(headers -> headers
                .add(HttpHeaderNames.CONTENT_TYPE, "application/xml"))
            .request(HttpMethod.valueOf("MKCALENDAR"))
            .uri(uri.toString())
            .send(asByteBuf(mkcalendarBody))
            .responseSingle((response, responseContent) -> {
                if (response.status().code() == 201) {
                    return ReactorUtils.logAsMono(() -> LOGGER.info("Calendar collection '{}' created successfully.", uri));
                }
                return DavClientHelper.unexpectedStatus(response, responseContent, "creating calendar collection '%s'".formatted(uri));
            });
    }

    public Mono<Void> createCalendar(URI uri, Calendar calendarData) {
        return client.headers(headers -> headers.add(HttpHeaderNames.CONTENT_TYPE, "text/plain"))
            .request(HttpMethod.PUT)
            .uri(uri.toString())
            .send(asByteBuf(calendarData.toString()))
            .responseSingle((response, responseContent) -> {
                if (response.status().code() == 201) {
                    return ReactorUtils.logAsMono(() -> LOGGER.info("Calendar object '{}' created successfully.", uri));
                }
                return DavClientHelper.unexpectedStatus(response, responseContent, "creating calendar object '%s'".formatted(uri));
            });
    }

    public Mono<Void> deleteCalendar(URI uri) {
        return client.headers(headers -> headers.add(HttpHeaderNames.CONTENT_TYPE, "text/plain"))
            .request(HttpMethod.DELETE)
            .uri(uri.toString())
            .responseSingle((response, responseContent) -> {
                if (response.status().code() == 204) {
                    return ReactorUtils.logAsMono(() -> LOGGER.info("Calendar object '{}' has been deleted successfully.", uri));
                }
                return DavClientHelper.unexpectedStatus(response, responseContent, "deleting calendar object '%s'".formatted(uri));
            });
    }

    public Mono<Void> sendITIPRequest(URI uri, byte[] json) {
        return client.headers(headers -> headers.add(HttpHeaderNames.CONTENT_TYPE, "application/json"))
            .request(HttpMethod.valueOf("ITIP"))
            .uri(uri.toString())
            .send(Mono.just(Unpooled.wrappedBuffer(json)))
            .responseSingle((response, responseContent) -> {
                if (response.status().code() == 204) {
                    return ReactorUtils.logAsMono(() -> LOGGER.info("Send itip request for '{}' successfully.", uri));
                }
                return DavClientHelper.unexpectedStatus(response, responseContent, "sending itip request for '%s'".formatted(uri));
            });
    }

    public Mono<DavCalendarObject> getCalendarObjectByUri(URI uri) {
        return client.request(HttpMethod.GET)
            .uri(uri.toString())
            .responseSingle((response, responseContent) -> {
                if (HttpResponseStatus.OK.equals(response.status())) {
                    return responseContent.asInputStream()
                        .map(CalendarEventParsed::parseICal4jCalendar)
                        .map(calendar -> new DavCalendarObject(uri, calendar, response.responseHeaders().get("ETag")));
                }
                return Mono.error(new DavClientException(
                    String.format("Unexpected status code: %d when fetching calendar object '%s'", response.status().code(), uri)));
            });
    }

    public Mono<DavCalendarObject> getCalendarObject(DavUser user, DavUid eventUid) {
        return getCalendarObjects(user, eventUid).next();
    }

    /**
     * Looks the event up with the esn-sabre calendar home event query, an exact UID match served by the MongoDB UID index,
     * then fetches each matching calendar object to get its full iCalendar data and its ETag.
     */
    public Flux<DavCalendarObject> getCalendarObjects(DavUser user, DavUid eventUid) {
        Preconditions.checkNotNull(user, "Dav user should not be null");

        return findCalendarObjectHrefs(user, eventUid)
            .concatMap(calendarObjectUri -> getCalendarObjectByUri(calendarObjectUri)
                .filter(calendarObject -> calendarObject.hasVEventWithUid(eventUid))
                .onErrorResume(e -> {
                    LOGGER.debug("Skipping calendar object '{}' while looking for VEvent '{}'", calendarObjectUri, eventUid.value(), e);
                    return Mono.empty();
                }));
    }

    /**
     * Sends a UID-filtered REPORT and returns the deserialized DAV response.
     */
    public Mono<DavMultistatus> queryCalendarByUid(URI calendarURI, DavUid eventUid) {
        return client.headers(headers -> headers.set(HttpHeaderNames.ACCEPT, ACCEPT_XML)
                .set("Depth", "1"))
            .request(HttpMethod.valueOf("REPORT"))
            .uri(calendarURI.getRawPath())
            .send(Mono.just(new GetCalendarByEventIdRequestBody(eventUid).asByteBuf()))
            .responseSingle((response, content) -> {
                if (HttpResponseStatus.MULTI_STATUS.equals(response.status())) {
                    return content.asString(StandardCharsets.UTF_8)
                        .switchIfEmpty(Mono.error(new DavClientException("Empty calendar REPORT response")))
                        .map(body -> XMLUtil.parse(body, DavMultistatus.class));
                }
                return DavClientHelper.unexpectedStatus(response, content,
                    "looking for event '%s' in calendar '%s'".formatted(eventUid.value(), calendarURI));
            });
    }

    /**
     * Lists owned calendars through Sabre's JSON API, which filters out subscriptions and shared instances.
     */
    public Mono<CalendarListResponse> findUserOwnedCalendars(DavUser user) {
        String uri = new URIBuilder()
            .setPath(CALENDAR_PATH + user.userId().value())
            .addParameter("personal", "true")
            .toString();
        return client.headers(headers -> headers.set(HttpHeaderNames.ACCEPT, CONTENT_TYPE_JSON))
            .get()
            .uri(uri)
            .responseSingle((response, content) -> {
                if (HttpResponseStatus.OK.equals(response.status())) {
                    return content.asByteArray()
                        .switchIfEmpty(Mono.error(new DavClientException("Empty owned calendar list response")))
                        .map(CalendarListResponse::parse);
                }
                return DavClientHelper.unexpectedStatus(response, content,
                    "finding owned calendars for user '%s'".formatted(user.userId().value()));
            });
    }

    private Flux<URI> findCalendarObjectHrefs(DavUser user, DavUid eventUid) {
        return client.headers(headers -> headers.add(HttpHeaderNames.CONTENT_TYPE, CONTENT_TYPE_JSON)
                .add(HttpHeaderNames.ACCEPT, CONTENT_TYPE_JSON))
            .request(HttpMethod.POST)
            .uri(CALENDAR_PATH + user.userId().value() + "/events?" + EVENT_LOOKUP_SOURCES)
            .send(asByteBuf(uidFilter(eventUid)))
            .responseSingle((response, responseContent) -> {
                if (HttpResponseStatus.OK.equals(response.status())) {
                    return responseContent.asByteArray()
                        .map(CalendarEventsQueryResponse::deserialize)
                        .map(CalendarEventsQueryResponse::calendarObjectHrefs);
                }
                return DavClientHelper.unexpectedStatus(response, responseContent,
                    "querying calendar objects of user '%s' holding VEvent '%s'".formatted(user.userId().value(), eventUid.value()));
            })
            .flatMapMany(Flux::fromIterable);
    }

    private static String uidFilter(DavUid eventUid) {
        return OBJECT_MAPPER.createObjectNode()
            .put("uid", eventUid.value())
            .toString();
    }

    public Mono<FreeBusyResponse> freeBusyQuery(DavUser user, FreeBusyRequest request) {
        return client.headers(headers -> headers.add(HttpHeaderNames.ACCEPT, CONTENT_TYPE_JSON))
            .request(HttpMethod.POST)
            .uri(CALENDAR_PATH + "freebusy")
            .send(Mono.just(Unpooled.wrappedBuffer(request.serializeAsBytes())))
            .responseSingle((response, byteBufMono) -> {
                if (HttpResponseStatus.OK.equals(response.status())) {
                    return byteBufMono.asByteArray()
                        .flatMap(bytes -> Mono.justOrEmpty(FreeBusyResponse.deserializeIfPresent(bytes)));
                }
                return DavClientHelper.unexpectedStatus(response, byteBufMono, "querying freebusy for user '%s'".formatted(user.userId().value()));
            });
    }

    public Mono<Void> getPrincipal() {
        return client.headers(headers -> headers.add(HttpHeaderNames.ACCEPT, ACCEPT_XML)
                .add("Depth", "0"))
            .request(HttpMethod.valueOf("PROPFIND"))
            .uri("/")
            .send(asByteBuf(PRINCIPAL_BODY_REQUEST))
            .responseSingle((response, byteBufMono) -> {
                if (HttpResponseStatus.MULTI_STATUS.equals(response.status())) {
                    return ReactorUtils.logAsMono(() -> LOGGER.info("User has been auto-provisioned successfully via principal endpoint."));
                } else {
                    return Mono.error(new DavClientException(
                        String.format("Unexpected status code: %d when finding principal", response.status().code())));
                }
            });
    }
}
