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

package com.linagora.tmail.migration.webadmin;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.function.Function;

import org.apache.james.util.Host;

import com.google.common.base.CharMatcher;
import com.google.common.base.Preconditions;
import com.linagora.tmail.migration.core.EncryptedPassword;
import com.linagora.tmail.migration.core.SmtpRelay;
import com.linagora.tmail.migration.core.SmtpRelay.Credentials;
import com.linagora.tmail.migration.core.SmtpRelay.Tls;

record MigrationSettingsRequest(Optional<SmtpRelayRequest> smtpRelay) {
    record SmtpRelayRequest(Optional<String> host, Optional<BigDecimal> port, Optional<String> tls,
                            Optional<String> username, Optional<String> password) {
        private SmtpRelay toSmtpRelay(Optional<EncryptedPassword> storedPassword, Function<String, EncryptedPassword> encrypt) {
            return new SmtpRelay(
                Host.from(required(host, "smtpRelay.host"), toPort(required(port, "smtpRelay.port"))),
                Tls.parse(required(tls, "smtpRelay.tls")),
                credentials(storedPassword, encrypt));
        }

        // Jackson truncates a decimal number when it reads an Integer
        private static int toPort(BigDecimal port) {
            try {
                return port.intValueExact();
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("'smtpRelay.port' must be an integer");
            }
        }

        private Optional<Credentials> credentials(Optional<EncryptedPassword> storedPassword, Function<String, EncryptedPassword> encrypt) {
            if (username.isEmpty() && password.isPresent()) {
                throw missing("smtpRelay.username");
            }
            return username.map(name -> new Credentials(name,
                required(password.map(SmtpRelayRequest::validPassword).map(encrypt).or(() -> storedPassword), "smtpRelay.password")));
        }

        private static String validPassword(String password) {
            Preconditions.checkArgument(!password.isEmpty(), "'smtpRelay.password' must not be empty");
            Preconditions.checkArgument(CharMatcher.javaIsoControl().matchesNoneOf(password),
                "'smtpRelay.password' must not contain control characters");
            return password;
        }

        @Override
        public String toString() {
            return "SmtpRelayRequest[hidden]";
        }
    }

    /**
     * @param storedPassword the password to keep when the request has a user but no password
     * @param encrypt encrypts the password of the request, if any
     */
    SmtpRelay toSmtpRelay(Optional<EncryptedPassword> storedPassword, Function<String, EncryptedPassword> encrypt) {
        return required(smtpRelay, "smtpRelay").toSmtpRelay(storedPassword, encrypt);
    }

    private static <T> T required(Optional<T> value, String field) {
        return value.orElseThrow(() -> missing(field));
    }

    private static IllegalArgumentException missing(String field) {
        return new IllegalArgumentException("'" + field + "' is missing");
    }
}
