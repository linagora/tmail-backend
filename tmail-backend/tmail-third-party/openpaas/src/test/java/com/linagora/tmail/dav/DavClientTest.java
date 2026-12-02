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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.badRequest;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.noContent;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.linagora.tmail.dav.CalDavClient.MAX_CALENDAR_OBJECT_UPDATE_RETRIES;
import static com.linagora.tmail.dav.DavServerExtension.ALICE;
import static com.linagora.tmail.dav.DavServerExtension.ALICE_CALENDAR_1;
import static com.linagora.tmail.dav.DavServerExtension.ALICE_CALENDAR_OBJECT_1;
import static com.linagora.tmail.dav.DavServerExtension.ALICE_CALENDAR_OBJECT_2;
import static com.linagora.tmail.dav.DavServerExtension.ALICE_DAV_USER;
import static com.linagora.tmail.dav.DavServerExtension.ALICE_ID;
import static com.linagora.tmail.dav.DavServerExtension.ALICE_VEVENT_1;
import static com.linagora.tmail.dav.DavServerExtension.calendarEventsQueryResponse;
import static com.linagora.tmail.dav.DavServerExtension.contactsLookupResponse;
import static com.linagora.tmail.dav.DavServerExtension.createDelegatedBasicAuthenticationToken;
import static com.linagora.tmail.dav.DavServerExtension.itip;
import static com.linagora.tmail.dav.DavServerExtension.report;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatCode;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

import javax.net.ssl.SSLException;

import org.apache.http.HttpStatus;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.util.ClassLoaderUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Body;
import com.linagora.tmail.dav.cal.FreeBusyRequest;
import com.linagora.tmail.dav.cal.FreeBusyResponse;
import com.linagora.tmail.dav.request.CardDavCreationObjectRequest;
import com.linagora.tmail.dav.request.GetCalendarByEventIdRequestBody;
import com.linagora.tmail.james.jmap.model.CalendarEventParsed;

import ezvcard.parameter.EmailType;

class DavClientTest {
    private static final Username OPENPAAS_USER_NAME = Username.of("openpaasUserName1");
    private static final OpenPaaSUserId OPENPAAS_USER_ID = new OpenPaaSUserId("openpaasUserId1");
    private static final DavUser OPEN_PAAS_DAV_USER = new DavUser(OPENPAAS_USER_ID, OPENPAAS_USER_NAME);
    private static final String OTHER_CALENDAR_OBJECT = "/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/other.ics";
    private static final UnaryOperator<DavCalendarObject> DUMMY_CALENDAR_OBJECT_UPDATER = calendarObject -> calendarObject;
    private static final byte[] ITIP_PAYLOAD = "{\"ical\": \"BEGIN:VCALENDAR\\nEND:VCALENDAR\"}".getBytes(StandardCharsets.UTF_8);
    private static final String SABRE_ERROR_BODY = """
        <?xml version="1.0" encoding="utf-8"?>
        <d:error xmlns:d="DAV:" xmlns:s="http://sabredav.org/ns">
          <s:exception>Sabre\\VObject\\ITip\\ITipException</s:exception>
          <s:message>The supplied message must have a valid METHOD property</s:message>
        </d:error>""";

    @RegisterExtension
    static DavServerExtension davServerExtension = new DavServerExtension();

    private DavClient client;

    @BeforeEach
    void setup() throws SSLException {
        System.setProperty("MIN_CALENDAR_OBJECT_UPDATE_RETRY_BACKOFF_IN_MILLS", "10");
        client = new DavClient(davServerExtension.getDavConfiguration());
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("MIN_CALENDAR_OBJECT_UPDATE_RETRY_BACKOFF_IN_MILLS");
    }

    @Test
    void existsCollectedContactShouldReturnTrueWhenHTTPResponseIs200() {
        DavUid collectedContactUid = new DavUid(UUID.randomUUID().toString());
        davServerExtension.setCollectedContactExists(OPENPAAS_USER_NAME, OPENPAAS_USER_ID, collectedContactUid, true);
        assertThat(client.carddav(OPENPAAS_USER_NAME).existsCollectedContact(OPENPAAS_USER_ID, collectedContactUid).block())
            .isTrue();
    }

    @Test
    void davClientShouldSendDistinctUserAgentHeader() {
        DavUid collectedContactUid = new DavUid(UUID.randomUUID().toString());
        davServerExtension.setCollectedContactExists(OPENPAAS_USER_NAME, OPENPAAS_USER_ID, collectedContactUid, true);

        assertThat(client.carddav(OPENPAAS_USER_NAME).existsCollectedContact(OPENPAAS_USER_ID, collectedContactUid).block())
            .isTrue();

        davServerExtension.verify(
            getRequestedFor(urlEqualTo("/addressbooks/%s/collected/%s.vcf".formatted(OPENPAAS_USER_ID.value(), collectedContactUid.value())))
                .withHeader("User-Agent", matching("tmail-openpaas ReactorNetty.*")));
    }

    @Test
    void existsCollectedContactShouldReturnFalseWhenHTTPResponseIs404() {
        DavUid collectedContactUid = new DavUid(UUID.randomUUID().toString());
        davServerExtension.setCollectedContactExists(OPENPAAS_USER_NAME, OPENPAAS_USER_ID, collectedContactUid, false);
        assertThat(client.carddav(OPENPAAS_USER_NAME).existsCollectedContact(OPENPAAS_USER_ID, collectedContactUid).block())
            .isFalse();
    }

    @Test
    void existsCollectedContactShouldReturnFalseWhenHTTPResponseIs500() {
        DavUid collectedContactUid = new DavUid(UUID.randomUUID().toString());
        davServerExtension.stubFor(
            get("/addressbooks/%s/collected/%s.vcf".formatted(OPENPAAS_USER_ID.value(), collectedContactUid.value()))
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(OPENPAAS_USER_NAME.asString())))
                .willReturn(serverError()));

        assertThatThrownBy(() -> client.carddav(OPENPAAS_USER_NAME).existsCollectedContact(OPENPAAS_USER_ID, collectedContactUid).block())
            .isInstanceOf(DavClientException.class);
    }

    @Test
    void createCollectedContactShouldNotThrowWhenHTTPResponseIs201() throws Exception {
        DavUid collectedContactUid = new DavUid(UUID.randomUUID().toString());
        davServerExtension.setCreateCollectedContact(OPENPAAS_USER_NAME, OPENPAAS_USER_ID, collectedContactUid);

        CardDavCreationObjectRequest request = new CardDavCreationObjectRequest(
            "4.0",
            collectedContactUid,
            Optional.of("An Bach4"),
            Optional.of(List.of("An", "Bach4")),
            new CardDavCreationObjectRequest.Email(
                List.of(EmailType.HOME),
                new MailAddress("anbach4@lina.com")));

        assertThatCode(() -> client.carddav(OPENPAAS_USER_NAME).createCollectedContact(OPENPAAS_USER_ID, request).block())
            .doesNotThrowAnyException();
    }

    @Test
    void existsCollectedContactShouldExposeSabreResponseWhenHTTPResponseIs500() {
        DavUid collectedContactUid = new DavUid(UUID.randomUUID().toString());
        davServerExtension.stubFor(
            get("/addressbooks/%s/collected/%s.vcf".formatted(OPENPAAS_USER_ID.value(), collectedContactUid.value()))
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(OPENPAAS_USER_NAME.asString())))
                .willReturn(serverError().withBody(SABRE_ERROR_BODY)));

        assertThatThrownBy(() -> client.carddav(OPENPAAS_USER_NAME).existsCollectedContact(OPENPAAS_USER_ID, collectedContactUid).block())
            .isInstanceOfSatisfying(DavClientException.class,
                exception -> assertThat(exception.sabreResponse()).contains(SABRE_ERROR_BODY));
    }

    @Test
    void isKnownContactShouldReturnTrueWhenTheContactsLookupHoldsTheAddress() throws Exception {
        stubContactsLookup("paul@external.test", okJson(contactsLookupResponse(OPENPAAS_USER_ID, "paul.work@external.test", "mailto:PAUL@external.test")));

        assertThat(client.carddav(OPENPAAS_USER_NAME).isKnownContact(OPENPAAS_USER_ID, collectedContactRequest("paul@external.test")).block())
            .isTrue();
    }

    @Test
    void isKnownContactShouldReturnFalseWhenTheContactsLookupHoldsOnlyOtherAddresses() throws Exception {
        // An esn-sabre without the email lookup ignores the parameter and lists some contacts
        stubContactsLookup("paul@external.test", okJson(contactsLookupResponse(OPENPAAS_USER_ID, "xpaul@external.test")));

        assertThat(client.carddav(OPENPAAS_USER_NAME).isKnownContact(OPENPAAS_USER_ID, collectedContactRequest("paul@external.test")).block())
            .isFalse();
    }

    @Test
    void isKnownContactShouldReturnFalseWhenTheContactsLookupFails() throws Exception {
        stubContactsLookup("paul@external.test", serverError().withBody(SABRE_ERROR_BODY));

        assertThat(client.carddav(OPENPAAS_USER_NAME).isKnownContact(OPENPAAS_USER_ID, collectedContactRequest("paul@external.test")).block())
            .isFalse();
    }

    private void stubContactsLookup(String email, ResponseDefinitionBuilder response) throws Exception {
        davServerExtension.stubFor(davServerExtension.contactsLookup(OPENPAAS_USER_NAME, OPENPAAS_USER_ID, new MailAddress(email))
            .willReturn(response));
    }

    private static CardDavCreationObjectRequest collectedContactRequest(String email) throws Exception {
        return new CardDavCreationObjectRequest(
            "4.0",
            new DavUid(UUID.randomUUID().toString()),
            Optional.of("Paul"),
            Optional.of(List.of("Paul")),
            new CardDavCreationObjectRequest.Email(List.of(EmailType.HOME), new MailAddress(email)));
    }

    @Test
    void createCollectedContactShouldExposeSabreResponseWhenHTTPResponseIs400() throws Exception {
        DavUid collectedContactUid = new DavUid(UUID.randomUUID().toString());
        davServerExtension.stubFor(
            put("/addressbooks/%s/collected/%s.vcf".formatted(OPENPAAS_USER_ID.value(), collectedContactUid.value()))
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(OPENPAAS_USER_NAME.asString())))
                .willReturn(badRequest().withBody(SABRE_ERROR_BODY)));

        CardDavCreationObjectRequest request = new CardDavCreationObjectRequest(
            "4.0",
            collectedContactUid,
            Optional.of("An Bach4"),
            Optional.of(List.of("An", "Bach4")),
            new CardDavCreationObjectRequest.Email(
                List.of(EmailType.HOME),
                new MailAddress("anbach4@lina.com")));

        assertThatThrownBy(() -> client.carddav(OPENPAAS_USER_NAME).createCollectedContact(OPENPAAS_USER_ID, request).block())
            .isInstanceOfSatisfying(DavClientException.class,
                exception -> assertThat(exception.sabreResponse()).contains(SABRE_ERROR_BODY));
    }

    @Test
    void createCollectedContactShouldThrowWhenHTTPResponseIs404() throws Exception {
        DavUid collectedContactUid = new DavUid(UUID.randomUUID().toString());

        davServerExtension.stubFor(
            put("/addressbooks/user1/collected/%s.vcf".formatted(collectedContactUid.value()))
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(OPENPAAS_USER_NAME.asString())))
                .willReturn(notFound()));

        CardDavCreationObjectRequest request = new CardDavCreationObjectRequest(
            "4.0",
            collectedContactUid,
            Optional.of("An Bach4"),
            Optional.of(List.of("An", "Bach4")),
            new CardDavCreationObjectRequest.Email(
                List.of(EmailType.HOME),
                new MailAddress("anbach4@lina.com")));

        assertThatThrownBy(() -> client.carddav(OPENPAAS_USER_NAME).createCollectedContact(OPENPAAS_USER_ID, request).block())
            .isInstanceOf(DavClientException.class);
    }

    @Test
    void getCalendarObjectContainingVEventShouldSucceed() {
        assertThat(client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).map(DavCalendarObject::calendarData).block())
            .isEqualTo(CalendarEventParsed.parseICal4jCalendar(
                ClassLoaderUtils.getSystemResourceAsSharedStream("VCALENDAR1.ics")));
    }

    @Test
    void getCalendarObjectShouldExposeTheHrefAndETagOfTheMatchingCalendarObject() {
        DavCalendarObject found = client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).block();

        assertThat(found.uri()).isEqualTo(URI.create(ALICE_CALENDAR_OBJECT_1));
        assertThat(found.eTag()).isEqualTo("123");
    }

    @Test
    void getCalendarObjectShouldReturnEmptyWhenNoCalendarObjectHoldsTheVEvent() {
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1, okJson(calendarEventsQueryResponse(ALICE_ID)));

        assertThat(client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).blockOptional())
            .isEmpty();
    }

    @Test
    void getCalendarObjectsShouldReturnEveryMatchingCalendarObject() {
        stubCalendarObject(OTHER_CALENDAR_OBJECT, ok().withBody(ClassLoaderUtils.getSystemResourceAsByteArray("VCALENDAR1.ics")));
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1,
            okJson(calendarEventsQueryResponse(ALICE_ID, ALICE_CALENDAR_OBJECT_1, OTHER_CALENDAR_OBJECT)));

        assertThat(client.caldav(ALICE_DAV_USER.username()).getCalendarObjects(ALICE_DAV_USER, ALICE_VEVENT_1).map(DavCalendarObject::uri).collectList().block())
            .containsExactly(URI.create(ALICE_CALENDAR_OBJECT_1), URI.create(OTHER_CALENDAR_OBJECT));
    }

    @Test
    void getCalendarObjectsShouldOnlyReturnCalendarObjectsHoldingTheExactUid() {
        String caseVariant = "/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/case-variant.ics";
        String substringVariant = "/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/substring-variant.ics";
        stubCalendarObject(caseVariant, ok(vCalendar1WithUid(ALICE_VEVENT_1.value().toUpperCase(Locale.US))));
        stubCalendarObject(substringVariant, ok(vCalendar1WithUid("prefix-" + ALICE_VEVENT_1.value() + "-suffix")));
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1,
            okJson(calendarEventsQueryResponse(ALICE_ID, caseVariant, substringVariant, ALICE_CALENDAR_OBJECT_1)));

        assertThat(client.caldav(ALICE_DAV_USER.username()).getCalendarObjects(ALICE_DAV_USER, ALICE_VEVENT_1).map(DavCalendarObject::uri).collectList().block())
            .containsExactly(URI.create(ALICE_CALENDAR_OBJECT_1));
    }

    @Test
    void getCalendarObjectShouldFetchCalendarObjectsWhoseNameHoldsASpace() {
        String encodedHref = "/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/my%20event.ics";
        stubCalendarObject(encodedHref, ok().withBody(ClassLoaderUtils.getSystemResourceAsByteArray("VCALENDAR1.ics")));
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1,
            okJson(calendarEventsQueryResponse(ALICE_ID, "/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/my event.ics")));

        assertThat(client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).map(DavCalendarObject::uri).block())
            .isEqualTo(URI.create(encodedHref));
    }

    @Test
    void getCalendarObjectShouldSkipCalendarObjectsThatCannotBeFetched() {
        stubCalendarObject(OTHER_CALENDAR_OBJECT, notFound());
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1,
            okJson(calendarEventsQueryResponse(ALICE_ID, OTHER_CALENDAR_OBJECT, ALICE_CALENDAR_OBJECT_1)));

        assertThat(client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).map(DavCalendarObject::uri).block())
            .isEqualTo(URI.create(ALICE_CALENDAR_OBJECT_1));
    }

    @Test
    void getCalendarObjectShouldSkipUnparsableCalendarObjects() {
        stubCalendarObject(OTHER_CALENDAR_OBJECT, ok("not an iCalendar"));
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1,
            okJson(calendarEventsQueryResponse(ALICE_ID, OTHER_CALENDAR_OBJECT, ALICE_CALENDAR_OBJECT_1)));

        assertThat(client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).map(DavCalendarObject::uri).block())
            .isEqualTo(URI.create(ALICE_CALENDAR_OBJECT_1));
    }

    @Test
    void getCalendarObjectShouldNotFetchFurtherCalendarObjectsOnceOneMatches() {
        stubCalendarObject(OTHER_CALENDAR_OBJECT, ok().withBody(ClassLoaderUtils.getSystemResourceAsByteArray("VCALENDAR1.ics")));
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1,
            okJson(calendarEventsQueryResponse(ALICE_ID, ALICE_CALENDAR_OBJECT_1, OTHER_CALENDAR_OBJECT)));

        client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).block();

        davServerExtension.verify(0, getRequestedFor(urlEqualTo(OTHER_CALENDAR_OBJECT)));
    }

    @Test
    void getCalendarObjectShouldFailWhenTheCalendarEventsQueryFails() {
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1, serverError().withBody(SABRE_ERROR_BODY));

        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).block())
            .isInstanceOfSatisfying(DavClientException.class,
                exception -> assertThat(exception.sabreResponse()).contains(SABRE_ERROR_BODY));
    }

    @Test
    void getCalendarObjectShouldFailWhenTheCalendarEventsQueryResponseIsMalformed() {
        davServerExtension.stubCalendarEventsQuery(ALICE_DAV_USER, ALICE_VEVENT_1, okJson("{}"));

        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).getCalendarObject(ALICE_DAV_USER, ALICE_VEVENT_1).block())
            .isInstanceOf(DavClientException.class);
    }

    private static String vCalendar1WithUid(String uid) {
        return new String(ClassLoaderUtils.getSystemResourceAsByteArray("VCALENDAR1.ics"), StandardCharsets.UTF_8)
            .replace("UID:" + ALICE_VEVENT_1.value(), "UID:" + uid);
    }

    private void stubCalendarObject(String href, ResponseDefinitionBuilder response) {
        davServerExtension.stubFor(
            get(href)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .willReturn(response.withHeader("ETag", "456")));
    }

    @Test
    void updateCalendarObjectShouldSucceed() {
        assertThatCode(() -> client.caldav(ALICE_DAV_USER.username()).updateCalendarObject(URI.create(ALICE_CALENDAR_OBJECT_1), DUMMY_CALENDAR_OBJECT_UPDATER).block())
            .doesNotThrowAnyException();
    }

    @Test
    void updateCalendarObjectShouldFailsWhenHTTPStatusNot204() {
        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).updateCalendarObject(URI.create(ALICE_CALENDAR_OBJECT_2), DUMMY_CALENDAR_OBJECT_UPDATER).block())
            .isInstanceOf(DavClientException.class);
    }

    @Test
    void updateCalendarObjectShouldRetryOnPreconditionFailedResponse412() {
        davServerExtension.stubFor(
            put(ALICE_CALENDAR_OBJECT_1)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .withHeader("Accept", equalTo("application/xml"))
                .willReturn(aResponse().withStatus(HttpStatus.SC_PRECONDITION_FAILED)));

        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).updateCalendarObject(URI.create(ALICE_CALENDAR_OBJECT_1), DUMMY_CALENDAR_OBJECT_UPDATER).block())
            .isInstanceOf(DavClientException.class);

        davServerExtension.verify(MAX_CALENDAR_OBJECT_UPDATE_RETRIES + 1,
            putRequestedFor(
                urlEqualTo(ALICE_CALENDAR_OBJECT_1))
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .withHeader("Accept", equalTo("application/xml")));
    }

    private static DavCalendarObject knownCalendarObject(String eTag) {
        return new DavCalendarObject(URI.create(ALICE_CALENDAR_OBJECT_1),
            CalendarEventParsed.parseICal4jCalendar(ClassLoaderUtils.getSystemResourceAsSharedStream("VCALENDAR1.ics")),
            eTag);
    }

    @Test
    void updateKnownCalendarObjectShouldNotFetchItAgain() {
        client.caldav(ALICE_DAV_USER.username()).updateCalendarObject(knownCalendarObject("\"known\""), DUMMY_CALENDAR_OBJECT_UPDATER).block();

        davServerExtension.verify(0, getRequestedFor(urlEqualTo(ALICE_CALENDAR_OBJECT_1)));
        davServerExtension.verify(1, putRequestedFor(urlEqualTo(ALICE_CALENDAR_OBJECT_1))
            .withHeader("If-Match", equalTo("\"known\"")));
    }

    @Test
    void updateKnownCalendarObjectShouldFetchLatestVersionOnPreconditionFailed() {
        davServerExtension.stubFor(
            put(ALICE_CALENDAR_OBJECT_1)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .withHeader("Accept", equalTo("application/xml"))
                .withHeader("If-Match", equalTo("\"stale\""))
                .willReturn(aResponse().withStatus(HttpStatus.SC_PRECONDITION_FAILED)));

        assertThatCode(() -> client.caldav(ALICE_DAV_USER.username()).updateCalendarObject(knownCalendarObject("\"stale\""), DUMMY_CALENDAR_OBJECT_UPDATER).block())
            .doesNotThrowAnyException();

        davServerExtension.verify(1, getRequestedFor(urlEqualTo(ALICE_CALENDAR_OBJECT_1)));
        davServerExtension.verify(1, putRequestedFor(urlEqualTo(ALICE_CALENDAR_OBJECT_1))
            .withHeader("If-Match", equalTo("123")));
    }

    @Test
    void updateKnownCalendarObjectShouldBoundRetriesOnPreconditionFailed() {
        davServerExtension.stubFor(
            put(ALICE_CALENDAR_OBJECT_1)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .withHeader("Accept", equalTo("application/xml"))
                .willReturn(aResponse().withStatus(HttpStatus.SC_PRECONDITION_FAILED)));

        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).updateCalendarObject(knownCalendarObject("\"known\""), DUMMY_CALENDAR_OBJECT_UPDATER).block())
            .isInstanceOf(DavClientException.class);

        davServerExtension.verify(MAX_CALENDAR_OBJECT_UPDATE_RETRIES, getRequestedFor(urlEqualTo(ALICE_CALENDAR_OBJECT_1)));
        davServerExtension.verify(MAX_CALENDAR_OBJECT_UPDATE_RETRIES + 1, putRequestedFor(urlEqualTo(ALICE_CALENDAR_OBJECT_1)));
    }

    @Test
    void updateKnownCalendarObjectShouldFetchItWhenItsETagIsUnknown() {
        client.caldav(ALICE_DAV_USER.username()).updateCalendarObject(knownCalendarObject("ETag_NOT_FOUND"), DUMMY_CALENDAR_OBJECT_UPDATER).block();

        davServerExtension.verify(1, getRequestedFor(urlEqualTo(ALICE_CALENDAR_OBJECT_1)));
        davServerExtension.verify(1, putRequestedFor(urlEqualTo(ALICE_CALENDAR_OBJECT_1))
            .withHeader("If-Match", equalTo("123")));
    }

    @Test
    void sendITIPRequestShouldSucceedWhenHTTPResponseIs204() {
        davServerExtension.stubFor(
            itip("/calendars/" + ALICE_ID)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .willReturn(noContent()));

        assertThatCode(() -> client.caldav(Username.of(ALICE)).sendITIPRequest(URI.create("/calendars/" + ALICE_ID), ITIP_PAYLOAD).block())
            .doesNotThrowAnyException();
    }

    @Test
    void sendITIPRequestShouldExposeSabreResponseWhenHTTPResponseIs400() {
        davServerExtension.stubFor(
            itip("/calendars/" + ALICE_ID)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .willReturn(badRequest().withBody(SABRE_ERROR_BODY)));

        assertThatThrownBy(() -> client.caldav(Username.of(ALICE)).sendITIPRequest(URI.create("/calendars/" + ALICE_ID), ITIP_PAYLOAD).block())
            .isInstanceOfSatisfying(DavClientException.class, exception -> {
                assertThat(exception.sabreResponse()).contains(SABRE_ERROR_BODY);
                assertThat(exception.getMessage()).contains("Unexpected status code: 400 when sending itip request for '/calendars/ALICE_ID'");
            });
    }

    @Test
    void sendITIPRequestShouldExposeEmptySabreResponseWhenHTTPResponseHasNoBody() {
        davServerExtension.stubFor(
            itip("/calendars/" + ALICE_ID)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .willReturn(badRequest()));

        assertThatThrownBy(() -> client.caldav(Username.of(ALICE)).sendITIPRequest(URI.create("/calendars/" + ALICE_ID), ITIP_PAYLOAD).block())
            .isInstanceOfSatisfying(DavClientException.class,
                exception -> assertThat(exception.sabreResponse()).contains(""));
    }

    @Test
    void sendITIPRequestShouldTruncateSabreResponseToMaxChars() {
        String longBody = "a".repeat(2 * DavClientException.SABRE_RESPONSE_MAX_CHARS);
        davServerExtension.stubFor(
            itip("/calendars/" + ALICE_ID)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .willReturn(badRequest().withBody(longBody)));

        assertThatThrownBy(() -> client.caldav(Username.of(ALICE)).sendITIPRequest(URI.create("/calendars/" + ALICE_ID), ITIP_PAYLOAD).block())
            .isInstanceOfSatisfying(DavClientException.class, exception -> {
                assertThat(exception.sabreResponse()).contains("a".repeat(DavClientException.SABRE_RESPONSE_MAX_CHARS));
                assertThat(exception.getMessage()).doesNotContain("a".repeat(DavClientException.SABRE_RESPONSE_MAX_CHARS + 1));
            });
    }

    @Test
    void sendITIPRequestShouldTruncateSabreResponseByCharacterRatherThanByte() {
        // Each emoji is 4 UTF-8 bytes and a UTF-16 surrogate pair; the leading ASCII char shifts the emojis so that
        // a byte-based cut at 1024 would land in the middle of one, yielding an invalid code point
        String multiByteBody = "a" + "😀".repeat(2 * DavClientException.SABRE_RESPONSE_MAX_CHARS);
        davServerExtension.stubFor(
            itip("/calendars/" + ALICE_ID)
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .willReturn(badRequest().withBody(multiByteBody)));

        assertThatThrownBy(() -> client.caldav(Username.of(ALICE)).sendITIPRequest(URI.create("/calendars/" + ALICE_ID), ITIP_PAYLOAD).block())
            .isInstanceOfSatisfying(DavClientException.class,
                exception -> assertThat(exception.sabreResponse()).contains("a" + "😀".repeat(DavClientException.SABRE_RESPONSE_MAX_CHARS - 1)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"event-1234", "réunion-会議-📅"})
    void queryCalendarByUidShouldDeserializeTheReport(String eventUid) {
        DavUid uid = new DavUid(eventUid);
        stubUidReport(uid, calendarObjectResponse("event.ics", uid.value()));

        var response = client.caldav(ALICE_DAV_USER.username()).queryCalendarByUid(
            URI.create("/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/"), uid).block();

        assertThat(response.getResponses()).hasSize(1);
        assertThat(response.getResponses().getFirst().getHrefValue())
            .contains("/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/event.ics");
    }

    @ParameterizedTest
    @ValueSource(strings = {"team-event-1234", "EVENT-1234"})
    void queryCalendarByUidShouldPreserveOtherReturnedUids(String otherUid) {
        DavUid uid = new DavUid("event-1234");
        stubUidReport(uid, calendarObjectResponse("event.ics", otherUid));

        var response = client.caldav(ALICE_DAV_USER.username()).queryCalendarByUid(
            URI.create("/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/"), uid).block();

        assertThat(response.getResponses().getFirst().getProp().orElseThrow().getCalendarData().orElseThrow().getValue())
            .contains("UID:" + otherUid);
    }

    @Test
    void queryCalendarByUidShouldPreserveTheEncodedCalendarPath() {
        URI calendar = URI.create("/calendars/" + ALICE_ID + "/personal%20calendar/");
        davServerExtension.stubFor(report(calendar.getRawPath())
            .willReturn(aResponse().withStatus(207).withBody("<d:multistatus xmlns:d=\"DAV:\"/>")));

        assertThat(client.caldav(ALICE_DAV_USER.username()).queryCalendarByUid(calendar, ALICE_VEVENT_1).block().getResponses())
            .isEmpty();
    }

    @Test
    void queryCalendarByUidShouldAllowAnEmptyMultistatus() {
        DavUid uid = new DavUid("event-1234");
        stubUidReport(uid);

        var response = client.caldav(ALICE_DAV_USER.username()).queryCalendarByUid(
            URI.create("/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/"), uid).block();

        assertThat(response.getResponses()).isEmpty();
    }

    @Test
    void queryCalendarByUidShouldLeaveCalendarDataUnparsed() {
        DavUid uid = new DavUid("event-1234");
        stubUidReport(uid, """
            <d:response><d:href>/broken.ics</d:href><d:propstat><d:prop>
              <cal:calendar-data>not an iCalendar</cal:calendar-data>
            </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            """);

        var response = client.caldav(ALICE_DAV_USER.username()).queryCalendarByUid(
            URI.create("/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/"), uid).block();

        assertThat(response.getResponses().getFirst().getProp().orElseThrow().getCalendarData().orElseThrow().getValue())
            .isEqualTo("not an iCalendar");
    }

    @Test
    void queryCalendarByUidShouldPreserveAResponseWithoutCalendarData() {
        DavUid uid = new DavUid("event-1234");
        stubUidReport(uid, """
            <d:response><d:href>/unreadable.ics</d:href>
              <d:propstat><d:prop/><d:status>HTTP/1.1 403 Forbidden</d:status></d:propstat>
            </d:response>
            """);

        var response = client.caldav(ALICE_DAV_USER.username()).queryCalendarByUid(
            URI.create("/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/"), uid).block();

        assertThat(response.getResponses()).hasSize(1);
        assertThat(response.getResponses().getFirst().getProp().orElseThrow().getCalendarData()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 500})
    void queryCalendarByUidShouldPropagateQueryFailures(int status) {
        URI calendar = URI.create("/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/");
        davServerExtension.stubFor(report(calendar.getPath()).willReturn(aResponse().withStatus(status)));

        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).queryCalendarByUid(calendar, ALICE_VEVENT_1).block())
            .isInstanceOf(DavClientException.class)
            .hasMessageContaining("Unexpected status code: " + status);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not XML"})
    void queryCalendarByUidShouldRejectAnInvalidReportBody(String body) {
        URI calendar = URI.create("/calendars/" + ALICE_ID + "/" + ALICE_CALENDAR_1 + "/");
        davServerExtension.stubFor(report(calendar.getPath()).willReturn(aResponse().withStatus(207).withBody(body)));

        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).queryCalendarByUid(calendar, ALICE_VEVENT_1).block())
            .isInstanceOf(RuntimeException.class);
    }

    @Test
    void findUserOwnedCalendarsShouldRequestPersonalCalendarsAsJson() {
        stubOwnedCalendarList("""
            {"_embedded":{"dav:calendar":[
                {"_links":{"self":{"href":"https://dav.example/calendars/%s/work.json.json"}}},
                {"_links":{"self":{"href":"/calendars/%s/personal%%20calendar.json"}}},
                {"_links":{"self":{"href":"/calendars/%s/work.json.json"}}}
            ]}}
            """.formatted(ALICE_ID, ALICE_ID, ALICE_ID));

        assertThat(client.caldav(ALICE_DAV_USER.username()).findUserOwnedCalendars(ALICE_DAV_USER).block().hrefs())
            .containsExactly("https://dav.example/calendars/" + ALICE_ID + "/work.json.json",
                "/calendars/" + ALICE_ID + "/personal%20calendar.json",
                "/calendars/" + ALICE_ID + "/work.json.json");
        davServerExtension.verify(getRequestedFor(urlEqualTo("/calendars/" + ALICE_ID + "?personal=true"))
            .withHeader("Accept", equalTo("application/json"))
            .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE))));
    }

    @Test
    void findUserOwnedCalendarsShouldAllowAnEmptyCalendarList() {
        stubOwnedCalendarList("{\"_embedded\":{\"dav:calendar\":[]}}");

        assertThat(client.caldav(ALICE_DAV_USER.username()).findUserOwnedCalendars(ALICE_DAV_USER).block().hrefs())
            .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{}", "not json", "{\"_embedded\":{\"dav:calendar\":{}}}"})
    void findUserOwnedCalendarsShouldRejectAnInvalidCalendarList(String payload) {
        stubOwnedCalendarList(payload);

        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).findUserOwnedCalendars(ALICE_DAV_USER).block().hrefs())
            .isInstanceOf(DavClientException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 500})
    void findUserOwnedCalendarsShouldFailWhenTheServerRejectsTheRequest(int status) {
        davServerExtension.stubFor(get("/calendars/" + ALICE_ID + "?personal=true")
            .willReturn(aResponse().withStatus(status).withBody("Calendar lookup failed")));

        assertThatThrownBy(() -> client.caldav(ALICE_DAV_USER.username()).findUserOwnedCalendars(ALICE_DAV_USER).block().hrefs())
            .isInstanceOf(DavClientException.class)
            .hasMessageContaining("Unexpected status code: " + status)
            .hasMessageContaining("Calendar lookup failed");
    }

    private void stubUidReport(DavUid requested, String... responses) {
        davServerExtension.stubFor(
            report("/calendars/%s/%s/".formatted(ALICE_ID, ALICE_CALENDAR_1))
                .withRequestBody(equalTo(new GetCalendarByEventIdRequestBody(requested).value()))
                .willReturn(aResponse().withStatus(207).withBody("""
                    <d:multistatus xmlns:d="DAV:" xmlns:cal="urn:ietf:params:xml:ns:caldav">
                    %s
                    </d:multistatus>""".formatted(String.join("\n", responses)))));
    }

    private static String calendarObjectResponse(String fileName, String uid) {
        return """
            <d:response><d:href>/calendars/%s/%s/%s</d:href>
              <d:propstat><d:prop><d:getetag>"1"</d:getetag><cal:calendar-data>BEGIN:VCALENDAR
            VERSION:2.0
            PRODID:-//test//EN
            BEGIN:VEVENT
            UID:%s
            DTSTAMP:20250101T000000Z
            DTSTART:20250101T100000Z
            ATTENDEE;PARTSTAT=NEEDS-ACTION:mailto:bob@domain.tld
            END:VEVENT
            END:VCALENDAR</cal:calendar-data></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            """.formatted(ALICE_ID, ALICE_CALENDAR_1, fileName, uid);
    }

    private void stubOwnedCalendarList(String payload) {
        davServerExtension.stubFor(get("/calendars/" + ALICE_ID + "?personal=true")
            .willReturn(ok(payload).withHeader("Content-Type", "application/json")));
    }

    @Test
    void getPrincipalShouldSucceed() {
        assertThatCode(() -> client.caldav(Username.of(ALICE)).getPrincipal().block())
            .doesNotThrowAnyException();
    }

    @Test
    void freeBusyQueryShouldSuccess() {
        davServerExtension.stubFor(
            post("/calendars/freebusy")
                .withHeader("Authorization", equalTo(createDelegatedBasicAuthenticationToken(ALICE)))
                .withHeader("Accept", equalTo("application/json"))
                .withRequestBody(equalToJson("""
                    {
                        "start": "20250308T023500Z",
                        "end": "20250308T031500Z",
                        "users": [
                            "67c913533f46f500576ed03e"
                        ],
                        "uids": [
                            "b787cb16-fbe8-478f-8877-c699f9e314d8"
                        ]
                    }"""))
                .willReturn(
                    aResponse()
                        .withResponseBody(
                            new Body("""
                                {
                                    "start": "20250308T023500Z",
                                    "end": "20250308T031500Z",
                                    "users": [
                                        {
                                            "id": "67c913533f46f500576ed03e",
                                            "calendars": [
                                                {
                                                    "id": "67c913533f46f500576ed03e",
                                                    "busy": [
                                                        {
                                                            "uid": "2213afbb-d7c4-48fd-a7a4-919c56b745b0",
                                                            "start": "20250308T023000Z",
                                                            "end": "20250308T030000Z"
                                                        }
                                                    ]
                                                }
                                            ]
                                        }
                                    ]
                                }"""))
                        .withStatus(200)));

        FreeBusyRequest freeBusyRequest = FreeBusyRequest.builder()
            .start(Instant.parse("2025-03-08T02:35:00Z"))
            .end(Instant.parse("2025-03-08T03:15:00Z"))
            .user(new OpenPaaSUserId("67c913533f46f500576ed03e"))
            .uid(new DavUid("b787cb16-fbe8-478f-8877-c699f9e314d8"))
            .build();

        FreeBusyResponse freeBusyResponse = client.caldav(ALICE_DAV_USER.username()).freeBusyQuery(ALICE_DAV_USER, freeBusyRequest).block();
        assertThat(freeBusyResponse.users().getFirst().calendars().getFirst().busy())
            .containsExactlyInAnyOrder( new FreeBusyResponse.BusyTime(
                "2213afbb-d7c4-48fd-a7a4-919c56b745b0",
                Instant.parse("2025-03-08T02:30:00Z"),
                Instant.parse("2025-03-08T03:00:00Z")));
    }

    @Test
    void freeBusyQueryShouldReturnEmptyWhenResponseBodyIsJsonNull() {
        davServerExtension.stubFor(
            post("/calendars/freebusy")
                .willReturn(
                    aResponse()
                        .withResponseBody(new Body("null"))
                        .withStatus(200)));

        FreeBusyRequest freeBusyRequest = FreeBusyRequest.builder()
            .start(Instant.parse("2025-03-08T02:35:00Z"))
            .end(Instant.parse("2025-03-08T03:15:00Z"))
            .user(new OpenPaaSUserId("67c913533f46f500576ed03e"))
            .uid(new DavUid("b787cb16-fbe8-478f-8877-c699f9e314d8"))
            .build();

        assertThat(client.caldav(ALICE_DAV_USER.username()).freeBusyQuery(ALICE_DAV_USER, freeBusyRequest).blockOptional())
            .isEmpty();
    }
}
