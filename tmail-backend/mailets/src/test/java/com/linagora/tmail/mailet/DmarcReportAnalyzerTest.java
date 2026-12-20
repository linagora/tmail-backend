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

package com.linagora.tmail.mailet;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DmarcReportAnalyzerTest {
    @Test
    void shouldRecognizeDmarcSubjects() {
        assertThat(DmarcReportAnalyzer.isDmarcSubject("Report Domain: example.com Submitter: google.com Report-ID: 123")).isTrue();
        assertThat(DmarcReportAnalyzer.isDmarcSubject("FW: report  DOMAIN:x submitter:")).isTrue();
        assertThat(DmarcReportAnalyzer.isDmarcSubject("Report Domain: a Report Domain: b Submitter: c")).isTrue();
    }

    @Test
    void shouldRejectOtherSubjects() {
        assertThat(DmarcReportAnalyzer.isDmarcSubject("Report Domain:Submitter:")).isFalse();
        assertThat(DmarcReportAnalyzer.isDmarcSubject("Report Domain: example.com\r\nSubmitter: google.com")).isFalse();
        assertThat(DmarcReportAnalyzer.isDmarcSubject("Submitter: google.com Report Domain: example.com")).isFalse();
        assertThat(DmarcReportAnalyzer.isDmarcSubject("Report Domain: example.com")).isFalse();
        assertThat(DmarcReportAnalyzer.isDmarcSubject("Report Domain:")).isFalse();
        assertThat(DmarcReportAnalyzer.isDmarcSubject("")).isFalse();
    }

    @Test
    @Timeout(10)
    void shouldBeLinearForManyReportDomainsWithoutSubmitter() {
        String subject = "Report Domain: ".repeat(50_000);

        long start = System.nanoTime();
        assertThat(DmarcReportAnalyzer.isDmarcSubject(subject)).isFalse();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
    }
}
