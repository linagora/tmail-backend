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

import java.nio.charset.StandardCharsets;

/**
 * A file extracted from a TNEF part, its name being already sanitized.
 */
record ExtractedFile(AttachmentName name, byte[] contents) {
    // Base64 encoding as performed by jakarta.mail: 76 characters lines
    private static final int BASE64_LINE_LENGTH = 76;

    AttachmentPart toAttachmentPart() {
        return new AttachmentPart(name, name.guessContentType(), contents);
    }

    /**
     * Lower bound of the size of the attachment part: its base64 content with its line breaks, and its filename
     * (written at least once, possibly encoded). Other headers and the boundary are not counted.
     */
    long minimumEncodedSize() {
        long base64Size = (contents.length + 2L) / 3 * 4;
        long lineBreaksSize = 2 * (base64Size / BASE64_LINE_LENGTH);
        return base64Size + lineBreaksSize + name.value().getBytes(StandardCharsets.UTF_8).length;
    }
}
