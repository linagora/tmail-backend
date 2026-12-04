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

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;

/**
 * Parses the PEM encoded DKIM private keys accepted by James' DKIMSign mailet (unencrypted PKCS#1 or PKCS#8 RSA keys)
 * and derives the matching public key, to be published in DNS.
 */
public class DkimPrivateKeys {
    public static class InvalidDkimKeyException extends Exception {
        public InvalidDkimKeyException(String message) {
            super(message);
        }

        public InvalidDkimKeyException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    // RFC 8301: signers MUST use RSA keys of at least 1024 bits, SHOULD use at least 2048 bits
    public static final int MINIMUM_KEY_SIZE = 1024;
    // Signing cost grows with the cube of the modulus and runs on the shared spooler: verifiers commonly cap keys at 4096 bits
    public static final int MAXIMUM_KEY_SIZE = 4096;
    public static final int GENERATED_KEY_SIZE = 2048;

    private static final JcaPEMKeyConverter CONVERTER = new JcaPEMKeyConverter().setProvider(new BouncyCastleProvider());

    public static RSAPrivateCrtKey parse(String pem) throws InvalidDkimKeyException {
        PrivateKey privateKey = readPrivateKey(pem);
        if (!(privateKey instanceof RSAPrivateCrtKey rsaKey)) {
            throw new InvalidDkimKeyException("Only RSA private keys are supported, got " + privateKey.getAlgorithm());
        }
        int keySize = rsaKey.getModulus().bitLength();
        if (keySize < MINIMUM_KEY_SIZE) {
            throw new InvalidDkimKeyException("RSA key must be at least " + MINIMUM_KEY_SIZE + " bits long");
        }
        if (keySize > MAXIMUM_KEY_SIZE) {
            throw new InvalidDkimKeyException("RSA key must be at most " + MAXIMUM_KEY_SIZE + " bits long");
        }
        return rsaKey;
    }

    /**
     * @return the base64 encoded SubjectPublicKeyInfo, as expected in the {@code p=} tag of the DKIM DNS record
     */
    public static String publicKey(RSAPrivateCrtKey privateKey) {
        try {
            PublicKey publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
            return Base64.getEncoder().encodeToString(publicKey.getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RSA is not supported by this JVM", e);
        }
    }

    /**
     * @return a new {@value GENERATED_KEY_SIZE} bits RSA private key, PEM encoded (PKCS#8)
     */
    public static String generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(GENERATED_KEY_SIZE);
            byte[] encoded = generator.generateKeyPair().getPrivate().getEncoded();
            return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(encoded)
                + "\n-----END PRIVATE KEY-----\n";
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RSA is not supported by this JVM", e);
        }
    }

    private static PrivateKey readPrivateKey(String pem) throws InvalidDkimKeyException {
        try (PEMParser parser = new PEMParser(new StringReader(pem))) {
            Object pemObject = parser.readObject();
            if (pemObject instanceof PrivateKeyInfo privateKeyInfo) {
                return CONVERTER.getPrivateKey(privateKeyInfo);
            }
            if (pemObject instanceof PEMKeyPair keyPair) {
                return CONVERTER.getKeyPair(keyPair).getPrivate();
            }
            if (pemObject == null) {
                throw new InvalidDkimKeyException("No PEM object found in the private key");
            }
            throw new InvalidDkimKeyException("Unsupported PEM object (encrypted keys are not supported): " + pemObject.getClass().getSimpleName());
        } catch (IOException | RuntimeException e) {
            throw new InvalidDkimKeyException("Invalid PEM private key", e);
        }
    }
}
