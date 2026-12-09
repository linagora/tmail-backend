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

import java.util.Locale;
import java.util.Optional;

import jakarta.activation.DataHandler;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.util.ByteArrayDataSource;

/**
 * An attachment to add to a message. Neither its name nor its content type are trusted.
 */
record AttachmentPart(AttachmentName name, String contentType, byte[] contents) {
    MimeBodyPart toBodyPart() throws MessagingException {
        String safeContentType = base64CompatibleContentType();
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(contents, safeContentType)));
        part.setHeader("Content-Type", safeContentType);
        part.setDisposition(Part.ATTACHMENT);
        // Non-ASCII filenames are encoded following RFC 2231 (mail.mime.encodeparameters defaults to true)
        part.setFileName(safeFilename());
        part.setHeader("Content-Transfer-Encoding", "base64");
        return part;
    }

    /**
     * Defensive sanitization point for every attachment: filenames come from the (untrusted) TNEF container or from the
     * decoded MIME headers of the original part. Defend against header injection.
     */
    private String safeFilename() {
        return Optional.of(name.sanitized())
            .filter(sanitized -> !sanitized.isEmpty())
            .map(AttachmentName::value)
            .orElse(AttachmentName.DEFAULT);
    }

    /**
     * Attachments are base64 encoded, which RFC 2046 forbids for message/* (eg message/rfc822 for .eml files): such
     * types, as well as types carrying header unsafe characters, fall back to application/octet-stream.
     */
    private String base64CompatibleContentType() {
        if (AttachmentName.HEADER_UNSAFE_CHARACTERS.matcher(contentType).find() || contentType.toLowerCase(Locale.US).startsWith("message/")) {
            return AttachmentName.OCTET_STREAM;
        }
        return contentType;
    }
}
