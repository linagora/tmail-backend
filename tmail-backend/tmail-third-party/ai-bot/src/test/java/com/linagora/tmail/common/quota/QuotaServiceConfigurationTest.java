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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.junit.jupiter.api.Test;

class QuotaServiceConfigurationTest {
    private static PropertiesConfiguration configuration(String... keyValues) {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        for (int i = 0; i < keyValues.length; i += 2) {
            configuration.addProperty(keyValues[i], keyValues[i + 1]);
        }
        return configuration;
    }

    @Test
    void fromShouldBeEmptyWithNeitherTheAddressNorTheKey() {
        assertThat(QuotaServiceConfiguration.from(configuration())).isEmpty();
    }

    @Test
    void fromShouldBeEmptyWhenBothAreBlank() {
        assertThat(QuotaServiceConfiguration.from(configuration(
            "quotaService.url", " ",
            "quotaService.apiKey", ""))).isEmpty();
    }

    @Test
    void fromShouldReadTheAddressTheKeyAndTheTimeout() throws Exception {
        assertThat(QuotaServiceConfiguration.from(configuration(
            "quotaService.url", "https://quota.example.org",
            "quotaService.apiKey", "secret",
            "quotaService.timeout", "200ms")))
            .contains(new QuotaServiceConfiguration(URI.create("https://quota.example.org").toURL(), "secret", Duration.ofMillis(200)));
    }

    @Test
    void timeoutShouldDefaultTo500Milliseconds() {
        assertThat(QuotaServiceConfiguration.from(configuration(
            "quotaService.url", "https://quota.example.org",
            "quotaService.apiKey", "secret")))
            .hasValueSatisfying(configuration -> assertThat(configuration.timeout()).isEqualTo(Duration.ofMillis(500)));
    }

    @Test
    void timeoutShouldDefaultToMilliseconds() {
        assertThat(QuotaServiceConfiguration.from(configuration(
            "quotaService.url", "https://quota.example.org",
            "quotaService.apiKey", "secret",
            "quotaService.timeout", "300")))
            .hasValueSatisfying(configuration -> assertThat(configuration.timeout()).isEqualTo(Duration.ofMillis(300)));
    }

    @Test
    void fromShouldRejectAnAddressWithoutKey() {
        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration(
            "quotaService.url", "https://quota.example.org")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fromShouldRejectAKeyWithoutAddress() {
        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration(
            "quotaService.apiKey", "secret")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fromShouldRejectHttpByDefault() {
        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration(
            "quotaService.url", "http://quota.example.org",
            "quotaService.apiKey", "secret")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fromShouldAcceptHttpWhenAllowed() {
        assertThat(QuotaServiceConfiguration.from(configuration(
            "quotaService.url", "http://quota.example.org",
            "quotaService.apiKey", "secret",
            "quotaService.url.allowHttp", "true")))
            .isPresent();
    }

    @Test
    void fromShouldRejectAnInvalidAddress() {
        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration(
            "quotaService.url", "not an url",
            "quotaService.apiKey", "secret")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fromShouldRejectANegativeTimeout() {
        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration(
            "quotaService.url", "https://quota.example.org",
            "quotaService.apiKey", "secret",
            "quotaService.timeout", "0ms")))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
