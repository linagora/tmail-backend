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

package com.linagora.tmail.extension;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.linagora.tmail.common.quota.QuotaServiceConfiguration;

/**
 * The quota service of a deployment, as far as Mail uses it: it is asked for admission with {@code POST /v1/admission}.
 */
public class WireMockQuotaServiceExtension extends WireMockExtension {
    public static final String ADMISSION_KEY = "mail-admission-key";

    private static final String ADMISSION_ENDPOINT = "/v1/admission";

    public WireMockQuotaServiceExtension() {
        super(WireMockExtension.extensionOptions()
            .options(wireMockConfig().dynamicPort()));
    }

    /**
     * The settings that point Mail to this quota service.
     */
    public QuotaServiceConfiguration configuration(Duration timeout) {
        return new QuotaServiceConfiguration(URI.create(baseUrl()), ADMISSION_KEY, timeout);
    }

    /**
     * What a quota service that is down looks like to Mail: nobody listens at this address.
     */
    public static URI addressWhereNobodyListens() throws IOException {
        try (ServerSocket freePort = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return URI.create("http://127.0.0.1:" + freePort.getLocalPort());
        }
    }

    public void admits() {
        answers("""
            {"admitted":true,"refusal":null}""");
    }

    /**
     * Refuses as the quota service does: the window that blocks, when it resets, and the seconds to wait.
     */
    public void refuses(String window, String resetsAt, long retryAfterSeconds) {
        answers("""
            {"admitted":false,"refusal":{"window":"%s","resets_at":"%s","retry_after_seconds":%d,"timezone":"Europe/Paris"}}"""
            .formatted(window, resetsAt, retryAfterSeconds));
    }

    public void answers(String body) {
        answers(200, body);
    }

    public void answers(int status, String body) {
        stubFor(post(urlEqualTo(ADMISSION_ENDPOINT))
            .willReturn(json(status, body)));
    }

    public void answersAfter(Duration delay, String body) {
        stubFor(post(urlEqualTo(ADMISSION_ENDPOINT))
            .willReturn(json(200, body)
                .withFixedDelay((int) delay.toMillis())));
    }

    private static ResponseDefinitionBuilder json(int status, String body) {
        return aResponse()
            .withStatus(status)
            .withHeader("Content-Type", "application/json")
            .withBody(body);
    }
}
