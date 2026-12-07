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

import java.net.URI;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;
import org.apache.james.util.DurationParser;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;

/**
 * Where the quota service of the deployment is, and the key that lets Mail ask it for admission.
 *
 * <p>The settings are read from {@code ai.properties}, as the settings of the gateway are. The quota service is
 * optional: with neither its address nor its key, Mail asks nothing. The timeout is a duration written like the
 * {@code timeout} of the gateway: a number is in seconds, so that the default of 500 ms is written {@code 500ms}.</p>
 */
public record QuotaServiceConfiguration(URI url, String token, Duration timeout) {
    public static final String URL_PARAMETER_NAME = "quota.url";
    public static final String TOKEN_PARAMETER_NAME = "quota.token";
    public static final String TIMEOUT_PARAMETER_NAME = "quota.timeout";
    /**
     * How long Mail waits for the answer of the quota service before it lets the work go on.
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMillis(500);

    public QuotaServiceConfiguration {
        Preconditions.checkNotNull(url);
        Preconditions.checkNotNull(token);
        Preconditions.checkNotNull(timeout);
        Preconditions.checkArgument(timeout.isPositive(), "%s must be positive", TIMEOUT_PARAMETER_NAME);
    }

    /**
     * @return nothing when neither the address nor the key of a quota service is given
     * @throws IllegalArgumentException when only one of them is given, or when a setting is not valid
     */
    public static Optional<QuotaServiceConfiguration> from(Configuration configuration) throws IllegalArgumentException {
        Optional<String> urlParam = nonBlank(configuration.getString(URL_PARAMETER_NAME, null));
        Optional<String> tokenParam = nonBlank(configuration.getString(TOKEN_PARAMETER_NAME, null));
        if (urlParam.isEmpty() && tokenParam.isEmpty()) {
            return Optional.empty();
        }

        URI url = parseUrl(urlParam.orElseThrow(() -> noValueFor(URL_PARAMETER_NAME)));
        String token = tokenParam.orElseThrow(() -> noValueFor(TOKEN_PARAMETER_NAME));
        Duration timeout = nonBlank(configuration.getString(TIMEOUT_PARAMETER_NAME, null))
            .map(QuotaServiceConfiguration::parseTimeout)
            .orElse(DEFAULT_TIMEOUT);

        return Optional.of(new QuotaServiceConfiguration(url, token, timeout));
    }

    private static Optional<String> nonBlank(String value) {
        return Optional.ofNullable(value)
            .map(String::trim)
            .filter(trimmed -> !Strings.isNullOrEmpty(trimmed));
    }

    private static IllegalArgumentException noValueFor(String parameterName) {
        return new IllegalArgumentException("No value for " + parameterName + " parameter was provided.");
    }

    private static URI parseUrl(String value) {
        URI url;
        try {
            url = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid quota service URL (" + URL_PARAMETER_NAME + "): " + value, e);
        }
        Preconditions.checkArgument(("http".equals(url.getScheme()) || "https".equals(url.getScheme())) && url.getHost() != null,
            "Invalid quota service URL (%s): http or https expected, got %s", URL_PARAMETER_NAME, value);
        return url;
    }

    private static Duration parseTimeout(String value) {
        try {
            return DurationParser.parse(value, ChronoUnit.SECONDS);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid quota service timeout (" + TIMEOUT_PARAMETER_NAME + "): " + value, e);
        }
    }
}
