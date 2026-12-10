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

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;
import org.apache.james.util.DurationParser;

import com.google.common.base.Preconditions;

/** The {@code mailUsage.*} keys of {@code twp.properties}, all optional. */
public record MailUsageConfiguration(String exchange, Duration window, boolean publishConfirms) {
    private static final String EXCHANGE_PROPERTY = "exchange";
    private static final String WINDOW_PROPERTY = "window";
    private static final String PUBLISH_CONFIRMS_PROPERTY = "publishConfirms";
    public static final MailUsageConfiguration DEFAULT = new MailUsageConfiguration("quota", Duration.ofMinutes(1), false);

    public static MailUsageConfiguration from(Configuration configuration) {
        return new MailUsageConfiguration(
            configuration.getString(EXCHANGE_PROPERTY, DEFAULT.exchange()),
            Optional.ofNullable(configuration.getString(WINDOW_PROPERTY, null))
                .map(window -> DurationParser.parse(window, ChronoUnit.SECONDS))
                .orElse(DEFAULT.window()),
            configuration.getBoolean(PUBLISH_CONFIRMS_PROPERTY, DEFAULT.publishConfirms()));
    }

    public MailUsageConfiguration {
        Preconditions.checkArgument(!exchange.isBlank(), "'mailUsage.%s' must not be blank", EXCHANGE_PROPERTY);
        Preconditions.checkArgument(!window.isNegative(), "'mailUsage.%s' must not be negative", WINDOW_PROPERTY);
    }
}
