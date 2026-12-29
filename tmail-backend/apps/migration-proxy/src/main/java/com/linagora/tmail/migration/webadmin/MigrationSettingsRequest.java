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

import org.apache.james.util.Host;

import com.linagora.tmail.migration.core.EncryptedPassword;
import com.linagora.tmail.migration.core.SmtpRelay;
import com.linagora.tmail.migration.core.SmtpRelay.Credentials;
import com.linagora.tmail.migration.core.SmtpRelay.Tls;

record MigrationSettingsRequest(Optional<SmtpRelayRequest> smtpRelay) {
    record SmtpRelayRequest(Optional<String> host, Optional<BigDecimal> port, Optional<String> tls,
                            Optional<String> username, Optional<String> password) {
        private SmtpRelay toSmtpRelay(Optional<EncryptedPassword> storedPassword) {
            return new SmtpRelay(
                Host.from(required(host, "smtpRelay.host"), toPort(required(port, "smtpRelay.port"))),
                Tls.parse(required(tls, "smtpRelay.tls")),
                credentials(storedPassword));
        }

        // Jackson truncates a decimal number when it reads an Integer
        private static int toPort(BigDecimal port) {
            try {
                return port.intValueExact();
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("'smtpRelay.port' must be an integer");
            }
        }

        private Optional<Credentials> credentials(Optional<EncryptedPassword> storedPassword) {
            if (username.isEmpty() && password.isPresent()) {
                throw missing("smtpRelay.username");
            }
            return username.map(name -> new Credentials(name,
                required(password.map(EncryptedPassword::new).or(() -> storedPassword), "smtpRelay.password")));
        }
    }

    /**
     * @param storedPassword the password to keep when the request has a user but no password
     */
    SmtpRelay toSmtpRelay(Optional<EncryptedPassword> storedPassword) {
        return required(smtpRelay, "smtpRelay").toSmtpRelay(storedPassword);
    }

    private static <T> T required(Optional<T> value, String field) {
        return value.orElseThrow(() -> missing(field));
    }

    private static IllegalArgumentException missing(String field) {
        return new IllegalArgumentException("'" + field + "' is missing");
    }
}
