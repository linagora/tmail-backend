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
import java.time.Duration;

import org.apache.james.metrics.api.Metric;
import org.apache.james.metrics.api.MetricFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.linagora.tmail.common.chatlanguagemodel.AiCall;

import io.netty.buffer.Unpooled;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

/**
 * Asks the deployment's AI quota service ({@code POST /v1/admission}) whether work may consume the quota of its user.
 *
 * <p>When the quota service is down, slower than the timeout or answers something that is not an answer of its API,
 * the work is admitted: a warning is logged and the failure is counted in the {@value #FAILURE_METRIC_NAME} metric,
 * for an alert to watch. Nothing is retried.</p>
 */
public class QuotaServiceAdmission implements AiAdmission {
    public static final String ADMISSION_ENDPOINT = "/v1/admission";
    public static final String FAILURE_METRIC_NAME = "ai-quota-admission-failures";

    private static final Logger LOGGER = LoggerFactory.getLogger(QuotaServiceAdmission.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final int OK = 200;

    private static class InvalidAdmissionAnswerException extends RuntimeException {
        InvalidAdmissionAnswerException(String message) {
            super(message);
        }
    }

    private final HttpClient httpClient;
    private final Duration timeout;
    private final Metric failures;

    public QuotaServiceAdmission(QuotaServiceConfiguration configuration, MetricFactory metricFactory) {
        this.httpClient = HttpClient.create()
            .baseUrl(withoutTrailingSlash(configuration.baseURL().toString()))
            .headers(headers -> headers
                .add("Authorization", "Bearer " + configuration.apiKey())
                .add("Content-Type", "application/json")
                .add("Accept", "application/json"));
        this.timeout = configuration.timeout();
        this.failures = metricFactory.generate(FAILURE_METRIC_NAME);
    }

    private static String withoutTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    @Override
    public Mono<Admission> admit(AiCall call) {
        return Mono.fromCallable(() -> requestBody(call))
            .flatMap(this::post)
            .timeout(timeout)
            .onErrorResume(error -> admitOnFailure(call, error));
    }

    private static byte[] requestBody(AiCall call) throws IOException {
        ObjectNode request = OBJECT_MAPPER.createObjectNode()
            .put("user", call.customerId())
            .put("service", AiCall.SERVICE)
            .put("service_detail", call.kind().serviceDetail())
            .put("initiator", call.kind().initiator().value());
        return OBJECT_MAPPER.writeValueAsBytes(request);
    }

    private Mono<Admission> post(byte[] body) {
        return httpClient.post()
            .uri(ADMISSION_ENDPOINT)
            .send(Mono.just(Unpooled.wrappedBuffer(body)))
            .responseSingle((response, content) -> content.asByteArray()
                .defaultIfEmpty(new byte[0])
                .map(answer -> parseAnswer(response.status().code(), answer)));
    }

    private static Admission parseAnswer(int status, byte[] answer) {
        if (status != OK) {
            throw new InvalidAdmissionAnswerException("The AI quota service answered the status " + status);
        }
        JsonNode decision = readTree(answer);
        JsonNode admitted = decision.path("admitted");
        if (!admitted.isBoolean()) {
            throw new InvalidAdmissionAnswerException("The answer of the AI quota service has no boolean 'admitted'");
        }
        if (admitted.booleanValue()) {
            return Admission.ADMITTED;
        }
        return parseRefusal(decision.path("refusal"));
    }

    private static Admission parseRefusal(JsonNode refusal) {
        return QuotaRefusal.parse(refusal.path("window").asText(null), refusal.path("resets_at").asText(null))
            .map(Admission::refused)
            .orElseThrow(() -> new InvalidAdmissionAnswerException("The AI quota service refused without a known window and reset time"));
    }

    private static JsonNode readTree(byte[] answer) {
        try {
            return OBJECT_MAPPER.readTree(answer);
        } catch (IOException e) {
            throw new InvalidAdmissionAnswerException("The answer of the AI quota service is not JSON");
        }
    }

    private Mono<Admission> admitOnFailure(AiCall call, Throwable error) {
        failures.increment();
        LOGGER.warn("Could not get the admission of the AI quota service for {} of {}: the work goes on",
            call.kind().serviceDetail(), call.user().asString(), error);
        return Mono.just(Admission.ADMITTED);
    }
}
