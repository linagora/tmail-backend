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

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;

import com.google.common.base.Preconditions;

/**
 * A quota of the deployment's AI quota service is used up: the window that blocks and the instant it resets.
 */
public record QuotaRefusal(QuotaWindow window, Instant resetsAt) {
    private static final DateTimeFormatter ENGLISH_UTC_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'")
        .withZone(ZoneOffset.UTC);

    public QuotaRefusal {
        Preconditions.checkNotNull(window, "'window' is mandatory");
        Preconditions.checkNotNull(resetsAt, "'resetsAt' is mandatory");
    }

    public static Optional<QuotaRefusal> parse(String window, String resetsAt) {
        return QuotaWindow.parse(window)
            .flatMap(parsedWindow -> parseInstant(resetsAt)
                .map(instant -> new QuotaRefusal(parsedWindow, instant)));
    }

    private static Optional<Instant> parseInstant(String instant) {
        try {
            return Optional.of(Instant.parse(instant));
        } catch (DateTimeParseException | NullPointerException e) {
            return Optional.empty();
        }
    }

    /**
     * The wording of the quota service: not meant for users, who should get it in their language and timezone.
     */
    public String description() {
        return "AI usage limit reached: " + window.value() + " window. It resets at " + resetsAt + ".";
    }

    /**
     * For a user whose language and timezone are unknown: in English, and the time in UTC.
     */
    public String englishDescription() {
        return "Sorry, I can not answer: " + window.englishDescription() + " is reached. "
            + "It resets at " + ENGLISH_UTC_FORMAT.format(resetsAt) + ".";
    }
}
