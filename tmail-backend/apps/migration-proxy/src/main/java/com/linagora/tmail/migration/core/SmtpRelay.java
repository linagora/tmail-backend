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

import java.util.Arrays;
import java.util.Optional;
import java.util.stream.Collectors;

import org.apache.james.util.Host;

import com.google.common.base.CharMatcher;
import com.google.common.base.Preconditions;
import com.google.common.net.InetAddresses;
import com.google.common.net.InternetDomainName;

/**
 * The SMTP server through which the old system of a domain receives its mails.
 */
public record SmtpRelay(Host address, Tls tls, Optional<Credentials> credentials) {
    public enum Tls {
        NONE("none"),
        STARTTLS("starttls"),
        SSL("ssl");

        public static Tls parse(String value) {
            return Arrays.stream(values())
                .filter(tls -> tls.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("'tls' must be one of " + Arrays.stream(values())
                    .map(tls -> "'" + tls.value + "'")
                    .collect(Collectors.joining(", "))));
        }

        private final String value;

        Tls(String value) {
            this.value = value;
        }

        public String asString() {
            return value;
        }
    }

    public record Credentials(String username, EncryptedPassword password) {
        public Credentials {
            Preconditions.checkArgument(!username.isBlank(), "'username' must not be blank");
            Preconditions.checkArgument(CharMatcher.javaIsoControl().matchesNoneOf(username),
                "'username' must not contain control characters");
        }
    }

    private static final String IPV6_SCOPE_SEPARATOR = "%";

    public SmtpRelay {
        Preconditions.checkArgument(isHostNameOrIp(address.getHostName()), "'host' must be a host name or an IP address");
        Preconditions.checkArgument(credentials.isEmpty() || tls != Tls.NONE,
            "'username' and 'password' require 'tls' to be 'starttls' or 'ssl'");
    }

    private static boolean isHostNameOrIp(String host) {
        return CharMatcher.ascii().matchesAllOf(host)
            && !host.contains(IPV6_SCOPE_SEPARATOR)
            && (InetAddresses.isInetAddress(host) || InternetDomainName.isValid(host));
    }
}
