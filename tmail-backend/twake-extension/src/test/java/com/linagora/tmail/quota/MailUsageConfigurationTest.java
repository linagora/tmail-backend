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

package com.linagora.tmail.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.junit.jupiter.api.Test;

class MailUsageConfigurationTest {
    @Test
    void shouldDefaultToTheQuotaExchangeAndAOneMinuteWindowWithoutPublishConfirms() {
        assertThat(MailUsageConfiguration.from(new PropertiesConfiguration()))
            .isEqualTo(new MailUsageConfiguration("quota", Duration.ofMinutes(1), false));
    }

    @Test
    void shouldReadAllParameters() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("exchange", "storage");
        configuration.addProperty("window", "30s");
        configuration.addProperty("publishConfirms", "true");

        assertThat(MailUsageConfiguration.from(configuration))
            .isEqualTo(new MailUsageConfiguration("storage", Duration.ofSeconds(30), true));
    }

    @Test
    void shouldRejectABlankExchange() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("exchange", " ");

        assertThatThrownBy(() -> MailUsageConfiguration.from(configuration))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectANegativeWindow() {
        assertThatThrownBy(() -> new MailUsageConfiguration("quota", Duration.ofSeconds(-1), false))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
