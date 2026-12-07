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
import java.time.format.DateTimeParseException;
import java.util.Optional;

import com.google.common.base.Preconditions;

/**
 * A user has used up a quota: the window that blocks and the instant it resets.
 */
public record QuotaRefusal(QuotaWindow window, Instant resetsAt) {
    public QuotaRefusal {
        Preconditions.checkNotNull(window);
        Preconditions.checkNotNull(resetsAt);
    }

    /**
     * @return the refusal that names {@code window} and {@code resetsAt} as the quota service and the gateway write them,
     *     nothing when the window is not one of theirs or the instant cannot be read
     */
    public static Optional<QuotaRefusal> parse(String window, String resetsAt) {
        return QuotaWindow.fromJsonValue(window)
            .flatMap(knownWindow -> instant(resetsAt)
                .map(instant -> new QuotaRefusal(knownWindow, instant)));
    }

    private static Optional<Instant> instant(String value) {
        try {
            return Optional.of(Instant.parse(value));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /**
     * The message that the gateway gives to a refusal: {@code AI usage limit reached: <window> window. It resets at
     * <instant>.}. Its wording is fixed so that it can be read back, and it is not meant for users.
     */
    public String gatewayMessage() {
        return "AI usage limit reached: " + window.jsonValue() + " window. It resets at " + resetsAt + ".";
    }
}
