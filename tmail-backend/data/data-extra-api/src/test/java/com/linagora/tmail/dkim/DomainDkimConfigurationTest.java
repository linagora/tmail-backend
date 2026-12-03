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
 *******************************************************************/

package com.linagora.tmail.dkim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DomainDkimConfigurationTest {
    private static final String KEY = "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----";

    @ParameterizedTest
    @ValueSource(strings = {"s1", "default", "2026-12", "s-1", "s1.eu", "s-1.e-u", "a"})
    void shouldAcceptValidSelectors(String selector) {
        assertThat(new DomainDkimConfiguration(selector, KEY, "PUB").selector()).isEqualTo(selector);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "-s1", "s1-", "s1.eu-", "s1-.eu", "s1.", "s 1", "s1;d=evil.com", "s1._domainkey"})
    void shouldRejectInvalidSelectors(String selector) {
        assertThatThrownBy(() -> new DomainDkimConfiguration(selector, KEY, "PUB"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectTooLongSelectors() {
        assertThat(DomainDkimConfiguration.isValidSelector("a.".repeat(127))).isFalse();
    }

    @Test
    void shouldNotOverflowTheStackOnHugeSelectors() {
        assertThat(DomainDkimConfiguration.isValidSelector("a.".repeat(1_000_000) + "a")).isFalse();
    }

    @Test
    void shouldRejectBlankPrivateKey() {
        assertThatThrownBy(() -> new DomainDkimConfiguration("s1", " ", "PUB"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectBlankPublicKey() {
        assertThatThrownBy(() -> new DomainDkimConfiguration("s1", KEY, " "))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void toStringShouldNotLeakPrivateKey() {
        assertThat(new DomainDkimConfiguration("s1", KEY, "PUB").toString()).doesNotContain("AAAA");
    }
}
