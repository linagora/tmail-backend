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

package com.linagora.tmail.aibotreplier;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

import com.linagora.tmail.common.quota.QuotaRefusal;
import com.linagora.tmail.common.quota.QuotaWindow;

/**
 * What the bot tells the sender whose quota is used up. The bot knows neither the language nor the timezone of the
 * sender: the text is in English and the reset time is in UTC.
 */
final class QuotaRefusalText {
    private static final DateTimeFormatter RESET_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
        .withZone(ZoneOffset.UTC);

    static String of(QuotaRefusal refusal) {
        return "I cannot answer this message now. Your " + limitName(refusal.window()) + " AI usage limit is reached. "
            + "It resets at " + RESET_TIME_FORMAT.format(roundedUpToTheMinute(refusal.resetsAt())) + ".";
    }

    private static String limitName(QuotaWindow window) {
        return switch (window) {
            case SESSION -> "5-hour session";
            case WEEK -> "weekly";
            case MONTH -> "monthly";
            case YEAR -> "yearly";
            case ORGANIZATION -> "organization";
            case BACKGROUND -> "background";
        };
    }

    /**
     * The quota service resets to the second, the sender reads minutes: a time earlier than the reset would send the sender
     * back to a refusal.
     */
    private static Instant roundedUpToTheMinute(Instant instant) {
        Instant minute = instant.truncatedTo(ChronoUnit.MINUTES);
        return minute.equals(instant) ? instant : minute.plus(1, ChronoUnit.MINUTES);
    }

    private QuotaRefusalText() {
    }
}
