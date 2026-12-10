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

public record QuotaStatesConfiguration(String exchange, String queue, String deadLetterQueue) {
    public static final QuotaStatesConfiguration DEFAULT = new QuotaStatesConfiguration("quota", "tmail-quota-states", "tmail-quota-states-dead-letter");

    public static QuotaStatesConfiguration from(Configuration configuration) {
        return new QuotaStatesConfiguration(
            configuration.getString("exchange", DEFAULT.exchange()),
            configuration.getString("queue", DEFAULT.queue()),
            configuration.getString("deadLetterQueue", DEFAULT.deadLetterQueue()));
    }

    public QuotaStatesConfiguration {
        Preconditions.checkArgument(exchange != null && !exchange.isBlank(), "'exchange' must not be blank");
        Preconditions.checkArgument(queue != null && !queue.isBlank(), "'queue' must not be blank");
        Preconditions.checkArgument(deadLetterQueue != null && !deadLetterQueue.isBlank(), "'deadLetterQueue' must not be blank");
    }
}
