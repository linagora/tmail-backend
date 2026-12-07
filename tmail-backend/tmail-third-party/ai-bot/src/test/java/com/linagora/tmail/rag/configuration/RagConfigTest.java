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
package com.linagora.tmail.rag.configuration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

import java.net.URI;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;
import org.apache.commons.configuration2.PropertiesConfiguration;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.common.chatlanguagemodel.LlmConfig;

import nl.jqno.equalsverifier.EqualsVerifier;

public class RagConfigTest {

    @Test
    public void shouldThrowIllegalArgumentExceptionWhenApiKeyIsNull() {
        Configuration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.ssl.trust.all.certs", "true");

        assertThatThrownBy(() -> RagConfig.from(configuration))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No value for openrag.token parameter was provided.");
    }

    @Test
    public void shouldThrowIllegalArgumentExceptionWhenMissingURL() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.ssl.trust.all.certs", "true");
        configuration.addProperty("openrag.partition.pattern", "{localPart}.twake.{domainName}");

        assertThatThrownBy(() -> RagConfig.from(configuration))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("No value for openrag.url parameter was provided.");
    }

    @Test
    public void shouldThrowRuntimeExceptionWhenUrlFormatIsWorng() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "htp://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.ssl.trust.all.certs", "true");
        configuration.addProperty("openrag.partition.pattern", "{localPart}.twake.{domainName}");

        assertThatThrownBy(() -> RagConfig.from(configuration))
            .isInstanceOf(RuntimeException.class)
            .hasMessageContaining("Invalid RAG API base URL");
    }

    @Test
    public void shouldDefaultToCertificateValidationWhenMissingTrustAllCerts() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.partition.pattern", "{localPart}.twake.{domainName}");
        RagConfig actual = RagConfig.from(configuration);

        assertThat(actual.getTrustAllCertificates()).isFalse();
    }

    @Test
    public void shouldConfigureDefaultPartitionPatternWhenMissingPartitionPatternProperty() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.ssl.trust.all.certs", "true");
        RagConfig actual = RagConfig.from(configuration);

        assertThat(actual.getPartitionPattern()).isEqualTo(RagConfig.DEFAULT_PARTITION_PATTERN);
    }

    @Test
    public void shouldVerifyCorrectConfiguration() throws Exception {
        //Arrange
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.ssl.trust.all.certs", "true");
        configuration.addProperty("openrag.partition.pattern", "{localPart}.twake.{domainName}");

        //act
        RagConfig expected = new RagConfig("fake-token", true, Optional.of(URI.create("https://ragondin.linagora.com").toURL()), "{localPart}.twake.{domainName}");
        RagConfig actual = RagConfig.from(configuration);

        //Assertions
        assertThat(actual).isEqualTo(expected);
    }
    @Test
    public void shouldVerifyPatternContainLocalPartAndDomainName() throws Exception {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.ssl.trust.all.certs", "true");
        configuration.addProperty("openrag.partition.pattern", "{locart}.twake.{domame}");
        assertThatThrownBy(() -> RagConfig.from(configuration)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("The partition pattern must contain either the {workspace} placeholder or both " +
                "{domainName} and {localPart} placeholders. Current pattern: " + configuration.getProperty("openrag.partition.pattern"));
    }

    @Test
    void shouldAcceptWorkspacePartitionPattern() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.partition.pattern", "{workspace}");

        RagConfig actual = RagConfig.from(configuration);

        assertThat(actual.usesWorkspacePartition()).isTrue();
    }

    @Test
    void shouldDefaultWorkspaceAttributeAndFallbackPattern() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.partition.pattern", "{workspace}");

        RagConfig actual = RagConfig.from(configuration);

        assertThat(actual.getPartitionWorkspaceAttribute()).isEqualTo("twakeWorkspaceUrl");
        assertThat(actual.getPartitionFallbackPattern()).isEqualTo(RagConfig.DEFAULT_PARTITION_PATTERN);
    }

    @Test
    void shouldReadWorkspaceAttributeAndFallbackPattern() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.partition.pattern", "{workspace}");
        configuration.addProperty("openrag.partition.fallback.pattern", "{localPart}.{domainName}");
        configuration.addProperty("openrag.partition.workspace.ldap.attribute", "workspaceUrl");

        RagConfig actual = RagConfig.from(configuration);

        assertThat(actual.getPartitionWorkspaceAttribute()).isEqualTo("workspaceUrl");
        assertThat(actual.getPartitionFallbackPattern()).isEqualTo("{localPart}.{domainName}");
    }

    @Test
    void shouldRejectFallbackPatternWithWorkspacePlaceholder() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");
        configuration.addProperty("openrag.partition.pattern", "{workspace}");
        configuration.addProperty("openrag.partition.fallback.pattern", "{workspace}.{localPart}.{domainName}");

        assertThatThrownBy(() -> RagConfig.from(configuration))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("The partition fallback pattern must contain {domainName} and {localPart} placeholders but not {workspace}");
    }

    @Test
    void addressPatternShouldNotUseWorkspacePartition() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", "https://ragondin.linagora.com");
        configuration.addProperty("openrag.token", "fake-token");

        RagConfig actual = RagConfig.from(configuration);

        assertThat(actual.usesWorkspacePartition()).isFalse();
    }
    
    @Test
    void shouldRespectEqualsAndHashCodeContract() {
        EqualsVerifier.simple().forClass(LlmConfig.class).verify();
    }
}