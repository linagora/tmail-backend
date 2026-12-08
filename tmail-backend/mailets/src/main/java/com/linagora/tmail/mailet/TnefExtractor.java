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

package com.linagora.tmail.mailet;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.apache.mailet.Mail;

/**
 * Extracts the files of a TNEF part, for {@link UnwrapTnef} to attach them.
 */
interface TnefExtractor {
    // Base64 encoding as performed by jakarta.mail: 76 characters lines
    int BASE64_LINE_LENGTH = 76;

    /**
     * A file extracted from a TNEF part, its filename being already sanitized.
     */
    record ExtractedFile(String filename, byte[] contents) {
        /**
         * Lower bound of the size of the attachment part: its base64 content with its line breaks, and its filename
         * (written at least once, possibly encoded). Other headers and the boundary are not counted.
         */
        long minimumEncodedSize() {
            long base64Size = (contents.length + 2L) / 3 * 4;
            long lineBreaksSize = 2 * (base64Size / BASE64_LINE_LENGTH);
            return base64Size + lineBreaksSize + filename.getBytes(StandardCharsets.UTF_8).length;
        }
    }

    /**
     * @param failures number of files of the TNEF part that could not be extracted
     */
    record Content(List<ExtractedFile> files, int failures) {
    }

    /**
     * A TNEF part to extract.
     *
     * @param structure walk of the TNEF part, which is well-formed and within the allowed limits
     * @param elapsed time already spent unwrapping the TNEF parts of the mail
     */
    record TnefPart(Mail mail, byte[] bytes, UnwrapTnef.TnefStructure structure, Duration elapsed) {
    }

    /**
     * @return empty when the TNEF part should be left untouched
     * @throws IOException (or any runtime exception) when the extraction failed: the whole mail is left untouched
     */
    Optional<Content> extract(TnefPart tnefPart) throws IOException;
}
