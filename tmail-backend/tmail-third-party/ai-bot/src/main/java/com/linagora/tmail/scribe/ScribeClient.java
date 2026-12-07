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

import org.apache.james.core.Username;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.linagora.tmail.common.chatlanguagemodel.AiCall;
import com.linagora.tmail.common.httpclient.AiHttpClientConfiguration;
import com.linagora.tmail.common.httpclient.AiHttpClientFactory;

import io.netty.buffer.Unpooled;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

public class ScribeClient {

    private static final String CONTENT_TYPE_HEADER = "Content-Type";
    private static final String APPLICATION_JSON = "application/json";
    private static final String CHAT_COMPLETIONS_ENDPOINT = "/v1/chat/completions";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));

    private final HttpClient httpClient;

    @Inject
    public ScribeClient(ScribeConfiguration configuration) {
        this.httpClient = AiHttpClientFactory.create(AiHttpClientConfiguration.from(configuration));
    }

    /**
     * Relays the chat completion request of a user: the request is counted against this user, replacing
     * any user the client sent. The service detail and the initiator of the call replace those the client sent in
     * its {@code metadata}, as the gateway takes the body's over the headers.
     *
     * @throws IllegalArgumentException (in the returned Mono) when the payload is not a JSON object
     */
    public Mono<ChatCompletionResult> proxyChatCompletions(Username user, byte[] payload) {
        AiCall call = AiCall.scribe(user);
        return Mono.fromCallable(() -> nameUser(call, payload))
            .flatMap(namedPayload -> post(call, namedPayload));
    }

    private Mono<ChatCompletionResult> post(AiCall call, byte[] payload) {
        return httpClient
            .headers(headers -> {
                headers.add(CONTENT_TYPE_HEADER, APPLICATION_JSON);
                call.headers().forEach(headers::set);
            })
            .post()
            .uri(CHAT_COMPLETIONS_ENDPOINT)
            .send(Mono.just(Unpooled.wrappedBuffer(payload)))
            .responseSingle((response, content) -> content
                .asByteArray()
                .map(body -> new ChatCompletionResult(body, response.status().code(), response.responseHeaders())));
    }

    private static byte[] nameUser(AiCall call, byte[] payload) throws IOException {
        ObjectNode request = parseRequest(payload);
        request.put(AiCall.USER_FIELD, call.customerId());
        ObjectNode metadata = metadataOf(request);
        call.metadata().forEach(metadata::put);
        return OBJECT_MAPPER.writeValueAsBytes(request);
    }

    private static ObjectNode parseRequest(byte[] payload) {
        try {
            JsonNode request = OBJECT_MAPPER.readTree(payload);
            if (request instanceof ObjectNode objectNode) {
                return objectNode;
            }
            throw new IllegalArgumentException("The chat completion request must be a JSON object");
        } catch (IOException e) {
            throw new IllegalArgumentException("The chat completion request is not valid JSON", e);
        }
    }

    private static ObjectNode metadataOf(ObjectNode request) {
        if (request.get(AiCall.METADATA_FIELD) instanceof ObjectNode metadata) {
            return metadata;
        }
        return request.putObject(AiCall.METADATA_FIELD);
    }
}
