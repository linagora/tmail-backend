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

import static com.linagora.tmail.common.quota.AiQuotaExceededException.TOO_MANY_REQUESTS;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.ai4j.openai4j.OpenAiHttpException;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.output.Response;

/**
 * Tells apart the calls that the AI gateway refuses because a quota is used up: the status 429 with a known window
 * and instant, in an error of type {@code ai_quota_exceeded} or in the fixed wording of its message. Any other error,
 * the rate limit of a provider included, is not a quota refusal.
 */
public final class GatewayRefusals {
    public static final String QUOTA_EXCEEDED_ERROR_TYPE = "ai_quota_exceeded";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Pattern REFUSAL_MESSAGE = Pattern.compile(
        "^AI usage limit reached: (session|week|month|year|organization) window\\. It resets at (\\S+)\\.$");

    private GatewayRefusals() {
    }

    /**
     * Makes the model fail the calls that the gateway refuses for a quota with an {@link AiQuotaExceededException}.
     */
    public static StreamingChatLanguageModel recognizingRefusals(StreamingChatLanguageModel model) {
        return (messages, handler) -> generate(model, messages, handler);
    }

    private static void generate(StreamingChatLanguageModel model, List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler) {
        model.generate(messages, new StreamingResponseHandler<>() {
            @Override
            public void onNext(String token) {
                handler.onNext(token);
            }

            @Override
            public void onComplete(Response<AiMessage> response) {
                handler.onComplete(response);
            }

            @Override
            public void onError(Throwable error) {
                handler.onError(recognize(error));
            }
        });
    }

    /**
     * @return an {@link AiQuotaExceededException} when the error is a quota refusal of the gateway, the error otherwise
     */
    public static Throwable recognize(Throwable error) {
        return causes(error)
            .flatMap(cause -> cause instanceof OpenAiHttpException httpException ? Stream.of(httpException) : Stream.empty())
            .filter(httpException -> !(httpException instanceof AiQuotaExceededException))
            .filter(httpException -> httpException.code() == TOO_MANY_REQUESTS)
            .flatMap(httpException -> parse(httpException.getMessage())
                .map(refusal -> new AiQuotaExceededException(refusal, httpException.getMessage()))
                .stream())
            .<Throwable>map(quotaExceeded -> quotaExceeded)
            .findFirst()
            .orElse(error);
    }

    private static Stream<Throwable> causes(Throwable error) {
        return Stream.iterate(error, cause -> cause != null, Throwable::getCause)
            .limit(10);
    }

    /**
     * @param gatewayAnswer the body of a 429 answered by the gateway
     */
    public static Optional<QuotaRefusal> parse(String gatewayAnswer) {
        return readError(gatewayAnswer)
            .flatMap(error -> fromTypedError(error)
                .or(() -> fromMessage(error.path("message").asText(null))));
    }

    private static Optional<JsonNode> readError(String gatewayAnswer) {
        try {
            return Optional.ofNullable(gatewayAnswer)
                .map(answer -> readTree(answer).path("error"))
                .filter(JsonNode::isObject);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static JsonNode readTree(String answer) {
        try {
            return OBJECT_MAPPER.readTree(answer);
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static Optional<QuotaRefusal> fromTypedError(JsonNode error) {
        return Optional.of(error)
            .filter(node -> QUOTA_EXCEEDED_ERROR_TYPE.equals(node.path("type").asText(null)))
            .map(node -> node.path("provider_specific_fields"))
            .flatMap(fields -> QuotaRefusal.parse(fields.path("window").asText(null), fields.path("resets_at").asText(null)));
    }

    private static Optional<QuotaRefusal> fromMessage(String message) {
        return Optional.ofNullable(message)
            .map(REFUSAL_MESSAGE::matcher)
            .filter(Matcher::matches)
            .flatMap(matcher -> QuotaRefusal.parse(matcher.group(1), matcher.group(2)));
    }
}
