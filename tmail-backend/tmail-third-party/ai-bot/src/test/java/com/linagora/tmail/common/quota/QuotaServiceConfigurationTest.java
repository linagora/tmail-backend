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
import java.util.Optional;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QuotaServiceConfigurationTest {

    @Test
    void fromShouldReturnNothingWhenNoQuotaServiceIsConfigured() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("baseURL", "https://chat.lucie.exemple.com");
        configuration.addProperty("apiKey", "demo");

        assertThat(QuotaServiceConfiguration.from(configuration)).isEmpty();
    }

    @Test
    void fromShouldReturnNothingWhenTheSettingsOfTheQuotaServiceAreBlank() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("quota.url", "");
        configuration.addProperty("quota.token", "");

        assertThat(QuotaServiceConfiguration.from(configuration)).isEmpty();
    }

    @Test
    void fromShouldReadTheAddressAndTheTokenAndWaitHalfASecondByDefault() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("quota.url", "http://ai-quota.example.org:8080");
        configuration.addProperty("quota.token", "mail-admission-key");

        assertThat(QuotaServiceConfiguration.from(configuration))
            .isEqualTo(Optional.of(new QuotaServiceConfiguration(
                URI.create("http://ai-quota.example.org:8080"),
                "mail-admission-key",
                Duration.ofMillis(500))));
    }

    @ParameterizedTest
    @CsvSource({
        "1, 1000",
        "800ms, 800",
        "2s, 2000"})
    void fromShouldReadTheTimeoutInSecondsUnlessItGivesAUnit(String value, long expectedMilliseconds) {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("quota.url", "http://ai-quota.example.org:8080");
        configuration.addProperty("quota.token", "mail-admission-key");
        configuration.addProperty("quota.timeout", value);

        assertThat(QuotaServiceConfiguration.from(configuration).orElseThrow().timeout())
            .isEqualTo(Duration.ofMillis(expectedMilliseconds));
    }

    @Test
    void fromShouldRejectAnAddressWithoutToken() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("quota.url", "http://ai-quota.example.org:8080");

        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("No value for quota.token parameter was provided.");
    }

    @Test
    void fromShouldRejectATokenWithoutAddress() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("quota.token", "mail-admission-key");

        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("No value for quota.url parameter was provided.");
    }

    @ParameterizedTest
    @CsvSource({
        "htp://ai-quota.example.org",
        "ai-quota.example.org",
        "not a url"})
    void fromShouldRejectAnAddressThatIsNotAnHttpOrHttpsUrl(String address) {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("quota.url", address);
        configuration.addProperty("quota.token", "mail-admission-key");

        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("quota.url");
    }

    @Test
    void fromShouldRejectATimeoutThatIsNotPositive() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("quota.url", "http://ai-quota.example.org:8080");
        configuration.addProperty("quota.token", "mail-admission-key");
        configuration.addProperty("quota.timeout", "0");

        assertThatThrownBy(() -> QuotaServiceConfiguration.from(configuration))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("quota.timeout");
    }
}
