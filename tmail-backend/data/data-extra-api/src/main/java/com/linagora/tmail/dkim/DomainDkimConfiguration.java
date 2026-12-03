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

package com.linagora.tmail.dkim;

import java.util.regex.Pattern;

import com.google.common.base.Preconditions;

/**
 * DKIM signing material of a domain.
 *
 * @param selector the DKIM selector, ie the DNS label under which the public key is published
 *                 ({@code <selector>._domainkey.<domain>})
 * @param privateKey the PEM encoded RSA private key used for signing (PKCS#1 or PKCS#8, unencrypted)
 * @param publicKey the matching public key, base64 encoded, as published in the {@code p=} tag of the DKIM DNS record
 */
public record DomainDkimConfiguration(String selector, String privateKey, String publicKey) {
    // RFC 1035: starts and ends with a letter or digit, at most 63 characters
    private static final String DNS_LABEL = "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?";
    // A DNS name is at most 253 characters, and the selector is followed by "._domainkey.<domain>"
    private static final int MAX_SELECTOR_LENGTH = 253;
    private static final Pattern SELECTOR_PATTERN = Pattern.compile(DNS_LABEL + "(?:\\." + DNS_LABEL + ")*");

    public static boolean isValidSelector(String selector) {
        // Length check first: java.util.regex recurses once per label, very long inputs overflow the stack
        return selector != null
            && selector.length() <= MAX_SELECTOR_LENGTH
            && SELECTOR_PATTERN.matcher(selector).matches();
    }

    public DomainDkimConfiguration {
        Preconditions.checkArgument(isValidSelector(selector), "Invalid DKIM selector '%s'", selector);
        Preconditions.checkArgument(privateKey != null && !privateKey.isBlank(), "DKIM private key must not be blank");
        Preconditions.checkArgument(publicKey != null && !publicKey.isBlank(), "DKIM public key must not be blank");
    }

    @Override
    public String toString() {
        // Never log the private key
        return "DomainDkimConfiguration{selector='" + selector + "', publicKey='" + publicKey + "'}";
    }
}
