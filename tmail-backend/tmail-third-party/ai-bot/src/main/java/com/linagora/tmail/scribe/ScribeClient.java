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
package com.linagora.tmail.scribe;

import java.io.IOException;

import jakarta.inject.Inject;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.linagora.tmail.common.chatlanguagemodel.GatewayAttribution;
import com.linagora.tmail.common.httpclient.AiHttpClientConfiguration;
import com.linagora.tmail.common.httpclient.AiHttpClientFactory;

import io.netty.buffer.Unpooled;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

public class ScribeClient {

    private static final String CONTENT_TYPE_HEADER = "Content-Type";
    private static final String APPLICATION_JSON = "application/json";
    private static final String CHAT_COMPLETIONS_ENDPOINT = "/v1/chat/completions";
    /**
     * The decimals of the client are read as {@code BigDecimal}, trailing zeros included, so that they are written again
     * with the value the client gave them: a {@code double} would round {@code 0.12345678901234567890} and write
     * {@code 1.50} as {@code 1.5}.
     */
    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
        .build();
    private static final ObjectReader STRICT_JSON_READER = MAPPER.reader()
        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final HttpClient httpClient;

    @Inject
    public ScribeClient(ScribeConfiguration configuration) {
        this.httpClient = AiHttpClientFactory.create(AiHttpClientConfiguration.from(configuration));
    }

    /**
     * Relays a chat completion request that a client sent, naming in it the user and the service the call is made for.
     *
     * @throws InvalidChatCompletionRequestException when the payload is not a JSON object, an empty payload included:
     *     nothing is relayed then
     */
    public Mono<ChatCompletionResult> proxyChatCompletions(GatewayAttribution attribution, byte[] payload) {
        return Mono.fromCallable(() -> attributedPayload(attribution, payload))
            .flatMap(attributedPayload -> httpClient
                .headers(headers -> {
                    headers.add(CONTENT_TYPE_HEADER, APPLICATION_JSON);
                    attribution.headers().forEach(headers::set);
                })
                .post()
                .uri(CHAT_COMPLETIONS_ENDPOINT)
                .send(Mono.just(Unpooled.wrappedBuffer(attributedPayload)))
                .responseSingle((response, content) -> content
                    .asByteArray()
                    .map(body -> new ChatCompletionResult(body, response.status().code(), response.responseHeaders()))));
    }

    /**
     * The payload is parsed, then written again, rather than edited as text: the gateway then reads what this code has
     * checked, whatever the way the client wrote duplicate keys or the characters that are escaped.
     */
    private static byte[] attributedPayload(GatewayAttribution attribution, byte[] payload) {
        try {
            JsonNode request = STRICT_JSON_READER.readTree(payload);
            if (!(request instanceof ObjectNode requestObject)) {
                throw new InvalidChatCompletionRequestException("The body of a chat completion request must be a JSON object");
            }
            return MAPPER.writeValueAsBytes(attribution.applyTo(requestObject));
        } catch (IOException e) {
            throw new InvalidChatCompletionRequestException("The body of a chat completion request must be valid JSON", e);
        }
    }
}
