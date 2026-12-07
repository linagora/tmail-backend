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
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Preconditions;

import dev.ai4j.openai4j.OpenAiHttpException;

/**
 * The gateway in front of the models refused a call because its user has used up a quota: the status 429, and the window
 * that blocks and the instant it resets, either in an error of type {@code ai_quota_exceeded} or, on the routes that keep
 * nothing else, in the message of the error, whose wording is fixed.
 *
 * <p>It is an {@link OpenAiHttpException} like the other answers that are not a success: its message is the body the
 * gateway answered.</p>
 */
public class AiQuotaExceededException extends OpenAiHttpException {
    private static final int TOO_MANY_REQUESTS = 429;
    private static final String ERROR_TYPE = "ai_quota_exceeded";
    private static final Pattern FIXED_MESSAGE = Pattern.compile("^AI usage limit reached: (session|week|month|year|organization) window\\. It resets at (\\S+)\\.$");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * @return the refusal that {@code gatewayAnswer} tells, nothing when the answer is not the one that the gateway gives
     *     to a user who has used up a quota (a rate limit of the provider, for instance, is not one)
     */
    public static Optional<AiQuotaExceededException> from(int status, String gatewayAnswer) {
        if (status != TOO_MANY_REQUESTS) {
            return Optional.empty();
        }
        try {
            JsonNode error = MAPPER.readTree(gatewayAnswer).path("error");
            return refusalInFields(error)
                .or(() -> refusalInMessage(error))
                .map(refusal -> new AiQuotaExceededException(gatewayAnswer, refusal));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /**
     * The gateway never refuses background work, so the window {@code background} is not one of a refusal of the gateway.
     */
    private static Optional<QuotaRefusal> refusalInFields(JsonNode error) {
        if (!ERROR_TYPE.equals(error.path("type").asText())) {
            return Optional.empty();
        }
        JsonNode fields = error.path("provider_specific_fields");
        return QuotaRefusal.parse(fields.path("window").asText(), fields.path("resets_at").asText())
            .filter(refusal -> refusal.window() != QuotaWindow.BACKGROUND);
    }

    private static Optional<QuotaRefusal> refusalInMessage(JsonNode error) {
        Matcher message = FIXED_MESSAGE.matcher(error.path("message").asText());
        return message.matches()
            ? QuotaRefusal.parse(message.group(1), message.group(2))
            : Optional.empty();
    }

    private final QuotaRefusal refusal;

    public AiQuotaExceededException(String gatewayAnswer, QuotaRefusal refusal) {
        super(TOO_MANY_REQUESTS, gatewayAnswer);
        Preconditions.checkNotNull(refusal);
        this.refusal = refusal;
    }

    public QuotaRefusal refusal() {
        return refusal;
    }
}
