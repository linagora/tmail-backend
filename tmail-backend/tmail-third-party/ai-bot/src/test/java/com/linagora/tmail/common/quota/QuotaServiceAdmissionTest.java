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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;

import org.apache.james.core.Username;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.linagora.tmail.common.chatlanguagemodel.AiCall;

class QuotaServiceAdmissionTest {
    private static final Username ALICE = Username.of("alice@domain.tld");
    private static final AiCall CLASSIFICATION = AiCall.mailClassifier(ALICE);
    private static final String API_KEY = "quota-key";
    private static final Duration TIMEOUT = Duration.ofMillis(500);

    @RegisterExtension
    static WireMockExtension quotaService = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    private RecordingMetricFactory metricFactory;
    private QuotaServiceAdmission testee;

    @BeforeEach
    void setUp() throws Exception {
        metricFactory = new RecordingMetricFactory();
        testee = new QuotaServiceAdmission(
            new QuotaServiceConfiguration(URI.create(quotaService.baseUrl() + "/").toURL(), API_KEY, TIMEOUT),
            metricFactory);
    }

    private void quotaServiceAnswers(int status, String body) {
        quotaService.stubFor(post(urlEqualTo("/v1/admission"))
            .willReturn(aResponse()
                .withStatus(status)
                .withHeader("Content-Type", "application/json")
                .withBody(body)));
    }

    private Admission admit() {
        return testee.admit(CLASSIFICATION).block(Duration.ofSeconds(10));
    }

    private int failures() {
        return metricFactory.countFor(QuotaServiceAdmission.FAILURE_METRIC_NAME);
    }

    @Test
    void admitShouldAskForTheOwnerOfTheMailboxAsBackgroundWorkOfTheClassifier() {
        quotaServiceAnswers(200, """
            {"admitted": true, "refusal": null}""");

        admit();

        quotaService.verify(postRequestedFor(urlEqualTo("/v1/admission"))
            .withHeader("Authorization", equalTo("Bearer " + API_KEY))
            .withRequestBody(equalToJson("""
                {
                  "user": "email:alice@domain.tld",
                  "service": "mail",
                  "service_detail": "mail.classifier",
                  "initiator": "system"
                }""")));
    }

    @Test
    void admitShouldReturnAdmittedWhenTheQuotaServiceAdmits() {
        quotaServiceAnswers(200, """
            {"admitted": true, "refusal": null}""");

        assertThat(admit()).isEqualTo(Admission.ADMITTED);
        assertThat(failures()).isZero();
    }

    @Test
    void admitShouldReturnTheRefusalWhenTheQuotaServiceRefuses() {
        quotaServiceAnswers(200, """
            {
              "admitted": false,
              "refusal": {
                "window": "background",
                "resets_at": "2027-01-01T00:00:00Z",
                "retry_after_seconds": 291600,
                "timezone": "Europe/Paris"
              }
            }""");

        assertThat(admit())
            .isEqualTo(Admission.refused(new QuotaRefusal(QuotaWindow.BACKGROUND, Instant.parse("2027-01-01T00:00:00Z"))));
        assertThat(failures()).isZero();
    }

    @Test
    void admitShouldAdmitAndCountTheFailureWhenTheQuotaServiceFails() {
        quotaServiceAnswers(500, "{}");

        assertThat(admit()).isEqualTo(Admission.ADMITTED);
        assertThat(failures()).isEqualTo(1);
    }

    @Test
    void admitShouldAdmitAndCountTheFailureWhenTheAnswerIsNotJson() {
        quotaServiceAnswers(200, "admitted");

        assertThat(admit()).isEqualTo(Admission.ADMITTED);
        assertThat(failures()).isEqualTo(1);
    }

    @Test
    void admitShouldAdmitAndCountTheFailureWhenTheAnswerHasNoDecision() {
        quotaServiceAnswers(200, "{}");

        assertThat(admit()).isEqualTo(Admission.ADMITTED);
        assertThat(failures()).isEqualTo(1);
    }

    @Test
    void admitShouldAdmitAndCountTheFailureWhenARefusalHasAnUnknownWindow() {
        quotaServiceAnswers(200, """
            {"admitted": false, "refusal": {"window": "decade", "resets_at": "2027-01-01T00:00:00Z"}}""");

        assertThat(admit()).isEqualTo(Admission.ADMITTED);
        assertThat(failures()).isEqualTo(1);
    }

    @Test
    void admitShouldAdmitAndCountTheFailureWhenTheQuotaServiceIsTooSlow() {
        quotaService.stubFor(post(urlEqualTo("/v1/admission"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("""
                    {"admitted": false, "refusal": {"window": "background", "resets_at": "2027-01-01T00:00:00Z"}}""")
                .withFixedDelay(2000)));

        assertThat(admit()).isEqualTo(Admission.ADMITTED);
        assertThat(failures()).isEqualTo(1);
    }

    @Test
    void admitShouldAdmitAndCountTheFailureWhenTheQuotaServiceIsDown() throws Exception {
        QuotaServiceAdmission unreachable = new QuotaServiceAdmission(
            new QuotaServiceConfiguration(URI.create("http://127.0.0.1:1").toURL(), API_KEY, TIMEOUT),
            metricFactory);

        assertThat(unreachable.admit(CLASSIFICATION).block(Duration.ofSeconds(10))).isEqualTo(Admission.ADMITTED);
        assertThat(failures()).isEqualTo(1);
    }

    @Test
    void admitShouldNotRetry() {
        quotaServiceAnswers(503, "{}");

        admit();

        quotaService.verify(1, postRequestedFor(urlEqualTo("/v1/admission")));
    }
}
