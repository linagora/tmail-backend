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
import java.io.InputStream;
import java.util.Optional;

import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;

import org.apache.mailet.Mail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.base.Stopwatch;
import com.google.common.collect.ImmutableList;
import com.linagora.tmail.mailet.UnwrapTnef;

/**
 * Extracts the files of the TNEF parts of a mail, within limits checked before parsing.
 */
public class TnefUnwrapper {
    public record Settings(boolean keepOriginal, long maxTnefSize, int maxAttachments) {
        // Objects (TNEF attributes and MAPI values) Apache POI (Tika relies on it too) may build for the message and for
        // each attachment
        private static final long TNEF_ELEMENTS_PER_ENTRY = 1_000;
        private static final long MIN_TNEF_ELEMENTS = 10_000;

        long maxTnefElements() {
            return Math.max(MIN_TNEF_ELEMENTS, TNEF_ELEMENTS_PER_ENTRY * (maxAttachments + 1L));
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(UnwrapTnef.class);

    private final Mail mail;
    private final TnefExtractor extractor;
    private final Settings settings;
    private final Stopwatch stopwatch = Stopwatch.createStarted();

    public TnefUnwrapper(Mail mail, TnefExtractor extractor, Settings settings) {
        this.mail = mail;
        this.extractor = extractor;
        this.settings = settings;
    }

    /**
     * @return empty when the TNEF part should be left untouched
     */
    public Optional<Extraction> unwrap(Part tnefPart) throws MessagingException, IOException {
        Optional<TnefExtractor.Content> maybeContent = extractWithinLimits(tnefPart);
        if (maybeContent.isEmpty() || maybeContent.get().files().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toExtraction(maybeContent.get()));
    }

    private Extraction toExtraction(TnefExtractor.Content content) throws MessagingException {
        ImmutableList.Builder<MimeBodyPart> parts = ImmutableList.builder();
        long encodedSize = 0;
        for (ExtractedFile file : content.files()) {
            parts.add(file.toAttachmentPart().toBodyPart());
            encodedSize += file.minimumEncodedSize();
        }
        int failures = content.failures();
        if (failures > 0) {
            LOGGER.warn("{} attachment(s) of the TNEF part of mail {} could not be extracted, keeping the original TNEF part",
                failures, mail.getName());
        }
        return new Extraction(parts.build(), settings.keepOriginal() || failures > 0, encodedSize);
    }

    private Optional<TnefExtractor.Content> extractWithinLimits(Part tnefPart) throws MessagingException, IOException {
        Optional<byte[]> tnefBytes = readBounded(tnefPart);
        if (tnefBytes.isEmpty()) {
            LOGGER.info("TNEF part of mail {} exceeds {} bytes, leaving it untouched", mail.getName(), settings.maxTnefSize());
            return Optional.empty();
        }
        TnefStructure structure = TnefStructure.walk(tnefBytes.get());
        if (!isWithinLimits(structure)) {
            return Optional.empty();
        }
        return extractor.extract(new TnefExtractor.TnefPart(mail, tnefBytes.get(), structure, stopwatch.elapsed()));
    }

    private boolean isWithinLimits(TnefStructure structure) {
        if (structure.attachments() > settings.maxAttachments()) {
            LOGGER.info("TNEF part of mail {} contains {} attachments (more than {}), leaving it untouched",
                mail.getName(), structure.attachments(), settings.maxAttachments());
            return false;
        }
        if (structure.elements() > settings.maxTnefElements()) {
            LOGGER.info("TNEF part of mail {} contains {} attributes and MAPI values (more than {}), leaving it untouched",
                mail.getName(), structure.elements(), settings.maxTnefElements());
            return false;
        }
        return true;
    }

    private Optional<byte[]> readBounded(Part part) throws MessagingException, IOException {
        long maxTnefSize = settings.maxTnefSize();
        try (InputStream inputStream = part.getInputStream()) {
            byte[] bytes = inputStream.readNBytes(Math.toIntExact(maxTnefSize + 1));
            if (bytes.length > maxTnefSize) {
                return Optional.empty();
            }
            return Optional.of(bytes);
        }
    }
}
