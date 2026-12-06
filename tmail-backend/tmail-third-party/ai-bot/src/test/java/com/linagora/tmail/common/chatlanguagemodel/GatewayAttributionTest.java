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

package com.linagora.tmail.common.chatlanguagemodel;

import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Stream;

import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

class GatewayAttributionTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Username ALICE = Username.of("alice@example.org");

    static Stream<Arguments> services() {
        return Stream.of(
            Arguments.of(AiService.CLASSIFIER, "mail.classifier", "system"),
            Arguments.of(AiService.SUGGESTION, "mail.suggestion", "user"),
            Arguments.of(AiService.SCRIBE, "mail.scribe", "user"),
            Arguments.of(AiService.BOT, "mail.bot", "user"));
    }

    @Test
    void headersShouldNameTheUserAsAnEmailTypedIdentifier() {
        assertThat(GatewayAttribution.of(AiService.SUGGESTION, ALICE).headers())
            .isEqualTo(Map.of("x-litellm-customer-id", "email:alice@example.org"));
    }

    @Test
    void headersShouldNameTheSenderOfAMailByItsAddress() throws Exception {
        assertThat(GatewayAttribution.of(AiService.BOT, new MailAddress("bob@example.org")).headers())
            .isEqualTo(Map.of("x-litellm-customer-id", "email:bob@example.org"));
    }

    @ParameterizedTest
    @MethodSource("services")
    void applyToShouldPutTheServiceDetailAndTheInitiatorInTheMetadata(AiService service, String serviceDetail, String initiator) {
        ObjectNode body = GatewayAttribution.of(service, ALICE).applyTo(MAPPER.createObjectNode());

        assertThatJson(body.toString()).isEqualTo("""
            {
              "metadata": {
                "service_detail": "%s",
                "initiator": "%s"
              }
            }""".formatted(serviceDetail, initiator));
    }

    @Test
    void applyToShouldReplaceTheUserAndTheServiceTheClientSentAndKeepTheRest() throws Exception {
        ObjectNode body = (ObjectNode) MAPPER.readTree("""
            {
              "user": "email:mallory@example.org",
              "messages": [{"role": "user", "content": "Translate this text"}],
              "metadata": {
                "service_detail": "mail.classifier",
                "initiator": "system",
                "action": "translate"
              }
            }""");

        GatewayAttribution.of(AiService.SCRIBE, ALICE).applyTo(body);

        assertThatJson(body.toString()).isEqualTo("""
            {
              "messages": [{"role": "user", "content": "Translate this text"}],
              "metadata": {
                "service_detail": "mail.scribe",
                "initiator": "user",
                "action": "translate"
              }
            }""");
    }

    @Test
    void applyToShouldReplaceAMetadataThatIsNotAnObject() throws Exception {
        ObjectNode body = (ObjectNode) MAPPER.readTree("""
            {"metadata": "mail.classifier"}""");

        GatewayAttribution.of(AiService.SCRIBE, ALICE).applyTo(body);

        assertThatJson(body.toString()).isEqualTo("""
            {
              "metadata": {
                "service_detail": "mail.scribe",
                "initiator": "user"
              }
            }""");
    }

    @ParameterizedTest
    @ValueSource(strings = {"josé@example.org", "jane doe@example.org", "jane\u0007@example.org"})
    void anAddressThatAHeaderCannotCarryShouldBeNamedInTheUserFieldOfTheBody(String address) {
        GatewayAttribution attribution = new GatewayAttribution(AiService.SUGGESTION, address);

        assertThat(attribution.headers()).isEmpty();
        ObjectNode body = attribution.applyTo(MAPPER.createObjectNode());
        assertThat(body.get("user").asText()).isEqualTo("email:" + address);
        assertThat(body.get("metadata").get("service_detail").asText()).isEqualTo("mail.suggestion");
    }
}
