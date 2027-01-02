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

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.base.Preconditions;
import com.google.crypto.tink.subtle.AesGcmJce;

/**
 * Encrypts the passwords of the SMTP relays with the key of the proxy, {@code smtpRelay.encryptionKey}. The key is
 * optional: a proxy without it only refuses the relays having a password.
 */
public class RelayPasswordCipher {
    private static final Logger LOGGER = LoggerFactory.getLogger(RelayPasswordCipher.class);
    private static final String KEY_PROPERTY = "smtpRelay.encryptionKey";
    private static final int KEY_LENGTH = 32;
    private static final byte[] NO_ASSOCIATED_DATA = new byte[0];

    public static RelayPasswordCipher from(Configuration configuration) {
        return new RelayPasswordCipher(Optional.ofNullable(configuration.getString(KEY_PROPERTY, null))
            .map(String::trim)
            .filter(key -> !key.isEmpty())
            .map(RelayPasswordCipher::parseKey));
    }

    // Neither the message nor a cause may quote the key
    private static AesGcmJce parseKey(String base64Key) {
        try {
            byte[] key = Base64.getDecoder().decode(base64Key);
            Preconditions.checkArgument(key.length == KEY_LENGTH);
            return new AesGcmJce(key);
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new IllegalArgumentException("'" + KEY_PROPERTY + "' must be " + KEY_LENGTH + " bytes encoded in base64");
        }
    }

    private final Optional<AesGcmJce> aesGcm;

    private RelayPasswordCipher(Optional<AesGcmJce> aesGcm) {
        this.aesGcm = aesGcm;
    }

    public EncryptedPassword encrypt(String password) {
        if (aesGcm.isEmpty()) {
            LOGGER.warn("Refused the password of an SMTP relay: '{}' is not configured", KEY_PROPERTY);
            throw new IllegalArgumentException("This proxy can not store a password: '" + KEY_PROPERTY + "' is not configured");
        }
        try {
            byte[] encrypted = aesGcm.get().encrypt(password.getBytes(StandardCharsets.UTF_8), NO_ASSOCIATED_DATA);
            return new EncryptedPassword(Base64.getEncoder().encodeToString(encrypted));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt the password of an SMTP relay", e);
        }
    }

    public String decrypt(EncryptedPassword password) {
        AesGcmJce key = aesGcm.orElseThrow(() ->
            new IllegalStateException("Can not decrypt the password of an SMTP relay: '" + KEY_PROPERTY + "' is not configured"));
        try {
            return new String(key.decrypt(Base64.getDecoder().decode(password.value()), NO_ASSOCIATED_DATA), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Can not decrypt the password of an SMTP relay: was '" + KEY_PROPERTY + "' changed?", e);
        }
    }
}
