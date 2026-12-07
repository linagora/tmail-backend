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

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;
import org.apache.james.util.DurationParser;

import com.google.common.base.Preconditions;

/**
 * Where the deployment's AI quota service is, in {@code ai.properties}. Optional: with neither its address nor its
 * key, nothing asks it.
 */
public record QuotaServiceConfiguration(URL baseURL, String apiKey, Duration timeout) {
    public static final String URL_PARAMETER_NAME = "quotaService.url";
    public static final String API_KEY_PARAMETER_NAME = "quotaService.apiKey";
    public static final String TIMEOUT_PARAMETER_NAME = "quotaService.timeout";
    public static final String ALLOW_HTTP_URL_PARAMETER_NAME = "quotaService.url.allowHttp";
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMillis(500);

    public QuotaServiceConfiguration {
        Preconditions.checkNotNull(baseURL, "'baseURL' is mandatory");
        Preconditions.checkNotNull(apiKey, "'apiKey' is mandatory");
        Preconditions.checkNotNull(timeout, "'timeout' is mandatory");
        Preconditions.checkArgument(timeout.isPositive(), "%s must be strictly positive", TIMEOUT_PARAMETER_NAME);
    }

    public static Optional<QuotaServiceConfiguration> from(Configuration configuration) {
        Optional<String> url = nonBlank(configuration, URL_PARAMETER_NAME);
        Optional<String> apiKey = nonBlank(configuration, API_KEY_PARAMETER_NAME);
        Preconditions.checkArgument(url.isPresent() == apiKey.isPresent(),
            "%s and %s go together: set both to ask the AI quota service, or none", URL_PARAMETER_NAME, API_KEY_PARAMETER_NAME);

        return url.map(value -> new QuotaServiceConfiguration(
            parseURL(value, configuration.getBoolean(ALLOW_HTTP_URL_PARAMETER_NAME, false)),
            apiKey.orElseThrow(),
            timeout(configuration)));
    }

    private static Optional<String> nonBlank(Configuration configuration, String parameterName) {
        return Optional.ofNullable(configuration.getString(parameterName, null))
            .map(String::trim)
            .filter(value -> !value.isEmpty());
    }

    private static Duration timeout(Configuration configuration) {
        return nonBlank(configuration, TIMEOUT_PARAMETER_NAME)
            .map(value -> DurationParser.parse(value, ChronoUnit.MILLIS))
            .orElse(DEFAULT_TIMEOUT);
    }

    private static URL parseURL(String value, boolean allowHttp) {
        URL url = toURL(value);
        Preconditions.checkArgument(url.getProtocol().equals("https") || (allowHttp && url.getProtocol().equals("http")),
            "%s must be an https URL: the key of the quota service goes to it. Set %s=true to accept http.",
            URL_PARAMETER_NAME, ALLOW_HTTP_URL_PARAMETER_NAME);
        return url;
    }

    private static URL toURL(String value) {
        try {
            return URI.create(value).toURL();
        } catch (MalformedURLException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid " + URL_PARAMETER_NAME + ": " + value, e);
        }
    }
}
