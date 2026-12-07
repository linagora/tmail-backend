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

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * The windows in which the quota service counts what a user consumes, as it names the one that blocks when it refuses.
 */
public enum QuotaWindow {
    SESSION,
    WEEK,
    MONTH,
    YEAR,
    ORGANIZATION,
    BACKGROUND;

    /**
     * The name of the window in the answers of the quota service and of the gateway: {@code session}, {@code week},
     * {@code month}, {@code year}, {@code organization} or {@code background}.
     */
    public String jsonValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<QuotaWindow> fromJsonValue(String jsonValue) {
        return Arrays.stream(values())
            .filter(window -> window.jsonValue().equals(jsonValue))
            .findFirst();
    }
}
