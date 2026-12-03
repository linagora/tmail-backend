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
import java.io.InputStream;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;

import jakarta.activation.DataHandler;
import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;

import org.apache.james.util.Size;
import org.apache.mailet.Mail;
import org.apache.mailet.base.GenericMailet;
import org.apache.poi.hmef.Attachment;
import org.apache.poi.hmef.CompressedRTF;
import org.apache.poi.hmef.HMEFMessage;
import org.apache.poi.hmef.attribute.MAPIAttribute;
import org.apache.poi.hmef.attribute.MAPIRtfAttribute;
import org.apache.poi.hmef.attribute.TNEFAttribute;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;

/**
 * UnwrapTnef replaces TNEF attachments (<code>winmail.dat</code>, <code>application/ms-tnef</code>) sent by
 * Microsoft Outlook in "Rich Text" format by the regular attachments they contain, so that webmail and
 * JMAP users can access them.
 *
 * <p>The whole MIME tree is walked (nested multiparts included). A part is considered as TNEF when its
 * Content-Type is <code>application/ms-tnef</code> or <code>application/vnd.ms-tnef</code>, or when its
 * filename is <code>winmail.dat</code> (case-insensitive). Each such part is replaced by one
 * <code>attachment</code> part per file embedded in the TNEF container (base64 encoded, Content-Type guessed
 * from the file extension, defaulting to <code>application/octet-stream</code>).</p>
 *
 * <p>The mail is left untouched when:</p>
 * <ul>
 *     <li>it contains, at any depth, a signed or encrypted part (<code>multipart/signed</code>,
 *     <code>multipart/encrypted</code>, <code>application/pkcs7-mime</code>): re-serializing the MIME tree
 *     could invalidate the signature, so even TNEF parts outside of the signed part are left alone</li>
 *     <li>its MIME structure nests more than 16 multiparts: the MIME tree is never walked deeper, which bounds
 *     the processing of maliciously nested mails</li>
 *     <li>a TNEF part can not be parsed (a warning is logged; the mail is never failed nor dropped)</li>
 * </ul>
 * <p>The MIME tree is walked once: mails without TNEF part are left untouched at the cost of that walk only.</p>
 *
 * <p>Filenames read from the TNEF container are untrusted: control characters (including CR and LF) and Unicode
 * line separators are removed, as well as any leading path, before they are written to MIME headers. A generated
 * name is used when nothing is left.</p>
 * <p>A given TNEF part is left untouched when it exceeds <code>maxTnefSize</code>, when it contains more than
 * <code>maxAttachments</code> files, or when there is nothing to extract from it.</p>
 *
 * <p>When some files of a TNEF part can not be extracted (for instance embedded Outlook messages, which carry
 * no data section), the other files are extracted and the original TNEF part is kept as well, regardless of
 * <code>keepOriginal</code>, so that no data is lost. A warning is logged.</p>
 *
 * <p>Apache POI bounds the size of each TNEF record it parses (1 MB for MAPI properties by default: a rich text
 * body with inline images easily exceeds it). Upon initialization this mailet raises these limits to at least
 * <code>maxTnefSize</code>. These limits are JVM-wide static settings of Apache POI: they are never lowered,
 * and the highest <code>maxTnefSize</code> of all UnwrapTnef instances applies to every POI user of the JVM.</p>
 *
 * <p>Configuration parameters:</p>
 * <ul>
 *     <li><b>includeRtfBody</b> (optional, default <code>true</code>): when the TNEF container carries a
 *     rich text body, add it as a <code>message.rtf</code> attachment.</li>
 *     <li><b>keepOriginal</b> (optional, default <code>false</code>): keep the original
 *     <code>winmail.dat</code> part next to the extracted attachments.</li>
 *     <li><b>maxTnefSize</b> (optional, default <code>20M</code>): TNEF parts whose decoded size exceeds this
 *     value are left untouched. Units: B, K, M, G.</li>
 *     <li><b>maxAttachments</b> (optional, default <code>100</code>): TNEF parts containing more files than this
 *     value are left untouched.</li>
 * </ul>
 *
 * <p>Sample configuration, to be placed in the <code>local-delivery</code> processor before
 * <code>TmailLocalDelivery</code>:</p>
 * <pre><code>
 * &lt;mailet match="All" class="com.linagora.tmail.mailet.UnwrapTnef"&gt;
 *   &lt;includeRtfBody&gt;true&lt;/includeRtfBody&gt;
 *   &lt;keepOriginal&gt;false&lt;/keepOriginal&gt;
 *   &lt;maxTnefSize&gt;20M&lt;/maxTnefSize&gt;
 *   &lt;maxAttachments&gt;100&lt;/maxAttachments&gt;
 * &lt;/mailet&gt;
 * &lt;mailet match="All" class="com.linagora.tmail.mailets.TmailLocalDelivery"/&gt;
 * </code></pre>
 */
public class UnwrapTnef extends GenericMailet {
    private static final Logger LOGGER = LoggerFactory.getLogger(UnwrapTnef.class);

    static final String INCLUDE_RTF_BODY = "includeRtfBody";
    static final String KEEP_ORIGINAL = "keepOriginal";
    static final String MAX_TNEF_SIZE = "maxTnefSize";
    static final String MAX_ATTACHMENTS = "maxAttachments";

    static final String RTF_BODY_FILENAME = "message.rtf";
    private static final String DEFAULT_MAX_TNEF_SIZE = "20M";
    private static final int DEFAULT_MAX_ATTACHMENTS = 100;
    static final int MAX_MIME_DEPTH = 16;
    private static final String DEFAULT_ATTACHMENT_NAME = "attachment";
    // Control characters (CR, LF, NUL, NEL...) and Unicode line/paragraph separators must never reach MIME headers
    private static final Pattern HEADER_UNSAFE_CHARACTERS = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");
    private static final String WINMAIL_DAT = "winmail.dat";
    private static final String TNEF_CONTENT_TYPE = "application/ms-tnef";
    private static final String OCTET_STREAM = "application/octet-stream";
    private static final List<String> TNEF_MIME_TYPES = ImmutableList.of(TNEF_CONTENT_TYPE, "application/vnd.ms-tnef");
    private static final List<String> SIGNED_OR_ENCRYPTED_MIME_TYPES = ImmutableList.of("multipart/signed", "multipart/encrypted",
        "application/pkcs7-mime", "application/x-pkcs7-mime");
    private static final Map<String, String> EXTRA_CONTENT_TYPES = ImmutableMap.<String, String>builder()
        .put("doc", "application/msword")
        .put("dot", "application/msword")
        .put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        .put("dotx", "application/vnd.openxmlformats-officedocument.wordprocessingml.template")
        .put("docm", "application/vnd.ms-word.document.macroEnabled.12")
        .put("xls", "application/vnd.ms-excel")
        .put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        .put("xlsm", "application/vnd.ms-excel.sheet.macroEnabled.12")
        .put("ppt", "application/vnd.ms-powerpoint")
        .put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation")
        .put("pptm", "application/vnd.ms-powerpoint.presentation.macroEnabled.12")
        .put("odt", "application/vnd.oasis.opendocument.text")
        .put("ods", "application/vnd.oasis.opendocument.spreadsheet")
        .put("odp", "application/vnd.oasis.opendocument.presentation")
        .put("pdf", "application/pdf")
        .put("rtf", "application/rtf")
        .put("txt", "text/plain")
        .put("csv", "text/csv")
        .put("htm", "text/html")
        .put("html", "text/html")
        .put("xml", "application/xml")
        .put("json", "application/json")
        .put("msg", "application/vnd.ms-outlook")
        .put("eml", "message/rfc822")
        .put("ics", "text/calendar")
        .put("vcf", "text/vcard")
        .put("zip", "application/zip")
        .put("7z", "application/x-7z-compressed")
        .put("gz", "application/gzip")
        .put("png", "image/png")
        .put("jpg", "image/jpeg")
        .put("jpeg", "image/jpeg")
        .put("gif", "image/gif")
        .put("bmp", "image/bmp")
        .put("tif", "image/tiff")
        .put("tiff", "image/tiff")
        .put("svg", "image/svg+xml")
        .put("webp", "image/webp")
        .put("mp3", "audio/mpeg")
        .put("wav", "audio/wav")
        .put("mp4", "video/mp4")
        .build();

    @FunctionalInterface
    private interface Action {
        void apply() throws MessagingException;
    }

    private record Extraction(List<MimeBodyPart> parts, boolean keepOriginal) {
    }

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
     * Modifications to apply to a mail. Aborted plans (signed or encrypted part, excessive depth) are never applied.
     */
    private static final class Plan {
        private final Mail mail;
        private final List<Action> actions = new ArrayList<>();
        private boolean aborted = false;

        private Plan(Mail mail) {
            this.mail = mail;
        }

        void abort() {
            aborted = true;
        }

        boolean isApplicable() {
            return !aborted && !actions.isEmpty();
        }
    }

    private record Configuration(boolean includeRtfBody, boolean keepOriginal, long maxTnefSize, int maxAttachments) {
    }

    private Configuration configuration;

    @Override
    public void init() throws MessagingException {
        configuration = new Configuration(
            getInitParameter(INCLUDE_RTF_BODY, true),
            getInitParameter(KEEP_ORIGINAL, false),
            parseMaxTnefSize(getInitParameter(MAX_TNEF_SIZE, DEFAULT_MAX_TNEF_SIZE)),
            parseMaxAttachments(getInitParameter(MAX_ATTACHMENTS, String.valueOf(DEFAULT_MAX_ATTACHMENTS))));
        raisePoiRecordLimits(configuration);
    }

    /**
     * Apache POI record limits are JVM-wide static settings: only ever raise them.
     */
    private static synchronized void raisePoiRecordLimits(Configuration configuration) {
        int minimum = Math.toIntExact(configuration.maxTnefSize());
        raiseLimit(MAPIAttribute::getMaxRecordLength, MAPIAttribute::setMaxRecordLength, minimum);
        raiseLimit(TNEFAttribute::getMaxRecordLength, TNEFAttribute::setMaxRecordLength, minimum);
        raiseLimit(MAPIRtfAttribute::getMaxRecordLength, MAPIRtfAttribute::setMaxRecordLength, minimum);
        raiseLimit(CompressedRTF::getMaxRecordLength, CompressedRTF::setMaxRecordLength, minimum);
    }

    private static void raiseLimit(IntSupplier getter, IntConsumer setter, int minimum) {
        if (getter.getAsInt() < minimum) {
            setter.accept(minimum);
        }
    }

    private static long parseMaxTnefSize(String value) throws MessagingException {
        long bytes;
        try {
            bytes = Size.parse(value).asBytes();
        } catch (Exception e) {
            throw new MessagingException("Invalid " + MAX_TNEF_SIZE + ": " + value, e);
        }
        if (bytes <= 0 || bytes >= Integer.MAX_VALUE) {
            throw new MessagingException(MAX_TNEF_SIZE + " must be strictly positive and lower than 2G, got " + value);
        }
        return bytes;
    }

    private static int parseMaxAttachments(String value) throws MessagingException {
        int parsed;
        try {
            parsed = Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new MessagingException("Invalid " + MAX_ATTACHMENTS + ": " + value, e);
        }
        if (parsed <= 0) {
            throw new MessagingException(MAX_ATTACHMENTS + " must be strictly positive, got " + value);
        }
        return parsed;
    }

    @Override
    public String getMailetInfo() {
        return "UnwrapTnef Mailet";
    }

    @Override
    public void service(Mail mail) {
        try {
            MimeMessage message = mail.getMessage();
            Plan plan = plan(mail, message);
            if (!plan.isApplicable()) {
                return;
            }
            for (Action action : plan.actions) {
                action.apply();
            }
            message.saveChanges();
            LOGGER.info("Unwrapped TNEF attachment(s) of mail {}", mail.getName());
        } catch (Exception e) {
            LOGGER.warn("Failed to unwrap TNEF attachment(s) of mail {}, leaving it untouched", mail.getName(), e);
        }
    }

    /**
     * Computes the modifications to apply in a single bounded walk of the MIME tree, without touching the message.
     * The walk stops as soon as a signed or encrypted part, or a structure deeper than {@link #MAX_MIME_DEPTH},
     * is met: the plan is then not applicable and the message is left untouched. Parsing failures propagate and
     * leave the message untouched as well.
     */
    private Plan plan(Mail mail, MimeMessage message) throws MessagingException, IOException {
        Plan plan = new Plan(mail);
        if (isSignedOrEncrypted(message)) {
            plan.abort();
        } else if (message.isMimeType("multipart/*")) {
            if (message.getContent() instanceof MimeMultipart multipart) {
                planMultipart(plan, message, multipart, MimeDepth.ROOT);
            }
        } else if (isTnef(message)) {
            extract(mail, message).ifPresent(extraction -> plan.actions.add(() -> replaceMessageContent(message, extraction)));
        }
        return plan;
    }

    private boolean planMultipart(Plan plan, Part owner, MimeMultipart multipart, MimeDepth depth) throws MessagingException, IOException {
        if (depth.exceedsLimit()) {
            LOGGER.info("Mail {} has a MIME structure deeper than {} levels, leaving it untouched", plan.mail.getName(), MAX_MIME_DEPTH);
            plan.abort();
            return false;
        }
        boolean changed = false;
        for (int i = 0; i < multipart.getCount() && !plan.aborted; i++) {
            // Non short-circuiting: every child must be planned
            changed |= planChild(plan, multipart, multipart.getBodyPart(i), depth);
        }
        if (changed) {
            // Re-attach the modified multipart once all its children were processed
            plan.actions.add(() -> owner.setContent(multipart));
        }
        return changed;
    }

    private boolean planChild(Plan plan, MimeMultipart parent, BodyPart child, MimeDepth depth) throws MessagingException, IOException {
        if (isSignedOrEncrypted(child)) {
            plan.abort();
            return false;
        }
        if (child.isMimeType("multipart/*")) {
            return child.getContent() instanceof MimeMultipart nested && planMultipart(plan, child, nested, depth.deeper());
        }
        if (!isTnef(child)) {
            return false;
        }
        Optional<Extraction> extraction = extract(plan.mail, child);
        extraction.ifPresent(value -> plan.actions.add(() -> replacePart(parent, child, value)));
        return extraction.isPresent();
    }

    private void replacePart(MimeMultipart multipart, BodyPart tnefPart, Extraction extraction) throws MessagingException {
        int index = indexOf(multipart, tnefPart);
        int insertAt = index;
        if (extraction.keepOriginal()) {
            insertAt++;
        } else {
            multipart.removeBodyPart(index);
        }
        for (MimeBodyPart part : extraction.parts()) {
            multipart.addBodyPart(part, insertAt++);
        }
    }

    private static int indexOf(MimeMultipart multipart, BodyPart part) throws MessagingException {
        for (int i = 0; i < multipart.getCount(); i++) {
            if (multipart.getBodyPart(i) == part) {
                return i;
            }
        }
        throw new MessagingException("TNEF part no longer found in its multipart");
    }

    private void replaceMessageContent(MimeMessage message, Extraction extraction) throws MessagingException {
        MimeMultipart multipart = new MimeMultipart("mixed");
        if (extraction.keepOriginal()) {
            multipart.addBodyPart(copyOfTnefMessageContent(message));
        }
        for (MimeBodyPart part : extraction.parts()) {
            multipart.addBodyPart(part);
        }
        message.setContent(multipart);
        message.removeHeader("Content-Transfer-Encoding");
        message.removeHeader("Content-Disposition");
    }

    private MimeBodyPart copyOfTnefMessageContent(MimeMessage message) throws MessagingException {
        try (InputStream inputStream = message.getInputStream()) {
            String filename = Optional.ofNullable(safeFilename(message)).orElse(WINMAIL_DAT);
            return attachmentPart(filename, TNEF_CONTENT_TYPE, inputStream.readAllBytes());
        } catch (IOException e) {
            throw new MessagingException("Failed to read TNEF content", e);
        }
    }

    private Optional<Extraction> extract(Mail mail, Part tnefPart) throws MessagingException, IOException {
        Optional<HMEFMessage> maybeTnef = parseWithinLimits(mail, tnefPart);
        if (maybeTnef.isEmpty()) {
            return Optional.empty();
        }

        ImmutableList.Builder<MimeBodyPart> parts = ImmutableList.builder();
        rtfBodyPart(maybeTnef.get()).ifPresent(parts::add);
        int failures = extractAttachments(mail, maybeTnef.get().getAttachments(), parts);

        List<MimeBodyPart> result = parts.build();
        if (result.isEmpty()) {
            return Optional.empty();
        }
        if (failures > 0) {
            LOGGER.warn("{} attachment(s) of the TNEF part of mail {} could not be extracted, keeping the original TNEF part",
                failures, mail.getName());
        }
        return Optional.of(new Extraction(result, configuration.keepOriginal() || failures > 0));
    }

    private Optional<HMEFMessage> parseWithinLimits(Mail mail, Part tnefPart) throws MessagingException, IOException {
        Optional<byte[]> tnefBytes = readBounded(tnefPart);
        if (tnefBytes.isEmpty()) {
            LOGGER.info("TNEF part of mail {} exceeds {} bytes, leaving it untouched", mail.getName(), configuration.maxTnefSize());
            return Optional.empty();
        }

        HMEFMessage hmefMessage = new HMEFMessage(new ByteArrayInputStream(tnefBytes.get()));
        int attachmentCount = hmefMessage.getAttachments().size();
        if (attachmentCount > configuration.maxAttachments()) {
            LOGGER.info("TNEF part of mail {} contains {} attachments (more than {}), leaving it untouched",
                mail.getName(), attachmentCount, configuration.maxAttachments());
            return Optional.empty();
        }
        return Optional.of(hmefMessage);
    }

    private Optional<MimeBodyPart> rtfBodyPart(HMEFMessage hmefMessage) throws MessagingException {
        if (!configuration.includeRtfBody()) {
            return Optional.empty();
        }
        String rtfBody = hmefMessage.getBody();
        if (Strings.isNullOrEmpty(rtfBody)) {
            return Optional.empty();
        }
        // POI decodes the RTF bytes as ISO-8859-1: encoding back yields the original bytes
        return Optional.of(attachmentPart(RTF_BODY_FILENAME, "application/rtf", rtfBody.getBytes(StandardCharsets.ISO_8859_1)));
    }

    /**
     * @return the number of attachments that could not be extracted
     */
    private static int extractAttachments(Mail mail, List<Attachment> attachments, ImmutableList.Builder<MimeBodyPart> parts) throws MessagingException {
        int failures = 0;
        for (int i = 0; i < attachments.size(); i++) {
            Attachment attachment = attachments.get(i);
            byte[] contents;
            String filename;
            try {
                // Throws IllegalArgumentException when the attachment has no data section (eg embedded messages)
                contents = attachment.getContents();
                filename = attachmentFilename(attachment, i);
            } catch (RuntimeException e) {
                failures++;
                LOGGER.warn("Could not extract attachment {} of the TNEF part of mail {}", i + 1, mail.getName(), e);
                continue;
            }
            parts.add(attachmentPart(filename, guessContentType(filename), contents));
        }
        return failures;
    }

    private Optional<byte[]> readBounded(Part part) throws MessagingException, IOException {
        long maxTnefSize = configuration.maxTnefSize();
        try (InputStream inputStream = part.getInputStream()) {
            byte[] bytes = inputStream.readNBytes(Math.toIntExact(maxTnefSize + 1));
            if (bytes.length > maxTnefSize) {
                return Optional.empty();
            }
            return Optional.of(bytes);
        }
    }

    private static String attachmentFilename(Attachment attachment, int index) {
        return Optional.ofNullable(Strings.emptyToNull(attachment.getLongFilename()))
            .or(() -> Optional.ofNullable(Strings.emptyToNull(attachment.getFilename())))
            .map(UnwrapTnef::removeHeaderUnsafeCharacters)
            .map(UnwrapTnef::stripPath)
            .map(String::trim)
            .filter(name -> !name.isEmpty())
            .orElse("attachment-" + (index + 1));
    }

    private static String stripPath(String filename) {
        int lastSeparator = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
        return filename.substring(lastSeparator + 1);
    }

    @VisibleForTesting
    static String guessContentType(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot >= 0 && dot < filename.length() - 1) {
            String extension = filename.substring(dot + 1).toLowerCase(Locale.US);
            String knownType = EXTRA_CONTENT_TYPES.get(extension);
            if (knownType != null) {
                return knownType;
            }
        }
        return Optional.ofNullable(URLConnection.guessContentTypeFromName(filename))
            .orElse(OCTET_STREAM);
    }

    private static String removeHeaderUnsafeCharacters(String value) {
        return HEADER_UNSAFE_CHARACTERS.matcher(value).replaceAll("");
    }

    @VisibleForTesting
    static MimeBodyPart attachmentPart(String filename, String contentType, byte[] contents) throws MessagingException {
        // Filenames come from the (untrusted) TNEF container: defend against header injection
        String safeFilename = Optional.of(removeHeaderUnsafeCharacters(filename).trim())
            .filter(name -> !name.isEmpty())
            .orElse(DEFAULT_ATTACHMENT_NAME);
        String safeContentType = HEADER_UNSAFE_CHARACTERS.matcher(contentType).find() ? OCTET_STREAM : contentType;
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(contents, safeContentType)));
        part.setHeader("Content-Type", safeContentType);
        part.setDisposition(Part.ATTACHMENT);
        // Non-ASCII filenames are encoded following RFC 2231 (mail.mime.encodeparameters defaults to true)
        part.setFileName(safeFilename);
        part.setHeader("Content-Transfer-Encoding", "base64");
        return part;
    }

    private static boolean isTnef(Part part) throws MessagingException {
        for (String mimeType : TNEF_MIME_TYPES) {
            if (part.isMimeType(mimeType)) {
                return true;
            }
        }
        return WINMAIL_DAT.equalsIgnoreCase(safeFilename(part));
    }

    private static String safeFilename(Part part) {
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
