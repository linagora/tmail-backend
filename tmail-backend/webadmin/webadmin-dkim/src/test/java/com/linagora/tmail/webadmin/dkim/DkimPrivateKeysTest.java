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
 *******************************************************************/

package com.linagora.tmail.webadmin.dkim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPairGenerator;
import java.util.Base64;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class DkimPrivateKeysTest {
    static DkimTestKeys keys;

    @BeforeAll
    static void setUp() throws Exception {
        keys = DkimTestKeys.generate(2048);
    }

    @Test
    void shouldParsePkcs8Keys() throws Exception {
        assertThat(DkimPrivateKeys.publicKey(DkimPrivateKeys.parse(keys.pkcs8Pem())))
            .isEqualTo(keys.publicKey());
    }

    @Test
    void shouldParsePkcs1Keys() throws Exception {
        assertThat(keys.pkcs1Pem()).contains("BEGIN RSA PRIVATE KEY");
        assertThat(DkimPrivateKeys.publicKey(DkimPrivateKeys.parse(keys.pkcs1Pem())))
            .isEqualTo(keys.publicKey());
    }

    @Test
    void generatedKeysShouldBeParseable() throws Exception {
        assertThat(DkimPrivateKeys.parse(DkimPrivateKeys.generate()).getModulus().bitLength())
            .isEqualTo(DkimPrivateKeys.GENERATED_KEY_SIZE);
    }

    @Test
    void shouldRejectGarbage() {
        assertThatThrownBy(() -> DkimPrivateKeys.parse("not a key"))
            .isInstanceOf(DkimPrivateKeys.InvalidDkimKeyException.class);
    }

    @Test
    void shouldRejectCorruptedPem() {
        assertThatThrownBy(() -> DkimPrivateKeys.parse("-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----"))
            .isInstanceOf(DkimPrivateKeys.InvalidDkimKeyException.class);
    }

    @Test
    void shouldRejectPublicKeys() {
        String publicPem = "-----BEGIN PUBLIC KEY-----\n" + keys.publicKey() + "\n-----END PUBLIC KEY-----";

        assertThatThrownBy(() -> DkimPrivateKeys.parse(publicPem))
            .isInstanceOf(DkimPrivateKeys.InvalidDkimKeyException.class);
    }

    @Test
    void shouldRejectTooSmallKeys() throws Exception {
        DkimTestKeys smallKeys = DkimTestKeys.generate(512);

        assertThatThrownBy(() -> DkimPrivateKeys.parse(smallKeys.pkcs8Pem()))
            .isInstanceOf(DkimPrivateKeys.InvalidDkimKeyException.class)
            .hasMessageContaining("1024");
    }

    @Test
    void shouldRejectTooLargeKeys() throws Exception {
        DkimTestKeys largeKeys = DkimTestKeys.generate(DkimPrivateKeys.MAXIMUM_KEY_SIZE + 8);

        assertThatThrownBy(() -> DkimPrivateKeys.parse(largeKeys.pkcs8Pem()))
            .isInstanceOf(DkimPrivateKeys.InvalidDkimKeyException.class)
            .hasMessageContaining("4096");
    }

    @Test
    void shouldAcceptMaximumSizeKeys() throws Exception {
        DkimTestKeys largestKeys = DkimTestKeys.generate(DkimPrivateKeys.MAXIMUM_KEY_SIZE);

        assertThat(DkimPrivateKeys.parse(largestKeys.pkcs1Pem()).getModulus().bitLength())
            .isEqualTo(DkimPrivateKeys.MAXIMUM_KEY_SIZE);
    }

    @Test
    void shouldRejectNonRsaKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        String ecPem = "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n";

        assertThatThrownBy(() -> DkimPrivateKeys.parse(ecPem))
            .isInstanceOf(DkimPrivateKeys.InvalidDkimKeyException.class)
            .hasMessageContaining("RSA");
    }
}
