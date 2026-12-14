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

package com.linagora.tmail.rspamd;

import java.time.Duration;
import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.apache.james.rspamd.client.RspamdClientConfiguration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.netty.handler.codec.http.QueryStringEncoder;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

/**
 * Reads the routes of the tmail controller plugin of Rspamd (docker/tmail.lua), shipped in the
 * linagora/rspamd image.
 */
public class RspamdPluginClient {
    public static class PluginNotInstalledException extends RuntimeException {
        public PluginNotInstalledException() {
            super("The tmail plugin of Rspamd is not installed: use the linagora/rspamd image");
        }
    }

    public static class PerUserBayesDisabledException extends RuntimeException {
        public PerUserBayesDisabledException() {
            super("Rspamd does not use per user Bayes: set per_user = true in its Bayes classifier");
        }
    }

    public static final String BAYES_ENDPOINT = "/plugins/tmail/bayes";
    private static final int OK = 200;
    private static final int NOT_FOUND = 404;
    private static final int CONFLICT = 409;

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    @Inject
    public RspamdPluginClient(RspamdClientConfiguration configuration) {
        this.httpClient = HttpClient.create()
            .disableRetry(true)
            .responseTimeout(Duration.ofSeconds(configuration.getTimeout().orElse(RspamdClientConfiguration.DEFAULT_TIMEOUT_IN_SECONDS)))
            .baseUrl(configuration.getUrl().toString())
            .headers(headers -> headers.add("Password", configuration.getPassword()));
        this.objectMapper = new ObjectMapper();
    }

    public Mono<BayesStatistics> bayes(Username username) {
        QueryStringEncoder uri = new QueryStringEncoder(BAYES_ENDPOINT);
        uri.addParam("user", username.asString());

        return httpClient.get()
            .uri(uri.toString())
            .responseSingle((response, body) -> body.asString()
                .defaultIfEmpty("")
                .map(content -> switch (response.status().code()) {
                    case OK -> parseBayes(content);
                    case NOT_FOUND -> throw new PluginNotInstalledException();
                    case CONFLICT -> throw new PerUserBayesDisabledException();
                    default -> throw new IllegalStateException("Rspamd answered " + response.status().code() + ": " + content);
                }));
    }

    private BayesStatistics parseBayes(String content) {
        try {
            JsonNode json = objectMapper.readTree(content);
            return new BayesStatistics(json.path("learns_spam").asLong(),
                json.path("learns_ham").asLong(),
                Optional.of(json.path("min_learns"))
                    .filter(JsonNode::isNumber)
                    .map(JsonNode::asInt));
        } catch (Exception e) {
            throw new IllegalStateException("Unexpected answer of Rspamd: " + content, e);
        }
    }
}
