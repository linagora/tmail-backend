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
    // 'secret' as encrypted by the PayloadCipher of the Twake migrator, with a random key
    private static final String ENVELOPE = "enc:v1:7Vr6l5RxJhSk1CGJwN8n1Uu6L/hzQs6ODED2FEDwo6QsTg==";
    private static final int EMPTY_PASSWORD_LENGTH = 28;

    @Test
    void shouldKeepTheEnvelopeAsReceived() {
        assertThat(new EncryptedPassword(ENVELOPE).envelope()).isEqualTo(ENVELOPE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "secret", "enc:v1:", "enc:v1:secret", "enc:v1:not base64!", "enc:v2:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
    void shouldRefuseWhatIsNotAnEnvelope(String value) {
        assertThatThrownBy(() -> new EncryptedPassword(value))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRefuseAnEnvelopeWithoutCiphertext() {
        String envelope = "enc:v1:" + Base64.getEncoder().encodeToString(new byte[EMPTY_PASSWORD_LENGTH]);

        assertThatThrownBy(() -> new EncryptedPassword(envelope))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldNotRevealTheRefusedPassword() {
        assertThatThrownBy(() -> new EncryptedPassword("clearSecret"))
            .hasMessageNotContaining("clearSecret");
    }

    @Test
    void toStringShouldHideTheEnvelope() {
        assertThat(new EncryptedPassword(ENVELOPE).toString()).doesNotContain(ENVELOPE);
    }
}
