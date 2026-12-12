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

package com.linagora.tmail.twp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.apache.james.server.core.configuration.Configuration;
import org.apache.james.server.core.filesystem.FileSystemImpl;
import org.apache.james.utils.PropertiesProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.linagora.tmail.quota.MailUsageConfiguration;
import com.linagora.tmail.quota.QuotaStatesConfiguration;
import com.linagora.tmail.space.SpaceConfiguration;
import com.linagora.tmail.space.SpaceModuleChooserConfiguration;

class TWPExtensionConfigurationTest {
    private static final String FAIL_ON_MISSING_CONFIGURATION = "james.fail.on.missing.configuration";

    @TempDir
    Path workingDirectory;

    private PropertiesProvider testee;

    @BeforeEach
    void setUp() throws Exception {
        Files.createDirectory(workingDirectory.resolve("conf"));
        Configuration.Basic configuration = Configuration.builder()
            .workingDirectory(workingDirectory.toString())
            .build();
        testee = new PropertiesProvider(new FileSystemImpl(configuration.directories()), configuration.configurationPath());
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(FAIL_ON_MISSING_CONFIGURATION);
    }

    @Test
    void shouldBeEmptyWithoutFile() throws Exception {
        assertThat(TWPExtensionConfiguration.space(testee)).isEmpty();
        assertThat(TWPExtensionConfiguration.mailUsage(testee)).isEmpty();
        assertThat(TWPExtensionConfiguration.quotaStates(testee)).isEmpty();
        assertThat(SpaceModuleChooserConfiguration.parse(testee).enabled()).isFalse();
    }

    @Test
    void spaceShouldBeReadFromTwpProperties() throws Exception {
        write("twp.properties", """
            space.enabled=true
            space.exchange=spaces
            space.dns.exchange=admin
            space.retention=7d
            space.teamMailbox.reservedNames=billing,it
            """);

        SpaceConfiguration configuration = SpaceConfiguration.from(TWPExtensionConfiguration.space(testee).orElseThrow());

        assertThat(SpaceModuleChooserConfiguration.parse(testee).enabled()).isTrue();
        assertThat(configuration.spaceExchange()).isEqualTo("spaces");
        assertThat(configuration.dnsExchange()).isEqualTo("admin");
        assertThat(configuration.retention()).isEqualTo(Duration.ofDays(7));
        assertThat(configuration.reservedNames()).contains("billing", "it");
    }

    @Test
    void spaceShouldFallBackToTheDeprecatedSpaceProperties() throws Exception {
        write("twp.properties", "mailUsage.exchange=storage");
        write("space.properties", """
            enabled=true
            space.exchange=spaces
            """);

        assertThat(SpaceModuleChooserConfiguration.parse(testee).enabled()).isTrue();
        assertThat(SpaceConfiguration.from(TWPExtensionConfiguration.space(testee).orElseThrow()).spaceExchange())
            .isEqualTo("spaces");
    }

    @Test
    void twpPropertiesShouldWinOverTheDeprecatedSpaceProperties() throws Exception {
        write("twp.properties", "space.enabled=false");
        write("space.properties", "enabled=true");

        assertThat(SpaceModuleChooserConfiguration.parse(testee).enabled()).isFalse();
    }

    @Test
    void ignoredSpacePropertiesShouldNotBeLoaded() throws Exception {
        write("twp.properties", "space.enabled=true");
        write("space.properties", "space.queue=${env:REMOVED_SPACE_QUEUE}");

        assertThat(SpaceModuleChooserConfiguration.parse(testee).enabled()).isTrue();
    }

    @Test
    void spacePropertiesShouldNotRequireTwpPropertiesWhenFailingOnMissingConfiguration() throws Exception {
        System.setProperty(FAIL_ON_MISSING_CONFIGURATION, "true");
        write("space.properties", "enabled=true");

        assertThat(SpaceModuleChooserConfiguration.parse(testee).enabled()).isTrue();
    }

    @Test
    void twpPropertiesShouldNotRequireSpacePropertiesWhenFailingOnMissingConfiguration() throws Exception {
        System.setProperty(FAIL_ON_MISSING_CONFIGURATION, "true");
        write("twp.properties", "mailUsage.exchange=storage");

        assertThat(SpaceModuleChooserConfiguration.parse(testee).enabled()).isFalse();
    }

    @Test
    void mailUsageShouldBeReadFromTwpProperties() throws Exception {
        write("twp.properties", """
            mailUsage.exchange=storage
            mailUsage.window=30s
            """);

        MailUsageConfiguration configuration = MailUsageConfiguration.from(TWPExtensionConfiguration.mailUsage(testee).orElseThrow());

        assertThat(configuration.exchange()).isEqualTo("storage");
        assertThat(configuration.window()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void quotaStatesShouldBeReadFromTwpProperties() throws Exception {
        write("twp.properties", """
            mailUsage.exchange=storage
            quotaStates.exchange=twake-quota
            quotaStates.queue=states
            quotaStates.deadLetterQueue=states-dead-letter
            """);

        assertThat(QuotaStatesConfiguration.from(TWPExtensionConfiguration.quotaStates(testee).orElseThrow()))
            .isEqualTo(new QuotaStatesConfiguration("twake-quota", "states", "states-dead-letter"));
    }

    private void write(String file, String content) throws Exception {
        Files.writeString(workingDirectory.resolve("conf").resolve(file), content);
    }
}
