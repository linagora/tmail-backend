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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import dev.ai4j.openai4j.OpenAiHttpException;

class GatewayRefusalsTest {
    static final String SESSION_REFUSAL = """
        {
          "error": {
            "message": "AI usage limit reached: session window. It resets at 2026-12-07T10:30:12Z.",
            "type": "ai_quota_exceeded",
            "param": null,
            "code": "429",
            "provider_specific_fields": {
              "window": "session",
              "resets_at": "2026-12-07T10:30:12Z"
            }
          }
        }""";
    static final QuotaRefusal SESSION = new QuotaRefusal(QuotaWindow.SESSION, Instant.parse("2026-12-07T10:30:12Z"));

    @Test
    void parseShouldReadTheTypedError() {
        assertThat(GatewayRefusals.parse(SESSION_REFUSAL)).contains(SESSION);
    }

    @Test
    void parseShouldReadTheReducedFormFromTheMessage() {
        String reduced = """
            {"error": {"message": "AI usage limit reached: month window. It resets at 2027-01-01T00:00:00Z."}}""";

        assertThat(GatewayRefusals.parse(reduced))
            .contains(new QuotaRefusal(QuotaWindow.MONTH, Instant.parse("2027-01-01T00:00:00Z")));
    }

    @Test
    void parseShouldReadTheMessageWhenTheTypedFieldsAreUnknown() {
        String answer = """
            {"error": {"type": "ai_quota_exceeded", "message": "AI usage limit reached: week window. It resets at 2026-12-13T23:00:00Z.",
             "provider_specific_fields": {"window": "eternity", "resets_at": "never"}}}""";

        assertThat(GatewayRefusals.parse(answer))
            .contains(new QuotaRefusal(QuotaWindow.WEEK, Instant.parse("2026-12-13T23:00:00Z")));
    }

    @Test
    void parseShouldIgnoreTheRateLimitOfAProvider() {
        String rateLimit = """
            {"error": {"message": "Rate limit reached for gpt-4o-mini", "type": "requests", "param": null, "code": "rate_limit_exceeded"}}""";

        assertThat(GatewayRefusals.parse(rateLimit)).isEmpty();
    }

    @Test
    void parseShouldIgnoreAnUnknownWindow() {
        String answer = """
            {"error": {"message": "AI usage limit reached: decade window. It resets at 2036-12-07T10:30:12Z."}}""";

        assertThat(GatewayRefusals.parse(answer)).isEmpty();
    }

    @Test
    void parseShouldIgnoreAnInvalidInstant() {
        String answer = """
            {"error": {"message": "AI usage limit reached: session window. It resets at tomorrow."}}""";

        assertThat(GatewayRefusals.parse(answer)).isEmpty();
    }

    @Test
    void parseShouldIgnoreAnswersThatAreNotJson() {
        assertThat(GatewayRefusals.parse("Too many requests")).isEmpty();
    }

    @Test
    void parseShouldIgnoreNull() {
        assertThat(GatewayRefusals.parse(null)).isEmpty();
    }

    @Test
    void recognizeShouldTurnAQuotaRefusalIntoAQuotaExceededException() {
        Throwable recognized = GatewayRefusals.recognize(new OpenAiHttpException(429, SESSION_REFUSAL));

        assertThat(recognized).isInstanceOfSatisfying(AiQuotaExceededException.class, quotaExceeded -> {
            assertThat(quotaExceeded.refusal()).isEqualTo(SESSION);
            assertThat(quotaExceeded.code()).isEqualTo(429);
        });
    }

    @Test
    void recognizeShouldFindAQuotaRefusalInTheCauses() {
        Throwable recognized = GatewayRefusals.recognize(new RuntimeException(new OpenAiHttpException(429, SESSION_REFUSAL)));

        assertThat(recognized).isInstanceOf(AiQuotaExceededException.class);
    }

    @Test
    void recognizeShouldKeepOtherStatuses() {
        OpenAiHttpException error = new OpenAiHttpException(500, SESSION_REFUSAL);

        assertThat(GatewayRefusals.recognize(error)).isSameAs(error);
    }

    @Test
    void recognizeShouldKeepTheRateLimitOfAProvider() {
        OpenAiHttpException error = new OpenAiHttpException(429, """
            {"error": {"message": "Rate limit reached", "type": "requests", "code": "rate_limit_exceeded"}}""");

        assertThat(GatewayRefusals.recognize(error)).isSameAs(error);
    }

    @Test
    void recognizeShouldKeepOtherErrors() {
        IllegalStateException error = new IllegalStateException("boom");

        assertThat(GatewayRefusals.recognize(error)).isSameAs(error);
    }
}
