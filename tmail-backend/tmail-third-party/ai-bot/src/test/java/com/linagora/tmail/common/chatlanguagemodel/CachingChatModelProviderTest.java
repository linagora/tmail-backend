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

package com.linagora.tmail.common.chatlanguagemodel;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.james.core.Username;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.extension.WireMockAiServerExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.output.Response;

class CachingChatModelProviderTest {
    private static final String CHAT_COMPLETIONS_ENDPOINT = "/v1/chat/completions";
    private static final AiCall BOB_CALL = AiCall.bot(Username.of("bob@domain.tld"));
    private static final String FIRST_CHUNK = """
        data: {"id":"1","object":"chat.completion.chunk","created":1,"model":"model","choices":[{"index":0,"delta":{"role":"assistant","content":"ok"},"finish_reason":null}]}

        """;
    private static final String COMPLETE_STREAM = FIRST_CHUNK + """
        data: {"id":"1","object":"chat.completion.chunk","created":1,"model":"model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

        data: [DONE]

        """;
    private static final Duration TIMEOUT = Duration.ofSeconds(1);
    private static final int SINGLE_CALL_IN_FLIGHT = 1;
    private static final int MODEL_CACHE_SIZE = 10;

    @RegisterExtension
    static WireMockAiServerExtension wireMockExtension = new WireMockAiServerExtension();

    private ChatModelProvider chatModelProvider;

    @BeforeEach
    void setUp() throws Exception {
        LlmConfig llmConfig = new LlmConfig("dummy-key", new LlmModel("model"),
            URI.create(wireMockExtension.baseUrl() + "/v1/").toURL(), TIMEOUT, SINGLE_CALL_IN_FLIGHT, MODEL_CACHE_SIZE);
        chatModelProvider = new CachingChatModelProvider(llmConfig, new StreamChatLanguageModelFactory());
    }

    @Test
    void aStreamClosedWithoutDoneShouldFailAndNotHoldItsPermit() throws Exception {
        answerWith(FIRST_CHUNK);
        CompletableFuture<Response<AiMessage>> truncatedCall = generate();

        assertThatThrownBy(() -> truncatedCall.get(10, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(TimeoutException.class);

        answerWith(COMPLETE_STREAM);
        assertThat(generate().get(10, TimeUnit.SECONDS).content().text()).isEqualTo("ok");
    }

    private void answerWith(String body) {
        wireMockExtension.stubFor(post(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "text/event-stream")
                .withBody(body)));
    }

    private CompletableFuture<Response<AiMessage>> generate() {
        CompletableFuture<Response<AiMessage>> response = new CompletableFuture<>();
        chatModelProvider.forCall(BOB_CALL).generate(List.of(UserMessage.from("Hello")), new StreamingResponseHandler<>() {
            @Override
            public void onNext(String token) {
            }

            @Override
            public void onComplete(Response<AiMessage> completeResponse) {
                response.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                response.completeExceptionally(error);
            }
        });
        return response;
    }
}

