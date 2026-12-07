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

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.apache.james.core.Username;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.extension.WireMockAiServerExtension;

public class ScribeClientTest {
    private static final String CHAT_COMPLETIONS_ENDPOINT = "/v1/chat/completions";
    private static final Username BOB = Username.of("bob@domain.tld");

    @RegisterExtension
    static WireMockAiServerExtension wireMockRagServerExtension = new WireMockAiServerExtension();

    private ScribeClient client;

    @BeforeEach
    void setUp() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("scribe.url", wireMockRagServerExtension.getBaseUrl().toString());
        configuration.addProperty("scribe.token", "dummy-token");
        configuration.addProperty("scribe.ssl.trust.all.certs", "true");
        ScribeConfiguration ragConfig = ScribeConfiguration.from(configuration);
        client = new ScribeClient(ragConfig);
    }

    @Test
    void proxyChatCompletionsShouldForwardPayloadAndHeadersAndReturnExactResponse() {
        String resultBody = """
            {
              "id": "1234",
              "choices": [
                {
                  "finish_reason": "stop",
                  "index": 0,
                  "message": {
                    "content": "The glass green worm around Anvers"
                  }
                }
              ]
            }
            """;

        wireMockRagServerExtension.setChatCompletionResponse(200, resultBody);

        String incomingPayload = """
            {
               "messages" : [
                 {"role": "system", "content": "You are a translator."},
                 {"role": "user", "content": "Translate this text:"},
                 {"role": "user", "content": "Le ver vert en verre vers Anvers"}
               ],
                "metadata": {
                 "action": "translate"
               },
               "stream": false
            }""";

        ChatCompletionResult result = client.proxyChatCompletions(BOB, incomingPayload.getBytes(StandardCharsets.UTF_8)).block();

        verify(1, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT)));

        verify(postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withHeader("Authorization", equalTo("Bearer dummy-token"))
            .withHeader("Content-Type", containing("application/json"))
            .withRequestBody(equalToJson("""
                {
                   "messages" : [
                     {"role": "system", "content": "You are a translator."},
                     {"role": "user", "content": "Translate this text:"},
                     {"role": "user", "content": "Le ver vert en verre vers Anvers"}
                   ],
                   "metadata": {
                     "action": "translate",
                     "service_detail": "mail.scribe",
                     "initiator": "user"
                   },
                   "stream": false,
                   "user": "email:bob@domain.tld"
                }""")));

        String body = new String(result.body(), StandardCharsets.UTF_8);
        SoftAssertions.assertSoftly(solftly -> {
            solftly.assertThat(result.status()).isEqualTo(200);
            solftly.assertThat(result.headers().get("Content-Type")).isEqualTo("application/json");
            solftly.assertThat(body).isEqualTo(resultBody);
        });
    }

    @Test
    void proxyChatCompletionsShouldNameTheUserInHeaders() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        client.proxyChatCompletions(BOB, "{\"messages\": []}".getBytes(StandardCharsets.UTF_8)).block();

        verify(postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withHeader("x-litellm-customer-id", equalTo("email:bob@domain.tld"))
            .withHeader("x-twake-service-detail", equalTo("mail.scribe"))
            .withHeader("x-twake-initiator", equalTo("user")));
    }

    @Test
    void proxyChatCompletionsShouldReplaceTheUserAndCallMetadataSentByTheClient() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        String incomingPayload = """
            {
               "messages" : [{"role": "user", "content": "Hello"}],
               "user": "email:alice@domain.tld",
               "metadata": {"initiator": "system", "service_detail": "mail.classifier"}
            }""";

        client.proxyChatCompletions(BOB, incomingPayload.getBytes(StandardCharsets.UTF_8)).block();

        verify(postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withRequestBody(equalToJson("""
                {
                   "messages" : [{"role": "user", "content": "Hello"}],
                   "user": "email:bob@domain.tld",
                   "metadata": {"initiator": "user", "service_detail": "mail.scribe"}
                }""")));
    }

    @Test
    void proxyChatCompletionsShouldReplaceNonObjectMetadata() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        String incomingPayload = """
            {"messages": [], "metadata": "not an object"}""";

        client.proxyChatCompletions(BOB, incomingPayload.getBytes(StandardCharsets.UTF_8)).block();

        verify(postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withRequestBody(equalToJson("""
                {
                   "messages" : [],
                   "user": "email:bob@domain.tld",
                   "metadata": {"initiator": "user", "service_detail": "mail.scribe"}
                }""")));
    }

    @Test
    void proxyChatCompletionsShouldRejectInvalidJson() {
        assertThatThrownBy(() -> client.proxyChatCompletions(BOB, "{bad_payload}".getBytes(StandardCharsets.UTF_8)).block())
            .isInstanceOf(IllegalArgumentException.class);

        verify(0, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"messages\": []} trailing-garbage", "{\"messages\": []} {\"messages\": []}", ""})
    void proxyChatCompletionsShouldRejectPayloadsThatAreNotASingleJsonObject(String payload) {
        assertThatThrownBy(() -> client.proxyChatCompletions(BOB, payload.getBytes(StandardCharsets.UTF_8)).block())
            .isInstanceOf(IllegalArgumentException.class);

        verify(0, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT)));
    }

    @Test
    void proxyChatCompletionsShouldAcceptTrailingWhitespaces() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        client.proxyChatCompletions(BOB, "{\"messages\": []} \n\t ".getBytes(StandardCharsets.UTF_8)).block();

        verify(1, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT)));
    }

    @Test
    void proxyChatCompletionsShouldKeepTheExactNumbersSentByTheClient() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        String incomingPayload = """
            {"messages": [], "temperature": 1.0, "metadata": {"threshold": 0.12345678901234567890123456789}}""";

        client.proxyChatCompletions(BOB, incomingPayload.getBytes(StandardCharsets.UTF_8)).block();

        verify(postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withRequestBody(containing("\"temperature\":1.0"))
            .withRequestBody(containing("\"threshold\":0.12345678901234567890123456789")));
    }

    @Test
    void proxyChatCompletionsShouldRejectNonObjectJson() {
        assertThatThrownBy(() -> client.proxyChatCompletions(BOB, "[]".getBytes(StandardCharsets.UTF_8)).block())
            .isInstanceOf(IllegalArgumentException.class);

        verify(0, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT)));
    }

    @Test
    void proxyChatCompletionsShouldReturnExactErrorResponses() {
        String resultBody = """
            {
              "details": "Internal server error..."
            }
            """;

        wireMockRagServerExtension.setChatCompletionResponse(500, resultBody);

        ChatCompletionResult result = client.proxyChatCompletions(BOB, "{\"messages\": []}".getBytes(StandardCharsets.UTF_8)).block();
        String body = new String(result.body(), StandardCharsets.UTF_8);
        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(result.status()).isEqualTo(500);
            softly.assertThat(result.headers().get("Content-Type")).isEqualTo("application/json");
            softly.assertThat(body).isEqualTo(resultBody);
        });
    }
}
