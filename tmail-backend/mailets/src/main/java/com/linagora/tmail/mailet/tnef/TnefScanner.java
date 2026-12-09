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

package com.linagora.tmail.mailet.tnef;

import java.io.IOException;
import java.util.List;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.apache.mailet.Mail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.ImmutableList;
import com.linagora.tmail.mailet.UnwrapTnef;

/**
 * Looks for the TNEF parts of a mail.
 */
public record TnefScanner(Mail mail) {
    private static final Logger LOGGER = LoggerFactory.getLogger(UnwrapTnef.class);

    static final int MAX_MIME_DEPTH = 16;
    static final String WINMAIL_DAT = "winmail.dat";
    static final String TNEF_CONTENT_TYPE = "application/ms-tnef";
    private static final List<String> TNEF_MIME_TYPES = ImmutableList.of(TNEF_CONTENT_TYPE, "application/vnd.ms-tnef");
    private static final List<String> SIGNED_OR_ENCRYPTED_MIME_TYPES = ImmutableList.of("multipart/signed", "multipart/encrypted",
        "application/pkcs7-mime", "application/x-pkcs7-mime");

    /**
     * Nesting level of a multipart: the root multipart of a message is at depth 1.
     */
    private record MimeDepth(int value) {
        static final MimeDepth ROOT = new MimeDepth(1);

        MimeDepth deeper() {
            return new MimeDepth(value + 1);
        }

        boolean exceedsLimit() {
            return value > MAX_MIME_DEPTH;
        }
    }

    /**
     * Single bounded walk of the MIME tree, recording TNEF candidates without parsing them. The walk stops as soon as
     * a signed or encrypted part, or a structure deeper than {@link #MAX_MIME_DEPTH}, is met: the scan is then
     * aborted and the message is left untouched.
     */
    public TnefScan scan(MimeMessage message) throws MessagingException, IOException {
        TnefScan scan = new TnefScan(message);
        if (isSignedOrEncrypted(message)) {
            abortOnSignedOrEncryptedPart(scan);
        } else if (message.isMimeType("multipart/*")) {
            scanMultipartPart(scan, message, null, MimeDepth.ROOT);
        } else if (isTnef(message)) {
            scan.add(new TnefCandidate(message, null));
        }
        return scan;
    }

    private void scanMultipartPart(TnefScan scan, Part part, MimeContainer parent, MimeDepth depth) throws MessagingException, IOException {
        if (part.getContent() instanceof MimeMultipart multipart) {
            scanMultipart(scan, MimeContainer.of(part, multipart, parent), depth);
        }
    }

    private void scanMultipart(TnefScan scan, MimeContainer container, MimeDepth depth) throws MessagingException, IOException {
        if (depth.exceedsLimit()) {
            LOGGER.info("Mail {} has a MIME structure deeper than {} levels, leaving it untouched", mail.getName(), MAX_MIME_DEPTH);
            scan.abort();
            return;
        }
        MimeMultipart multipart = container.multipart();
        int removableChildren = 0;
        for (int i = 0; i < multipart.getCount() && !scan.isAborted(); i++) {
            BodyPart child = multipart.getBodyPart(i);
            scanChild(scan, container, child, depth);
            removableChildren += scan.isRemovable(child) ? 1 : 0;
        }
        if (scan.isAborted()) {
            return;
        }
        // Recorded after its children, so that modified multiparts are re-attached from the innermost one
        scan.add(container);
        if (removableChildren == multipart.getCount()) {
            scan.markRemovable(container.owner());
        }
    }

    private void scanChild(TnefScan scan, MimeContainer container, BodyPart child, MimeDepth depth) throws MessagingException, IOException {
        if (isSignedOrEncrypted(child)) {
            abortOnSignedOrEncryptedPart(scan);
        } else if (child.isMimeType("multipart/*")) {
            scanMultipartPart(scan, child, container, depth.deeper());
        } else if (isTnef(child)) {
            scan.add(new TnefCandidate(child, container));
        }
    }

    private void abortOnSignedOrEncryptedPart(TnefScan scan) {
        LOGGER.debug("Mail {} contains a signed or encrypted part, leaving it untouched", mail.getName());
        scan.abort();
    }

    private static boolean isTnef(Part part) throws MessagingException {
        for (String mimeType : TNEF_MIME_TYPES) {
            if (part.isMimeType(mimeType)) {
                return true;
            }
        }
        return WINMAIL_DAT.equalsIgnoreCase(safeFilename(part));
    }

    static String safeFilename(Part part) {
        try {
            return part.getFileName();
        } catch (MessagingException e) {
            return null;
        }
    }

    private static boolean isSignedOrEncrypted(Part part) throws MessagingException {
        for (String mimeType : SIGNED_OR_ENCRYPTED_MIME_TYPES) {
            if (part.isMimeType(mimeType)) {
                return true;
            }
        }
        return false;
    }
}
