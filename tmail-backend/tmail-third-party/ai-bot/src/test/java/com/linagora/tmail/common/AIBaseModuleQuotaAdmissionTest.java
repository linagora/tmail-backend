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

package com.linagora.tmail.common;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.linagora.tmail.extension.WireMockQuotaServiceExtension.ADMISSION_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.apache.james.core.Username;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.common.chatlanguagemodel.AiService;
import com.linagora.tmail.common.chatlanguagemodel.GatewayAttribution;
import com.linagora.tmail.common.quota.AdmissionDecision;
import com.linagora.tmail.common.quota.QuotaAdmission;
import com.linagora.tmail.common.quota.QuotaRefusal;
import com.linagora.tmail.common.quota.QuotaWindow;
import com.linagora.tmail.extension.WireMockQuotaServiceExtension;

class AIBaseModuleQuotaAdmissionTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final GatewayAttribution CAROL_MAIL_IS_CLASSIFIED = GatewayAttribution.of(AiService.CLASSIFIER, Username.of("carol@example.org"));

    @RegisterExtension
    static WireMockQuotaServiceExtension quotaService = new WireMockQuotaServiceExtension();

    private QuotaAdmission quotaAdmissionConfiguredBy(PropertiesConfiguration configuration) {
        AIBaseModule module = new AIBaseModule();
        return module.provideQuotaAdmission(module.provideQuotaServiceConfiguration(configuration), new RecordingMetricFactory());
    }

    @Test
    void provideQuotaAdmissionShouldAdmitEverythingWhenNoQuotaServiceIsConfigured() {
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("baseURL", "https://chat.lucie.exemple.com");
        configuration.addProperty("apiKey", "demo");

        assertThat(quotaAdmissionConfiguredBy(configuration).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT))
            .isEqualTo(AdmissionDecision.ADMITTED);
    }

    @Test
    void provideQuotaAdmissionShouldAskTheQuotaServiceThatIsConfigured() {
        quotaService.refuses("year", "2027-03-01T23:00:00Z", 6184800);
        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("quota.url", quotaService.baseUrl());
        configuration.addProperty("quota.token", ADMISSION_KEY);

        assertThat(quotaAdmissionConfiguredBy(configuration).admit(CAROL_MAIL_IS_CLASSIFIED).block(TIMEOUT))
            .isEqualTo(new AdmissionDecision.Refused(new QuotaRefusal(QuotaWindow.YEAR, Instant.parse("2027-03-01T23:00:00Z"))));
        quotaService.verify(postRequestedFor(urlEqualTo("/v1/admission"))
            .withHeader("Authorization", equalTo("Bearer " + ADMISSION_KEY)));
    }
}
