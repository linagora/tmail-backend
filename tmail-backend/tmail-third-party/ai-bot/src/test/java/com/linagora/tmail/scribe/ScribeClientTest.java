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

import java.nio.charset.StandardCharsets;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.apache.james.core.Username;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.common.chatlanguagemodel.AiService;
import com.linagora.tmail.common.chatlanguagemodel.GatewayAttribution;
import com.linagora.tmail.extension.WireMockAiServerExtension;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class ScribeClientTest {
    private static final String CHAT_COMPLETIONS_ENDPOINT = "/v1/chat/completions";
    private static final GatewayAttribution ALICE_ASKS_SCRIBE = GatewayAttribution.of(AiService.SCRIBE, Username.of("alice@example.org"));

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

        ChatCompletionResult result = client.proxyChatCompletions(ALICE_ASKS_SCRIBE, incomingPayload.getBytes(StandardCharsets.UTF_8)).block();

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
                   "stream": false
                }""")));

        String body = new String(result.body(), StandardCharsets.UTF_8);
        SoftAssertions.assertSoftly(solftly -> {
            solftly.assertThat(result.status()).isEqualTo(200);
            solftly.assertThat(result.headers().get("Content-Type")).isEqualTo("application/json");
            solftly.assertThat(body).isEqualTo(resultBody);
        });
    }

    @Test
    void proxyChatCompletionsShouldAppendTheEndpointToThePathOfScribeUrl() {
        stubFor(post(urlEqualTo("/gateway" + CHAT_COMPLETIONS_ENDPOINT))
            .willReturn(ok("{}")));
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("scribe.url", wireMockRagServerExtension.getBaseUrl() + "/gateway");
        configuration.addProperty("scribe.token", "dummy-token");
        ScribeClient clientBehindAPath = new ScribeClient(ScribeConfiguration.from(configuration));

        clientBehindAPath.proxyChatCompletions(ALICE_ASKS_SCRIBE, """
            {"messages": [{"role": "user", "content": "Translate this text:"}]}""".getBytes(StandardCharsets.UTF_8)).block();

        verify(1, postRequestedFor(urlEqualTo("/gateway" + CHAT_COMPLETIONS_ENDPOINT)));
    }

    @Test
    void proxyChatCompletionsShouldNameTheUserInTheHeader() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        client.proxyChatCompletions(ALICE_ASKS_SCRIBE, """
            {"messages": [{"role": "user", "content": "Translate this text:"}]}""".getBytes(StandardCharsets.UTF_8)).block();

        verify(1, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withHeader("x-litellm-customer-id", equalTo("email:alice@example.org")));
    }

    @Test
    void proxyChatCompletionsShouldReplaceTheUserAndTheServiceTheClientSent() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        client.proxyChatCompletions(ALICE_ASKS_SCRIBE, """
            {
              "messages": [{"role": "user", "content": "Translate this text:"}],
              "user": "email:mallory@example.org",
              "metadata": {
                "service_detail": "mail.classifier",
                "initiator": "system"
              }
            }""".getBytes(StandardCharsets.UTF_8)).block();

        verify(1, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withHeader("x-litellm-customer-id", equalTo("email:alice@example.org"))
            .withRequestBody(equalToJson("""
                {
                  "messages": [{"role": "user", "content": "Translate this text:"}],
                  "metadata": {
                    "service_detail": "mail.scribe",
                    "initiator": "user"
                  }
                }""")));
    }

    @Test
    void proxyChatCompletionsShouldRejectABodyThatIsNotAJsonObject() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        assertThatThrownBy(() -> client.proxyChatCompletions(ALICE_ASKS_SCRIBE, "{bad_payload}".getBytes(StandardCharsets.UTF_8)).block())
            .isInstanceOf(InvalidChatCompletionRequestException.class);
        assertThatThrownBy(() -> client.proxyChatCompletions(ALICE_ASKS_SCRIBE, "[1, 2]".getBytes(StandardCharsets.UTF_8)).block())
            .isInstanceOf(InvalidChatCompletionRequestException.class);
        assertThatThrownBy(() -> client.proxyChatCompletions(ALICE_ASKS_SCRIBE, new byte[0]).block())
            .isInstanceOf(InvalidChatCompletionRequestException.class);

        verify(0, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT)));
    }

    @Test
    void proxyChatCompletionsShouldRelayTheDecimalsOfTheClientWithoutChangingThem() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        client.proxyChatCompletions(ALICE_ASKS_SCRIBE, """
            {
              "messages": [{"role": "user", "content": "Translate this text:"}],
              "temperature": 0.12345678901234567890,
              "top_p": 1.0,
              "frequency_penalty": 1.50,
              "max_tokens": 12345678901234567890
            }""".getBytes(StandardCharsets.UTF_8)).block();

        verify(1, postRequestedFor(urlMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withRequestBody(containing("\"temperature\":0.12345678901234567890"))
            .withRequestBody(containing("\"top_p\":1.0"))
            .withRequestBody(containing("\"frequency_penalty\":1.50"))
            .withRequestBody(containing("\"max_tokens\":12345678901234567890")));
    }

    @Test
    void proxyChatCompletionsShouldReturnExactErrorResponses() {
        String resultBody = """
            {
              "details": "Internal server error..."
            }
            """;

        String incomingPayload = """
            {"messages": [{"role": "user", "content": "Translate this text:"}]}""";

        wireMockRagServerExtension.setChatCompletionResponse(500, resultBody);

        ChatCompletionResult result = client.proxyChatCompletions(ALICE_ASKS_SCRIBE, incomingPayload.getBytes(StandardCharsets.UTF_8)).block();
        String body = new String(result.body(), StandardCharsets.UTF_8);
        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(result.status()).isEqualTo(500);
            softly.assertThat(result.headers().get("Content-Type")).isEqualTo("application/json");
            softly.assertThat(body).isEqualTo(resultBody);
        });
    }

}
