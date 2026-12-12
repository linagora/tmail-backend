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

import org.apache.commons.configuration2.Configuration;

import com.google.common.base.Preconditions;

/** The {@code quotaStates.*} keys of {@code twp.properties}, all optional. */
public record QuotaStatesConfiguration(String exchange, String queue, String deadLetterQueue) {
    private static final String EXCHANGE_PROPERTY = "exchange";
    private static final String QUEUE_PROPERTY = "queue";
    private static final String DEAD_LETTER_QUEUE_PROPERTY = "deadLetterQueue";
    public static final QuotaStatesConfiguration DEFAULT = new QuotaStatesConfiguration("quota", "tmail-quota-states", "tmail-quota-states-dead-letter");

    public static QuotaStatesConfiguration from(Configuration configuration) {
        return new QuotaStatesConfiguration(
            configuration.getString(EXCHANGE_PROPERTY, DEFAULT.exchange()),
            configuration.getString(QUEUE_PROPERTY, DEFAULT.queue()),
            configuration.getString(DEAD_LETTER_QUEUE_PROPERTY, DEFAULT.deadLetterQueue()));
    }

    public QuotaStatesConfiguration {
        Preconditions.checkArgument(exchange != null && !exchange.isBlank(), "'quotaStates.%s' must not be blank", EXCHANGE_PROPERTY);
        Preconditions.checkArgument(queue != null && !queue.isBlank(), "'quotaStates.%s' must not be blank", QUEUE_PROPERTY);
        Preconditions.checkArgument(deadLetterQueue != null && !deadLetterQueue.isBlank(), "'quotaStates.%s' must not be blank", DEAD_LETTER_QUEUE_PROPERTY);
    }
}
