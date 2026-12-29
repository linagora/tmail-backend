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

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import java.util.Optional;

import org.apache.james.util.Host;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.migration.core.SmtpRelay.Credentials;
import com.linagora.tmail.migration.core.SmtpRelay.Tls;

class SmtpRelayTest {
    private static final EncryptedPassword PASSWORD =
        new EncryptedPassword("enc:v1:" + Base64.getEncoder().encodeToString(new byte[40]));

    @ParameterizedTest
    @ValueSource(strings = {"smtp.old.example", "old-backend", "192.0.2.10", "2001:db8::1", "xn--smtp-epa.example"})
    void shouldAcceptAHostNameOrAnIp(String host) {
        assertThatCode(() -> new SmtpRelay(Host.from(host, 25), Tls.NONE, Optional.empty()))
            .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "smtp old", "smtp.old.example:25", "smtp://old.example", "300.0.2.10"})
    void shouldRefuseAnInvalidHost(String host) {
        assertThatThrownBy(() -> new SmtpRelay(Host.from(host, 25), Tls.NONE, Optional.empty()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @EnumSource(Tls.class)
    void shouldListEveryTlsWhenItIsUnknown(Tls tls) {
        assertThatThrownBy(() -> Tls.parse("other"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("'" + tls.asString() + "'");
    }

    @ParameterizedTest
    @EnumSource(value = Tls.class, names = {"STARTTLS", "SSL"})
    void shouldAcceptCredentialsOverTls(Tls tls) {
        assertThatCode(() -> new SmtpRelay(Host.from("smtp.old.example", 587), tls, Optional.of(new Credentials("relay", PASSWORD))))
            .doesNotThrowAnyException();
    }

    @Test
    void shouldRefuseCredentialsWithoutTls() {
        assertThatThrownBy(() -> new SmtpRelay(Host.from("smtp.old.example", 25), Tls.NONE, Optional.of(new Credentials("relay", PASSWORD))))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "re\0lay", "re\r\nlay"})
    void shouldRefuseAnInvalidUsername(String username) {
        assertThatThrownBy(() -> new Credentials(username, PASSWORD))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
