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
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.linagora.tmail.extension.WireMockAiServerExtension.API_KEY;
import static com.linagora.tmail.extension.WireMockAiServerExtension.MODEL;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import org.apache.james.core.Username;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.linagora.tmail.common.quota.AiQuotaExceededException;
import com.linagora.tmail.common.quota.QuotaRefusal;
import com.linagora.tmail.common.quota.QuotaWindow;
import com.linagora.tmail.extension.WireMockAiServerExtension;

import dev.ai4j.openai4j.OpenAiHttpException;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.Response;

class OpenAiCompatibleStreamingChatModelTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Duration TIME_TO_CLOSE_THE_CONNECTION = Duration.ofSeconds(10);
    private static final GatewayAttribution ALICE_ASKS_FOR_A_SUGGESTION = GatewayAttribution.of(AiService.SUGGESTION, Username.of("alice@example.org"));
    private static final List<ChatMessage> MESSAGES = List.of(new SystemMessage("You write mails."), new UserMessage("Say hello."));

    @RegisterExtension
    static WireMockAiServerExtension wireMock = new WireMockAiServerExtension();

    static class RecordingHandler implements StreamingResponseHandler<AiMessage> {
        final List<String> tokens = new CopyOnWriteArrayList<>();
        final CompletableFuture<Response<AiMessage>> completion = new CompletableFuture<>();

        @Override
        public void onNext(String token) {
            tokens.add(token);
        }

        @Override
        public void onComplete(Response<AiMessage> response) {
            completion.complete(response);
        }

        @Override
        public void onError(Throwable error) {
            completion.completeExceptionally(error);
        }

        Response<AiMessage> await() throws Exception {
            return completion.get(30, TimeUnit.SECONDS);
        }
    }

    private RecordingHandler generate(GatewayAttribution attribution, Duration timeout) {
        return generate(attribution, wireMock.llmConfig(timeout));
    }

    private RecordingHandler generate(GatewayAttribution attribution, LlmConfig config) {
        RecordingHandler handler = new RecordingHandler();
        new OpenAiCompatibleStreamingChatModel(config).generate(attribution, MESSAGES, handler);
        return handler;
    }

    private void stubTheServerStreaming(String eventStream) {
        wireMock.stubFor(post(urlPathMatching("/v1/chat/completions"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "text/event-stream")
                .withBody(eventStream)));
    }

    private void assertThatTheCallFailsWhenTheServerStreams(String eventStream, String expectedMessage) {
        stubTheServerStreaming(eventStream);

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT);

        assertThatThrownBy(handler::await)
            .isInstanceOf(ExecutionException.class)
            .hasMessageContaining(expectedMessage);
    }

    @Test
    void generateShouldStreamTheTokensThenCompleteWithTheWholeAnswer() throws Exception {
        wireMock.setStreamingChatCompletionResponse("Hello", " world");

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT);
        Response<AiMessage> response = handler.await();

        assertThat(handler.tokens).containsExactly("Hello", " world");
        assertThat(response.content().text()).isEqualTo("Hello world");
        assertThat(response.finishReason()).isEqualTo(FinishReason.STOP);
        assertThat(response.tokenUsage().inputTokenCount()).isEqualTo(10);
        assertThat(response.tokenUsage().outputTokenCount()).isEqualTo(5);
        assertThat(response.tokenUsage().totalTokenCount()).isEqualTo(15);
    }

    @Test
    void generateShouldSendTheMessagesAndNameTheUserAndTheService() throws Exception {
        wireMock.setStreamingChatCompletionResponse("Hello");

        generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT).await();

        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/chat/completions"))
            .withHeader("Authorization", equalTo("Bearer " + API_KEY))
            .withHeader("Content-Type", containing("application/json"))
            .withHeader("Accept", equalTo("text/event-stream"))
            .withHeader("x-litellm-customer-id", equalTo("email:alice@example.org"))
            .withRequestBody(equalToJson("""
                {
                  "model": "%s",
                  "stream": true,
                  "stream_options": {"include_usage": true},
                  "temperature": 0.7,
                  "messages": [
                    {"role": "system", "content": "You write mails."},
                    {"role": "user", "content": "Say hello."}
                  ],
                  "metadata": {
                    "service_detail": "mail.suggestion",
                    "initiator": "user"
                  }
                }""".formatted(MODEL))));
    }

    @Test
    void generateShouldNameTheUserInTheBodyWhenTheHeaderCannotCarryTheAddress() throws Exception {
        wireMock.setStreamingChatCompletionResponse("Hello");

        generate(GatewayAttribution.of(AiService.BOT, Username.of("josé@example.org")), TIMEOUT).await();

        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/chat/completions"))
            .withHeader("x-litellm-customer-id", absent())
            .withRequestBody(equalToJson("""
                {
                  "model": "%s",
                  "stream": true,
                  "stream_options": {"include_usage": true},
                  "temperature": 0.7,
                  "messages": [
                    {"role": "system", "content": "You write mails."},
                    {"role": "user", "content": "Say hello."}
                  ],
                  "user": "email:josé@example.org",
                  "metadata": {
                    "service_detail": "mail.bot",
                    "initiator": "user"
                  }
                }""".formatted(MODEL))));
    }

    @Test
    void generateShouldRebuildTheEventsAndTheCharactersThatAreSplitAcrossChunks() throws Exception {
        ResponseDefinitionBuilder answer = WireMockAiServerExtension.streamingChatCompletion("Héllo", " wörld");
        int oneChunkPerByte = answer.build().getByteBody().length;
        wireMock.stubFor(post(urlPathMatching("/v1/chat/completions"))
            .willReturn(answer.withChunkedDribbleDelay(oneChunkPerByte, oneChunkPerByte)));

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT);

        assertThat(handler.await().content().text()).isEqualTo("Héllo wörld");
        assertThat(handler.tokens).containsExactly("Héllo", " wörld");
    }

    @Test
    void generateShouldFailWithTheStatusAndTheBodyOfAnErrorResponse() {
        wireMock.setChatCompletionResponse(429, """
            {"error": {"message": "Quota exceeded"}}""");

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT);

        assertThatThrownBy(handler::await)
            .isInstanceOf(ExecutionException.class)
            .cause()
            .isInstanceOfSatisfying(OpenAiHttpException.class, error -> {
                assertThat(error.code()).isEqualTo(429);
                assertThat(error).hasMessageContaining("Quota exceeded");
            });
        assertThat(handler.tokens).isEmpty();
    }

    /**
     * One refusal for each window that a refusal of the gateway can name, with when it resets and the seconds to wait.
     */
    static Stream<Arguments> refusalsOfTheGateway() {
        return Stream.of(
            Arguments.of("session", "2026-12-07T10:30:12Z", 7212L, new QuotaRefusal(QuotaWindow.SESSION, Instant.parse("2026-12-07T10:30:12Z"))),
            Arguments.of("week", "2026-12-13T23:00:00Z", 291600L, new QuotaRefusal(QuotaWindow.WEEK, Instant.parse("2026-12-13T23:00:00Z"))),
            Arguments.of("month", "2026-12-31T23:00:00Z", 1000800L, new QuotaRefusal(QuotaWindow.MONTH, Instant.parse("2026-12-31T23:00:00Z"))),
            Arguments.of("year", "2027-03-01T23:00:00Z", 6184800L, new QuotaRefusal(QuotaWindow.YEAR, Instant.parse("2027-03-01T23:00:00Z"))),
            Arguments.of("organization", "2026-12-31T23:00:00Z", 1000800L, new QuotaRefusal(QuotaWindow.ORGANIZATION, Instant.parse("2026-12-31T23:00:00Z"))));
    }

    @ParameterizedTest
    @MethodSource("refusalsOfTheGateway")
    void generateShouldFailWithTheWindowAndTheResetTimeWhenTheGatewayRefusesForAQuota(String window, String resetsAt, long retryAfterSeconds, QuotaRefusal expectedRefusal) {
        wireMock.setQuotaRefusalResponse(window, resetsAt, retryAfterSeconds);

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT);

        assertThatThrownBy(handler::await)
            .isInstanceOf(ExecutionException.class)
            .cause()
            .isInstanceOfSatisfying(AiQuotaExceededException.class, error -> {
                assertThat(error.refusal()).isEqualTo(expectedRefusal);
                assertThat(error.code()).isEqualTo(429);
                assertThat(error).hasMessageContaining("AI usage limit reached: " + window + " window");
            });
        assertThat(handler.tokens).isEmpty();
    }

    /**
     * Some routes of the gateway keep only the message of the refusal, whose wording is fixed: the window and the instant
     * are read from it.
     */
    static Stream<String> refusalsThatKeepOnlyTheMessage() {
        return Stream.of("""
            {"error":{"message":"AI usage limit reached: week window. It resets at 2026-12-13T23:00:00Z."}}""",
            """
            {"error":{"message":"AI usage limit reached: week window. It resets at 2026-12-13T23:00:00Z.","type":"ai_quota_exceeded","param":null,"code":"429"}}""");
    }

    @ParameterizedTest
    @MethodSource("refusalsThatKeepOnlyTheMessage")
    void generateShouldReadTheWindowAndTheResetTimeFromTheMessageWhenTheGatewayKeepsNothingElse(String body) {
        wireMock.setChatCompletionResponse(429, body);

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT);

        assertThatThrownBy(handler::await)
            .isInstanceOf(ExecutionException.class)
            .cause()
            .isInstanceOfSatisfying(AiQuotaExceededException.class, error ->
                assertThat(error.refusal()).isEqualTo(new QuotaRefusal(QuotaWindow.WEEK, Instant.parse("2026-12-13T23:00:00Z"))));
    }

    static Stream<Arguments> answersThatAreNotAQuotaRefusalOfTheGateway() {
        return Stream.of(
            Arguments.of(429, """
                {"error":{"message":"Rate limit reached","type":"rate_limit_exceeded"}}"""),
            Arguments.of(429, """
                {"error":{"message":"AI usage limit reached","type":"ai_quota_exceeded","provider_specific_fields":{"window":"quarter","resets_at":"2026-12-31T23:00:00Z"}}}"""),
            Arguments.of(429, """
                {"error":{"message":"AI usage limit reached","type":"ai_quota_exceeded","provider_specific_fields":{"window":"week","resets_at":"tomorrow"}}}"""),
            Arguments.of(429, """
                {"error":{"message":"AI usage limit reached","type":"ai_quota_exceeded"}}"""),
            Arguments.of(429, "not json"),
            // the gateway never refuses background work: that window is only in the answers of the admission
            Arguments.of(429, """
                {"error":{"message":"AI usage limit reached: background window. It resets at 2026-12-31T23:00:00Z.","type":"ai_quota_exceeded","param":null,"code":"429","provider_specific_fields":{"window":"background","resets_at":"2026-12-31T23:00:00Z"}}}"""),
            Arguments.of(500, """
                {"error":{"message":"AI usage limit reached","type":"ai_quota_exceeded","provider_specific_fields":{"window":"week","resets_at":"2026-12-13T23:00:00Z"}}}"""));
    }

    @ParameterizedTest
    @MethodSource("answersThatAreNotAQuotaRefusalOfTheGateway")
    void generateShouldFailWithAPlainErrorWhenTheAnswerIsNotAQuotaRefusalOfTheGateway(int status, String body) {
        wireMock.setChatCompletionResponse(status, body);

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT);

        assertThatThrownBy(handler::await)
            .isInstanceOf(ExecutionException.class)
            .cause()
            .isInstanceOfSatisfying(OpenAiHttpException.class, error -> {
                assertThat(error).isNotInstanceOf(AiQuotaExceededException.class);
                assertThat(error.code()).isEqualTo(status);
            });
    }

    @Test
    void generateShouldFailWhenTheStreamReportsAnError() {
        assertThatTheCallFailsWhenTheServerStreams("""
            data: {"choices": [{"index": 0, "delta": {"content": "Hel"}, "finish_reason": null}]}

            data: {"error": {"message": "The upstream model failed"}}

            """, "The upstream model failed");
    }

    @Test
    void generateShouldFailWhenTheStreamEndsBeforeTheAnswerIsComplete() {
        assertThatTheCallFailsWhenTheServerStreams("""
            data: {"choices": [{"index": 0, "delta": {"content": "Hel"}, "finish_reason": null}]}

            """, "before the answer was complete");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "\r"})
    void generateShouldReadTheEventsWhateverTheEndOfTheirLines(String lineEnd) throws Exception {
        stubTheServerStreaming(new String(WireMockAiServerExtension.streamingChatCompletion("Hello", " world").build().getByteBody(), UTF_8)
            .replace("\n", lineEnd));

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, TIMEOUT);

        assertThat(handler.await().content().text()).isEqualTo("Hello world");
        assertThat(handler.tokens).containsExactly("Hello", " world");
    }

    @Test
    void generateShouldFailWhenALineOfTheStreamIsTooLong() {
        assertThatTheCallFailsWhenTheServerStreams("data: " + "x".repeat(2 * 1024 * 1024), "a line of more than");
    }

    @Test
    void generateShouldFailWhenTheDataOfAnEventIsTooLong() {
        String lineOfTheEvent = "data: " + "x".repeat(100_000) + "\n";

        assertThatTheCallFailsWhenTheServerStreams(lineOfTheEvent.repeat(30), "an event of more than");
    }

    @Test
    void generateShouldFailWhenTheModelDoesNotAnswerInTime() {
        wireMock.stubFor(post(urlPathMatching("/v1/chat/completions"))
            .willReturn(WireMockAiServerExtension.streamingChatCompletion("Hello")
                .withFixedDelay(3000)));

        RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, Duration.ofMillis(300));

        assertThatThrownBy(handler::await)
            .isInstanceOf(ExecutionException.class)
            .cause()
            .isInstanceOf(TimeoutException.class);
    }

    @Test
    void generateShouldCloseTheConnectionWhenTheModelDoesNotAnswerInTime() throws Exception {
        try (EndlessStreamServer server = EndlessStreamServer.slowEvents()) {
            RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, server.llmConfig(Duration.ofMillis(500)));

            assertThatThrownBy(handler::await)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(TimeoutException.class);
            assertThat(server.awaitClientLeft(TIME_TO_CLOSE_THE_CONNECTION)).isTrue();
        }
    }

    @Test
    void generateShouldCloseTheConnectionWhenALineOfTheStreamIsTooLong() throws Exception {
        try (EndlessStreamServer server = EndlessStreamServer.lineThatNeverEnds()) {
            RecordingHandler handler = generate(ALICE_ASKS_FOR_A_SUGGESTION, server.llmConfig(TIMEOUT));

            assertThatThrownBy(handler::await)
                .isInstanceOf(ExecutionException.class)
                .hasMessageContaining("a line of more than");
            assertThat(server.awaitClientLeft(TIME_TO_CLOSE_THE_CONNECTION)).isTrue();
        }
    }

    @Test
    void generateShouldSendTheTextOfTheSystemTheUserAndTheAssistantMessages() throws Exception {
        wireMock.setStreamingChatCompletionResponse("Hello");
        RecordingHandler handler = new RecordingHandler();

        new OpenAiCompatibleStreamingChatModel(wireMock.llmConfig(TIMEOUT)).generate(ALICE_ASKS_FOR_A_SUGGESTION,
            List.of(new SystemMessage("You write mails."), new UserMessage("Say hello."), AiMessage.from("Hello!"), new UserMessage("Again.")),
            handler);
        handler.await();

        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/chat/completions"))
            .withRequestBody(equalToJson("""
                {
                  "messages": [
                    {"role": "system", "content": "You write mails."},
                    {"role": "user", "content": "Say hello."},
                    {"role": "assistant", "content": "Hello!"},
                    {"role": "user", "content": "Again."}
                  ]
                }""", false, true)));
    }

    @Test
    void generateShouldReportAMessageThatIsNotTextToTheHandlerAndSendNothing() {
        RecordingHandler handler = new RecordingHandler();

        new OpenAiCompatibleStreamingChatModel(wireMock.llmConfig(TIMEOUT)).generate(ALICE_ASKS_FOR_A_SUGGESTION,
            List.of(ToolExecutionResultMessage.from("call-1", "search", "no result")),
            handler);

        assertThatThrownBy(handler::await)
            .isInstanceOf(ExecutionException.class)
            .cause()
            .isInstanceOf(IllegalArgumentException.class);
        wireMock.verify(0, postRequestedFor(urlEqualTo("/v1/chat/completions")));
    }
}
