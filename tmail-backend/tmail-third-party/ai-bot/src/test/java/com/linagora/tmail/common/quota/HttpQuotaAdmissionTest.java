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

package com.linagora.tmail.common.quota;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.linagora.tmail.extension.WireMockQuotaServiceExtension.ADMISSION_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

import org.apache.james.core.Username;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.common.chatlanguagemodel.AiService;
import com.linagora.tmail.common.chatlanguagemodel.GatewayAttribution;
import com.linagora.tmail.extension.WireMockQuotaServiceExtension;

class HttpQuotaAdmissionTest {
    private static final String NO_ANSWER_ALERT = "ai_quota_admission_unavailable";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final GatewayAttribution CAROL_MAIL_IS_CLASSIFIED = GatewayAttribution.of(AiService.CLASSIFIER, Username.of("carol@example.org"));
    private static final String WEEK_IS_USED_UP = """
        {"admitted":false,"refusal":{"window":"week","resets_at":"2026-12-13T23:00:00Z","retry_after_seconds":291600,"timezone":"Europe/Paris"}}""";

    @RegisterExtension
    static WireMockQuotaServiceExtension quotaService = new WireMockQuotaServiceExtension();

    private RecordingMetricFactory metricFactory;

    @BeforeEach
    void setUp() {
        metricFactory = new RecordingMetricFactory();
    }

    private HttpQuotaAdmission admissionWaitingFor(Duration timeout) {
        return new HttpQuotaAdmission(quotaService.configuration(timeout), metricFactory);
    }

    @Test
    void admitShouldAdmitWhenTheQuotaServiceAdmits() {
        quotaService.admits();

        AdmissionDecision decision = admissionWaitingFor(TIMEOUT).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT);

        assertThat(decision).isEqualTo(AdmissionDecision.ADMITTED);
    }

    /**
     * One refusal for each window that the quota service can name in an answer.
     */
    static Stream<Arguments> refusalsOfTheQuotaService() {
        return Stream.of(
            Arguments.of("""
                {"admitted":false,"refusal":{"window":"session","resets_at":"2026-12-07T10:30:12Z","retry_after_seconds":7212,"timezone":"Europe/Paris"}}""",
                new QuotaRefusal(QuotaWindow.SESSION, Instant.parse("2026-12-07T10:30:12Z"))),
            Arguments.of(WEEK_IS_USED_UP,
                new QuotaRefusal(QuotaWindow.WEEK, Instant.parse("2026-12-13T23:00:00Z"))),
            Arguments.of("""
                {"admitted":false,"refusal":{"window":"month","resets_at":"2026-12-31T23:00:00Z","retry_after_seconds":1000800,"timezone":"Europe/Paris"}}""",
                new QuotaRefusal(QuotaWindow.MONTH, Instant.parse("2026-12-31T23:00:00Z"))),
            Arguments.of("""
                {"admitted":false,"refusal":{"window":"year","resets_at":"2027-03-01T23:00:00Z","retry_after_seconds":6184800,"timezone":"Europe/Paris"}}""",
                new QuotaRefusal(QuotaWindow.YEAR, Instant.parse("2027-03-01T23:00:00Z"))),
            Arguments.of("""
                {"admitted":false,"refusal":{"window":"organization","resets_at":"2026-12-31T23:00:00Z","retry_after_seconds":1000800,"timezone":"Europe/Paris"}}""",
                new QuotaRefusal(QuotaWindow.ORGANIZATION, Instant.parse("2026-12-31T23:00:00Z"))),
            Arguments.of("""
                {"admitted":false,"refusal":{"window":"background","resets_at":"2026-12-31T23:00:00Z","retry_after_seconds":1000800,"timezone":"Europe/Paris"}}""",
                new QuotaRefusal(QuotaWindow.BACKGROUND, Instant.parse("2026-12-31T23:00:00Z"))));
    }

    @ParameterizedTest
    @MethodSource("refusalsOfTheQuotaService")
    void admitShouldRefuseWithTheWindowAndTheResetTimeWhenTheQuotaServiceRefuses(String answer, QuotaRefusal expectedRefusal) {
        quotaService.answers(answer);

        AdmissionDecision decision = admissionWaitingFor(TIMEOUT).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT);

        assertThat(decision).isEqualTo(new AdmissionDecision.Refused(expectedRefusal));
    }

    @Test
    void admitShouldNotRaiseTheAlertWhenTheQuotaServiceAnswers() {
        quotaService.answers(WEEK_IS_USED_UP);

        admissionWaitingFor(TIMEOUT).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT);

        assertThat(metricFactory.countFor(NO_ANSWER_ALERT)).isZero();
    }

    @Test
    void admitShouldAdmitAndRaiseTheAlertWhenTheQuotaServiceIsTooSlow() {
        quotaService.answersAfter(Duration.ofSeconds(5), WEEK_IS_USED_UP);

        AdmissionDecision decision = admissionWaitingFor(Duration.ofMillis(300)).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT);

        assertThat(decision).isEqualTo(AdmissionDecision.ADMITTED);
        assertThat(metricFactory.countFor(NO_ANSWER_ALERT)).isEqualTo(1);
    }

    @Test
    void admitShouldAdmitAndRaiseTheAlertWhenTheQuotaServiceIsDown() throws Exception {
        HttpQuotaAdmission admission = new HttpQuotaAdmission(
            new QuotaServiceConfiguration(WireMockQuotaServiceExtension.addressWhereNobodyListens(), ADMISSION_KEY, TIMEOUT),
            metricFactory);

        AdmissionDecision decision = admission.admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT);

        assertThat(decision).isEqualTo(AdmissionDecision.ADMITTED);
        assertThat(metricFactory.countFor(NO_ANSWER_ALERT)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 500, 503})
    void admitShouldAdmitAndRaiseTheAlertWhenTheQuotaServiceAnswersWithAnError(int status) {
        quotaService.answers(status, WEEK_IS_USED_UP);

        AdmissionDecision decision = admissionWaitingFor(TIMEOUT).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT);

        assertThat(decision).isEqualTo(AdmissionDecision.ADMITTED);
        assertThat(metricFactory.countFor(NO_ANSWER_ALERT)).isEqualTo(1);
        quotaService.verify(1, postRequestedFor(urlEqualTo("/v1/admission")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "not json",
        "{}",
        "{\"admitted\":\"yes\"}",
        "{\"admitted\":false,\"refusal\":null}",
        "{\"admitted\":false,\"refusal\":{\"window\":\"quarter\",\"resets_at\":\"2026-12-31T23:00:00Z\"}}",
        "{\"admitted\":false,\"refusal\":{\"window\":\"week\",\"resets_at\":\"tomorrow\"}}",
        "{\"admitted\":false,\"refusal\":{\"window\":\"week\"}}"})
    void admitShouldAdmitAndRaiseTheAlertWhenTheAnswerIsNotOneOfTheContract(String answer) {
        quotaService.answers(answer);

        AdmissionDecision decision = admissionWaitingFor(TIMEOUT).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT);

        assertThat(decision).isEqualTo(AdmissionDecision.ADMITTED);
        assertThat(metricFactory.countFor(NO_ANSWER_ALERT)).isEqualTo(1);
    }

    @Test
    void admitShouldAskAboutTheUserTheServiceAndWhoStartedTheWork() {
        quotaService.admits();

        admissionWaitingFor(TIMEOUT).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT);

        quotaService.verify(postRequestedFor(urlEqualTo("/v1/admission"))
            .withHeader("Authorization", equalTo("Bearer " + ADMISSION_KEY))
            .withHeader("Content-Type", containing("application/json"))
            .withRequestBody(equalToJson("""
                {"user":"email:carol@example.org","service":"mail","service_detail":"mail.classifier","initiator":"system"}""")));
    }
}
