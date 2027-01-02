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

import org.apache.commons.configuration2.BaseConfiguration;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RelayPasswordCipherTest {
    private static final String KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final String OTHER_KEY = "ZmVkY2JhOTg3NjU0MzIxMGZlZGNiYTk4NzY1NDMyMTA=";
    private static final String PASSWORD = "pässword €";

    private final RelayPasswordCipher cipher = cipherWithKey(KEY);

    private static RelayPasswordCipher cipherWithKey(String key) {
        BaseConfiguration configuration = new BaseConfiguration();
        configuration.addProperty("smtpRelay.encryptionKey", key);
        return RelayPasswordCipher.from(configuration);
    }

    @Test
    void decryptShouldReturnTheEncryptedPassword() {
        assertThat(cipher.decrypt(cipher.encrypt(PASSWORD))).isEqualTo(PASSWORD);
    }

    @Test
    void decryptShouldWorkAfterARestart() {
        EncryptedPassword encrypted = cipher.encrypt(PASSWORD);

        assertThat(cipherWithKey(" " + KEY + " ").decrypt(encrypted)).isEqualTo(PASSWORD);
    }

    @Test
    void encryptShouldNotGiveTheSameResultTwice() {
        assertThat(cipher.encrypt(PASSWORD)).isNotEqualTo(cipher.encrypt(PASSWORD));
    }

    @Test
    void decryptShouldFailWithAnotherKey() {
        EncryptedPassword encrypted = cipher.encrypt(PASSWORD);

        assertThatThrownBy(() -> cipherWithKey(OTHER_KEY).decrypt(encrypted))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("smtpRelay.encryptionKey");
    }

    @Test
    void decryptShouldFailWhenTheStoredValueWasAltered() {
        byte[] content = Base64.getDecoder().decode(cipher.encrypt(PASSWORD).value());
        content[content.length - 1] ^= 1;
        EncryptedPassword altered = new EncryptedPassword(Base64.getEncoder().encodeToString(content));

        assertThatThrownBy(() -> cipher.decrypt(altered))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void encryptShouldBeRefusedWithoutKey() {
        assertThatThrownBy(() -> RelayPasswordCipher.from(new BaseConfiguration()).encrypt(PASSWORD))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("smtpRelay.encryptionKey")
            .hasMessageNotContaining(PASSWORD);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    void encryptShouldBeRefusedWithABlankKey(String key) {
        RelayPasswordCipher cipherWithBlankKey = cipherWithKey(key);

        assertThatThrownBy(() -> cipherWithBlankKey.encrypt(PASSWORD))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("is not configured");
    }

    @Test
    void decryptShouldFailWithoutKey() {
        EncryptedPassword encrypted = cipher.encrypt(PASSWORD);

        assertThatThrownBy(() -> RelayPasswordCipher.from(new BaseConfiguration()).decrypt(encrypted))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("smtpRelay.encryptionKey");
    }

    @ParameterizedTest
    @ValueSource(strings = {"not base64!", "MDEyMzQ1Njc4OWFiY2RlZg==", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWZn"})
    void fromShouldRefuseAMalformedKeyWithoutRevealingIt(String key) {
        assertThatThrownBy(() -> cipherWithKey(key))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("smtpRelay.encryptionKey")
            .satisfies(e -> assertThat(ExceptionUtils.getStackTrace(e))
                .doesNotContain(key));
    }
}
