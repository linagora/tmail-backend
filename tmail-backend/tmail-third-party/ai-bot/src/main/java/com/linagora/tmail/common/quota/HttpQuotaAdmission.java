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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.apache.james.metrics.api.Metric;
import org.apache.james.metrics.api.MetricFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Preconditions;
import com.linagora.tmail.common.chatlanguagemodel.GatewayAttribution;
import com.linagora.tmail.common.httpclient.AiHttpClientConfiguration;
import com.linagora.tmail.common.httpclient.AiHttpClientFactory;

import io.netty.buffer.Unpooled;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

/**
 * Asks the quota service of the deployment {@code POST /v1/admission}, as an app does before work that makes many model
 * calls or that can wait.
 *
 * <p>When the quota service gives no answer that can be used (it is down, it is slower than the timeout, it answers with
 * an error or with something that is not an answer of its contract), the work is admitted: the quota service must not be
 * a point of failure of Mail. The failure is logged and counted in {@value #NO_ANSWER_METRIC_NAME}, which is what an
 * alert watches. Nothing is retried.</p>
 */
public class HttpQuotaAdmission implements QuotaAdmission {
    public static final String NO_ANSWER_METRIC_NAME = "ai_quota_admission_unavailable";

    private static final Logger LOGGER = LoggerFactory.getLogger(HttpQuotaAdmission.class);
    private static final String ADMISSION_ENDPOINT = "/v1/admission";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient httpClient;
    private final Duration timeout;
    private final Metric noAnswer;

    public HttpQuotaAdmission(QuotaServiceConfiguration configuration, MetricFactory metricFactory) {
        this.httpClient = AiHttpClientFactory.create(AiHttpClientConfiguration.from(configuration));
        this.timeout = configuration.timeout();
        this.noAnswer = metricFactory.generate(NO_ANSWER_METRIC_NAME);
    }

    @Override
    public Mono<AdmissionDecision> admit(GatewayAttribution attribution) {
        return httpClient
            .headers(headers -> headers.add("Content-Type", "application/json"))
            .post()
            .uri(ADMISSION_ENDPOINT)
            .send(Mono.fromCallable(() -> Unpooled.wrappedBuffer(MAPPER.writeValueAsBytes(attribution.admissionRequest()))))
            .responseSingle((response, content) -> content.asString(StandardCharsets.UTF_8)
                .defaultIfEmpty("")
                .map(answer -> decisionOf(response.status().code(), answer)))
            .timeout(timeout)
            .onErrorResume(error -> admitAndAlert(attribution, error));
    }

    private static AdmissionDecision decisionOf(int status, String answer) {
        Preconditions.checkState(status == 200, "The quota service answered with the status %s", status);
        try {
            JsonNode root = MAPPER.readTree(answer);
            Preconditions.checkArgument(root.path("admitted").isBoolean(), "The answer does not say whether the user is admitted");
            if (root.path("admitted").booleanValue()) {
                return AdmissionDecision.ADMITTED;
            }
            return new AdmissionDecision.Refused(refusalOf(root.path("refusal")));
        } catch (IOException e) {
            throw new IllegalArgumentException("The answer is not JSON", e);
        }
    }

    private static QuotaRefusal refusalOf(JsonNode refusal) {
        return QuotaRefusal.parse(refusal.path("window").asText(), refusal.path("resets_at").asText())
            .orElseThrow(() -> new IllegalArgumentException("The refusal does not name a known window and the instant it resets"));
    }

    private Mono<AdmissionDecision> admitAndAlert(GatewayAttribution attribution, Throwable error) {
        noAnswer.increment();
        LOGGER.warn("The quota service gave no usable answer to the admission of {}, the work goes on: {}",
            attribution.service().serviceDetail(), error.toString());
        LOGGER.debug("Admission failure", error);
        return Mono.just(AdmissionDecision.ADMITTED);
    }
}
