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

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import com.linagora.tmail.common.quota.QuotaRefusal;
import com.linagora.tmail.common.quota.QuotaWindow;

class QuotaRefusalTextTest {

    @Test
    void ofShouldNameTheLimitAndGiveTheResetTimeInUtc() {
        QuotaRefusal week = new QuotaRefusal(QuotaWindow.WEEK, Instant.parse("2026-12-13T23:00:00Z"));

        assertThat(QuotaRefusalText.of(week))
            .isEqualTo("I cannot answer this message now. Your weekly AI usage limit is reached. It resets at 2026-12-13 23:00 UTC.");
    }

    @ParameterizedTest
    @CsvSource({
        "2026-12-07T10:30:00Z, 2026-12-07 10:30",
        "2026-12-07T10:30:01Z, 2026-12-07 10:31",
        "2026-12-07T10:30:59Z, 2026-12-07 10:31",
        "2026-12-07T10:59:12Z, 2026-12-07 11:00",
        "2026-12-31T23:59:30Z, 2027-01-01 00:00"})
    void ofShouldRoundTheResetTimeUpToTheMinute(String resetsAt, String expectedTime) {
        QuotaRefusal session = new QuotaRefusal(QuotaWindow.SESSION, Instant.parse(resetsAt));

        assertThat(QuotaRefusalText.of(session))
            .endsWith("It resets at " + expectedTime + " UTC.");
    }

    @ParameterizedTest
    @EnumSource(QuotaWindow.class)
    void ofShouldSayWhichLimitIsReachedForEveryWindow(QuotaWindow window) {
        QuotaRefusal refusal = new QuotaRefusal(window, Instant.parse("2026-12-31T23:00:00Z"));

        assertThat(QuotaRefusalText.of(refusal))
            .startsWith("I cannot answer this message now. Your ")
            .contains(" AI usage limit is reached. ");
    }
}
