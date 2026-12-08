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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.stream.Stream;

import org.apache.mailet.Mail;
import org.apache.poi.hmef.Attachment;
import org.apache.poi.hmef.CompressedRTF;
import org.apache.poi.hmef.HMEFMessage;
import org.apache.poi.hmef.attribute.MAPIAttribute;
import org.apache.poi.hmef.attribute.MAPIRtfAttribute;
import org.apache.poi.hmef.attribute.TNEFAttribute;
import org.apache.poi.util.RecordFormatException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.base.Strings;
import com.google.common.collect.ImmutableSet;

/**
 * Parses TNEF parts with Apache POI, in the James JVM.
 */
record PoiTnefExtractor(boolean includeRtfBody, int maxAttachments, long maxRtfSize) implements TnefExtractor {
    private static final Logger LOGGER = LoggerFactory.getLogger(UnwrapTnef.class);

    // Objects (TNEF attributes and MAPI values) Apache POI may build for the message and for each attachment
    private static final long TNEF_ELEMENTS_PER_ENTRY = 1_000;
    private static final long MIN_TNEF_ELEMENTS = 10_000;
    private static final Set<String> COMPRESSED_RTF_CLASSES = ImmutableSet.of(CompressedRTF.class.getName(), MAPIRtfAttribute.class.getName());

    /**
     * Apache POI record limits are JVM-wide static settings: the TNEF and MAPI attribute limits are only ever raised
     * (highest maxTnefSize wins), the compressed RTF limits are only ever lowered (smallest maxRtfSize wins).
     */
    static synchronized void adjustPoiRecordLimits(long maxTnefSize, long maxRtfSize) {
        int minimumRecordLength = Math.toIntExact(maxTnefSize);
        raiseLimit(MAPIAttribute::getMaxRecordLength, MAPIAttribute::setMaxRecordLength, minimumRecordLength);
        raiseLimit(TNEFAttribute::getMaxRecordLength, TNEFAttribute::setMaxRecordLength, minimumRecordLength);
        int maximumRtfLength = Math.toIntExact(maxRtfSize);
        lowerLimit(MAPIRtfAttribute::getMaxRecordLength, MAPIRtfAttribute::setMaxRecordLength, maximumRtfLength);
        lowerLimit(CompressedRTF::getMaxRecordLength, CompressedRTF::setMaxRecordLength, maximumRtfLength);
    }

    private static void raiseLimit(IntSupplier getter, IntConsumer setter, int minimum) {
        if (getter.getAsInt() < minimum) {
            setter.accept(minimum);
        }
    }

    private static void lowerLimit(IntSupplier getter, IntConsumer setter, int maximum) {
        if (getter.getAsInt() > maximum) {
            setter.accept(maximum);
        }
    }

    @Override
    public Optional<Content> extract(Mail mail, byte[] tnef, UnwrapTnef.TnefStructure structure) throws IOException {
        return parseWithinLimits(mail, tnef, structure)
            .map(message -> {
                List<ExtractedFile> extracted = new ArrayList<>();
                addRtfBody(message, extracted);
                int failures = extractAttachments(mail, message.getAttachments(), extracted);
                return new Content(extracted, failures);
            });
    }

    private Optional<HMEFMessage> parseWithinLimits(Mail mail, byte[] tnef, UnwrapTnef.TnefStructure structure) throws IOException {
        long maxElements = Math.max(MIN_TNEF_ELEMENTS, TNEF_ELEMENTS_PER_ENTRY * (maxAttachments + 1L));
        if (structure.elements() > maxElements) {
            LOGGER.info("TNEF part of mail {} contains {} attributes and MAPI values (more than {}), leaving it untouched",
                mail.getName(), structure.elements(), maxElements);
            return Optional.empty();
        }
        long declaredRtfSize = UnwrapTnef.declaredRtfSize(tnef);
        if (declaredRtfSize > maxRtfSize) {
            LOGGER.info("TNEF part of mail {} declares {} bytes of compressed RTF (more than {}), leaving it untouched",
                mail.getName(), declaredRtfSize, maxRtfSize);
            return Optional.empty();
        }

        return parseWithinRtfLimits(mail, tnef);
    }

    /**
     * Apache POI refuses compressed RTF properties declaring more than its compressed RTF limits, or whose content
     * decompresses to more than their declared size: such TNEF parts are left untouched without warning, as any
     * legit but too big rich text body would be. Other parsing failures (corrupted TNEF) propagate.
     */
    private Optional<HMEFMessage> parseWithinRtfLimits(Mail mail, byte[] tnefBytes) throws IOException {
        try {
            return Optional.of(new HMEFMessage(new ByteArrayInputStream(tnefBytes)));
        } catch (RecordFormatException e) {
            if (!isCompressedRtfRefusal(e)) {
                throw e;
            }
            LOGGER.info("TNEF part of mail {} has a compressed RTF property refused by the Apache POI limits ({}), leaving it untouched",
                mail.getName(), e.getMessage());
            return Optional.empty();
        }
    }

    private static boolean isCompressedRtfRefusal(RecordFormatException e) {
        return Arrays.stream(e.getStackTrace())
            .map(StackTraceElement::getClassName)
            .anyMatch(COMPRESSED_RTF_CLASSES::contains);
    }

    private void addRtfBody(HMEFMessage hmefMessage, List<ExtractedFile> extracted) {
        if (!includeRtfBody) {
            return;
        }
        String rtfBody = hmefMessage.getBody();
        if (Strings.isNullOrEmpty(rtfBody)) {
            return;
        }
        // POI decodes the RTF bytes as ISO-8859-1: encoding back yields the original bytes
        extracted.add(new ExtractedFile(UnwrapTnef.RTF_BODY_FILENAME, rtfBody.getBytes(StandardCharsets.ISO_8859_1)));
    }

    /**
     * @return the number of attachments that could not be extracted
     */
    private static int extractAttachments(Mail mail, List<Attachment> attachments, List<ExtractedFile> extracted) {
        int failures = 0;
        for (int i = 0; i < attachments.size(); i++) {
            Attachment attachment = attachments.get(i);
            ExtractedFile file;
            try {
                // Throws IllegalArgumentException when the attachment has no data section (eg embedded messages)
                file = new ExtractedFile(attachmentFilename(attachment, i), attachment.getContents());
            } catch (RuntimeException e) {
                failures++;
                LOGGER.warn("Could not extract attachment {} of the TNEF part of mail {}", i + 1, mail.getName(), e);
                continue;
            }
            extracted.add(file);
        }
        return failures;
    }

    /**
     * Sanitized long filename, else sanitized short filename, else a generated name. Sanitized before guessing the
     * content type from it.
     */
    private static String attachmentFilename(Attachment attachment, int index) {
        return Stream.of(attachment.getLongFilename(), attachment.getFilename())
            .filter(Objects::nonNull)
            .map(UnwrapTnef::sanitizeFilename)
            .filter(name -> !name.isEmpty())
            .findFirst()
            .orElse(UnwrapTnef.DEFAULT_ATTACHMENT_NAME + "-" + (index + 1));
    }
}
