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
import java.util.Optional;

/**
 * A window of the deployment's AI quota service, as a refusal names it.
 */
public enum QuotaWindow {
    SESSION("session", "your 5-hour session limit of AI usage"),
    WEEK("week", "your weekly limit of AI usage"),
    MONTH("month", "your monthly limit of AI usage"),
    YEAR("year", "your yearly allowance of AI usage"),
    ORGANIZATION("organization", "the AI usage your organization lets you draw on"),
    BACKGROUND("background", "the share of your monthly AI usage kept for background work");

    private final String value;
    private final String englishDescription;

    QuotaWindow(String value, String englishDescription) {
        this.value = value;
        this.englishDescription = englishDescription;
    }

    public static Optional<QuotaWindow> parse(String value) {
        return Arrays.stream(values())
            .filter(window -> window.value.equals(value))
            .findFirst();
    }

    public String value() {
        return value;
    }

    /**
     * What is used up, worded for a user who reads English.
     */
    public String englishDescription() {
        return englishDescription;
    }
}
