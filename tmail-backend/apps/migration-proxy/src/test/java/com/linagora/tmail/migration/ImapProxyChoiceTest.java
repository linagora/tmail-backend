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


package com.linagora.tmail.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.FileNotFoundException;

import org.apache.commons.configuration2.BaseConfiguration;
import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.utils.PropertiesProvider;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.migration.MigrationProxyServer.ImapProxyChoice;

class ImapProxyChoiceTest {
    @Test
    void shouldBeEnabledWhenNotConfigured() throws Exception {
        PropertiesProvider propertiesProvider = mock(PropertiesProvider.class);
        when(propertiesProvider.getConfiguration("migrationproxy")).thenReturn(new BaseConfiguration());

        assertThat(ImapProxyChoice.parse(propertiesProvider)).isEqualTo(ImapProxyChoice.ENABLED);
    }

    @Test
    void shouldBeDisabledWhenExplicitlyDisabled() throws Exception {
        BaseConfiguration configuration = new BaseConfiguration();
        configuration.addProperty("imap.enabled", "false");
        PropertiesProvider propertiesProvider = mock(PropertiesProvider.class);
        when(propertiesProvider.getConfiguration("migrationproxy")).thenReturn(configuration);

        assertThat(ImapProxyChoice.parse(propertiesProvider)).isEqualTo(ImapProxyChoice.DISABLED);
    }

    @Test
    void shouldBeEnabledWhenRequested() throws Exception {
        BaseConfiguration configuration = new BaseConfiguration();
        configuration.addProperty("imap.enabled", "true");
        PropertiesProvider propertiesProvider = mock(PropertiesProvider.class);
        when(propertiesProvider.getConfiguration("migrationproxy")).thenReturn(configuration);

        assertThat(ImapProxyChoice.parse(propertiesProvider)).isEqualTo(ImapProxyChoice.ENABLED);
    }

    @Test
    void shouldBeEnabledWithoutMigrationProxyProperties() throws Exception {
        PropertiesProvider propertiesProvider = mock(PropertiesProvider.class);
        when(propertiesProvider.getConfiguration("migrationproxy")).thenThrow(new FileNotFoundException());

        assertThat(ImapProxyChoice.parse(propertiesProvider)).isEqualTo(ImapProxyChoice.ENABLED);
    }

    @Test
    void shouldFailOnUnreadableMigrationProxyProperties() throws Exception {
        PropertiesProvider propertiesProvider = mock(PropertiesProvider.class);
        when(propertiesProvider.getConfiguration("migrationproxy")).thenThrow(new ConfigurationException("broken"));

        assertThatThrownBy(() -> ImapProxyChoice.parse(propertiesProvider))
            .isInstanceOf(RuntimeException.class);
    }
}
