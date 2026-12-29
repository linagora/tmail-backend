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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EncryptedPasswordTest {
    private static final String ENCRYPTED = "7Vr6l5RxJhSk1CGJwN8n1Uu6L/hzQs6ODED2FEDwo6QsTg==";
    private static final int EMPTY_PASSWORD_LENGTH = 28;

    @ParameterizedTest
    @ValueSource(strings = {"", "secret", "not base64!"})
    void shouldRefuseWhatIsNotEncrypted(String value) {
        assertThatThrownBy(() -> new EncryptedPassword(value))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRefuseAnEmptyPassword() {
        String encrypted = Base64.getEncoder().encodeToString(new byte[EMPTY_PASSWORD_LENGTH]);

        assertThatThrownBy(() -> new EncryptedPassword(encrypted))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldNotRevealTheRefusedPassword() {
        assertThatThrownBy(() -> new EncryptedPassword("clearSecret"))
            .hasMessageNotContaining("clearSecret");
    }

    @Test
    void toStringShouldHideTheValue() {
        assertThat(new EncryptedPassword(ENCRYPTED).toString()).doesNotContain(ENCRYPTED);
    }
}
