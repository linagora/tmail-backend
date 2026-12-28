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

package com.linagora.tmail.migration.core;

import java.util.concurrent.atomic.AtomicInteger;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

/**
 * Counts the failed authentications of a client connection. Each attempt is replayed on a new backend
 * connection, so the limit a backend sets per connection never triggers: the proxy has to enforce its own.
 */
public class AuthenticationFailures {
    // Same limit as the James IMAP and SMTP servers
    public static final int MAX_AUTHENTICATION_FAILURES = 3;

    private static final AttributeKey<AtomicInteger> FAILURES =
        AttributeKey.valueOf(AuthenticationFailures.class, "FAILURES");

    /**
     * @return whether the limit is reached: the client connection must then be closed
     */
    public static boolean record(Channel clientChannel) {
        return counter(clientChannel).incrementAndGet() >= MAX_AUTHENTICATION_FAILURES;
    }

    public static boolean limitReached(Channel clientChannel) {
        return counter(clientChannel).get() >= MAX_AUTHENTICATION_FAILURES;
    }

    private static AtomicInteger counter(Channel clientChannel) {
        clientChannel.attr(FAILURES).setIfAbsent(new AtomicInteger());
        return clientChannel.attr(FAILURES).get();
    }

    private AuthenticationFailures() {
    }
}
