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

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.linagora.tmail.common.httpclient.AiHttpClientConfiguration;
import com.linagora.tmail.common.httpclient.AiHttpClientFactory;
import com.linagora.tmail.common.quota.AiQuotaExceededException;

import dev.ai4j.openai4j.OpenAiHttpException;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;
import io.netty.buffer.Unpooled;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.client.HttpClient;

/**
 * Streams the answers of the chat completions API of OpenAI, or of any server that implements it (a gateway, for instance).
 *
 * <p>The langchain4j model that this class replaces fixes the user and the headers of all its calls when it is built
 * (langchain4j 0.36.2, openai4j 0.23.0): it cannot name, call after call, the user a shared model works for.
 * Here each call carries its {@link GatewayAttribution}.</p>
 *
 * <p>What the replaced model did is kept: the request (the {@code stream_options} that ask for the token usage and the
 * temperature of 0.7 included), the URL (the base URL, then {@code chat/completions}), the proxy of the JVM, a timeout
 * that bounds the whole call, and {@link OpenAiHttpException} for the answers that are not a success. The answer of the
 * gateway to a user who has used up a quota is an {@link AiQuotaExceededException}, a kind of {@link OpenAiHttpException}
 * that carries the window that blocks and the instant it resets.</p>
 *
 * <p>{@code ServerSentEvents} reads the stream. It refuses a line, or the data of an event, that is too long: the call
 * then fails with an {@link IllegalStateException}. A call that ends before the end of the stream, for that reason or
 * because its timeout is over, cancels its request: the connection is closed, and the rest of the stream is not read.</p>
 */
public class OpenAiCompatibleStreamingChatModel implements AttributedStreamingChatModel {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CHAT_COMPLETIONS_ENDPOINT = "chat/completions";
    private static final double TEMPERATURE = 0.7;
    private static final String END_OF_STREAM = "[DONE]";
    private static final Map<String, FinishReason> FINISH_REASONS = Map.of(
        "stop", FinishReason.STOP,
        "length", FinishReason.LENGTH,
        "content_filter", FinishReason.CONTENT_FILTER);

    private final HttpClient httpClient;
    private final String endpointUrl;
    private final String model;
    private final Duration timeout;

    public OpenAiCompatibleStreamingChatModel(LlmConfig config) {
        String baseUrl = config.getBaseURL().toString();

        this.httpClient = AiHttpClientFactory.create(AiHttpClientConfiguration.from(config))
            .proxyWithSystemProperties();
        this.endpointUrl = (baseUrl.endsWith("/") ? baseUrl : baseUrl + "/") + CHAT_COMPLETIONS_ENDPOINT;
        this.model = config.getLlmModel().modelName();
        this.timeout = config.getTimeout();
    }

    @Override
    public void generate(GatewayAttribution attribution, List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler) {
        Mono.defer(() -> receiveAnswer(attribution, messages, handler))
            .subscribe(handler::onComplete, handler::onError);
    }

    private byte[] requestBody(GatewayAttribution attribution, List<ChatMessage> messages) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", model);
        ArrayNode messagesNode = body.putArray("messages");
        messages.forEach(message -> messagesNode.add(toJson(message)));
        body.put("stream", true);
        body.putObject("stream_options").put("include_usage", true);
        body.put("temperature", TEMPERATURE);
        attribution.applyTo(body);

        try {
            return MAPPER.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write the request to the model API", e);
        }
    }

    private ObjectNode toJson(ChatMessage message) {
        ObjectNode json = MAPPER.createObjectNode();
        return switch (message) {
            case SystemMessage system -> json.put("role", "system").put("content", system.text());
            case UserMessage user when user.hasSingleText() -> json.put("role", "user").put("content", user.singleText());
            case AiMessage ai when ai.text() != null && !ai.hasToolExecutionRequests() -> json.put("role", "assistant").put("content", ai.text());
            default -> throw new IllegalArgumentException("Only messages made of one text can be sent, not a " + message.type() + " message");
        };
    }

    /**
     * The events are handled on the elastic scheduler, not on the event loop of the HTTP client, which the handler could
     * block. The deadline goes through the same queue as the events, so that it never overtakes a token.
     *
     * <p>The deadline ends the stream, as the end of the answer does, and the call fails afterwards if the answer is not
     * complete. It does not fail the stream: {@code takeUntilOther} cancels its source when the other publisher emits,
     * but not when it fails (reactor-core 3.7), and the request would go on, the model answering for nobody.</p>
     */
    private Mono<Response<AiMessage>> receiveAnswer(GatewayAttribution attribution, List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler) {
        Answer answer = new Answer(handler, timeout);
        ServerSentEvents events = new ServerSentEvents();

        return post(attribution, messages)
            .concatMapIterable(events::decode)
            .takeUntilOther(Mono.delay(timeout).doOnNext(elapsed -> answer.timeOut()))
            .publishOn(Schedulers.boundedElastic())
            .doOnNext(answer::accept)
            .takeUntil(data -> answer.isComplete())
            .then(Mono.fromCallable(answer::response));
    }

    private Flux<ByteBuffer> post(GatewayAttribution attribution, List<ChatMessage> messages) {
        byte[] request = requestBody(attribution, messages);

        return httpClient
            .headers(headers -> {
                headers.set("Content-Type", "application/json");
                headers.set("Content-Length", request.length);
                headers.set("Accept", "text/event-stream");
                attribution.headers().forEach(headers::set);
            })
            .post()
            .uri(endpointUrl)
            .send(Mono.just(Unpooled.wrappedBuffer(request)))
            .<ByteBuffer>response((response, content) -> {
                int status = response.status().code();
                if (status < 200 || status >= 300) {
                    return content.aggregate().asString(UTF_8)
                        .defaultIfEmpty("")
                        .flatMap(errorBody -> Mono.<ByteBuffer>error(errorOf(status, errorBody)));
                }
                // the bytes are copied: the buffer of the HTTP client is released as soon as its chunk has been handed over
                return content.asByteArray().map(ByteBuffer::wrap);
            });
    }

    /**
     * The answer of the gateway to a user who has used up a quota says which window blocks and when it resets: it is an
     * {@link AiQuotaExceededException}, so that the user can be told. Any other answer that is not a success is an
     * {@link OpenAiHttpException}.
     */
    private static OpenAiHttpException errorOf(int status, String errorBody) {
        return AiQuotaExceededException.from(status, errorBody)
            .<OpenAiHttpException>map(refusal -> refusal)
            .orElseGet(() -> new OpenAiHttpException(status, errorBody));
    }

    /**
     * What the model has said so far, and how the call finished. Used by one subscriber, one event after the other,
     * except {@link #timeOut()}, which the timer calls.
     */
    private static class Answer {
        private final StreamingResponseHandler<AiMessage> handler;
        private final Duration timeout;
        private final StringBuilder text = new StringBuilder();
        private FinishReason finishReason;
        private TokenUsage tokenUsage;
        private boolean complete = false;
        private volatile boolean timedOut = false;

        Answer(StreamingResponseHandler<AiMessage> handler, Duration timeout) {
            this.handler = handler;
            this.timeout = timeout;
        }

        boolean isComplete() {
            return complete;
        }

        void timeOut() {
            timedOut = true;
        }

        void accept(String data) {
            if (END_OF_STREAM.equals(data)) {
                complete = true;
                return;
            }

            JsonNode event = parse(data);
            failOnError(event);

            JsonNode choice = event.path("choices").path(0);
            streamToken(choice);
            readFinishReason(choice);
            readUsage(event);
        }

        private static void failOnError(JsonNode event) {
            JsonNode error = event.get("error");
            if (error != null && !error.isNull()) {
                throw new IllegalStateException("The model API reported an error: " + error.path("message").asText(error.toString()));
            }
        }

        private void streamToken(JsonNode choice) {
            String token = choice.path("delta").path("content").asText("");
            if (!token.isEmpty()) {
                text.append(token);
                handler.onNext(token);
            }
        }

        private void readFinishReason(JsonNode choice) {
            String reason = choice.path("finish_reason").asText(null);
            if (reason != null) {
                finishReason = FINISH_REASONS.getOrDefault(reason, FinishReason.OTHER);
            }
        }

        private void readUsage(JsonNode event) {
            JsonNode usage = event.get("usage");
            if (usage != null && usage.isObject()) {
                tokenUsage = new TokenUsage(
                    usage.path("prompt_tokens").asInt(),
                    usage.path("completion_tokens").asInt(),
                    usage.path("total_tokens").asInt());
            }
        }

        Response<AiMessage> response() throws IOException, TimeoutException {
            if (complete) {
                return Response.from(AiMessage.from(text.toString()), tokenUsage, finishReason);
            }
            if (timedOut) {
                throw new TimeoutException("The model API did not complete its answer within " + timeout);
            }
            throw new IOException("The model API closed the stream before the answer was complete");
        }

        private static JsonNode parse(String data) {
            try {
                return MAPPER.readTree(data);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("The model API sent an event that is not JSON", e);
            }
        }
    }
}
