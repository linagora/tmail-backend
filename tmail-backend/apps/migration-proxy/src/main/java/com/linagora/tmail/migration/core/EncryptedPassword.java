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

import java.util.Base64;

import com.google.common.base.Preconditions;

/**
 * A password encrypted by the Twake migrator: {@code enc:v1:base64(iv || ciphertext || tag)}, AES-256-GCM.
 */
public record EncryptedPassword(String envelope) {
    private static final String PREFIX = "enc:v1:";
    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH = 16;

    public EncryptedPassword {
        Preconditions.checkArgument(isEnvelope(envelope),
            "The password must be encrypted by the Twake migrator ('%s' envelope)", PREFIX);
    }

    private static boolean isEnvelope(String value) {
        if (!value.startsWith(PREFIX)) {
            return false;
        }
        try {
            return Base64.getDecoder().decode(value.substring(PREFIX.length())).length > IV_LENGTH + TAG_LENGTH;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public String toString() {
        return "EncryptedPassword[hidden]";
    }
}
