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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 * from the file extension, defaulting to <code>application/octet-stream</code>; <code>message/*</code> types, which
 * can not be base64 encoded, become <code>application/octet-stream</code> too).</p>
 *
 * <p>When the TNEF part is an alternative of a <code>multipart/alternative</code>, the extracted files (and the
 * original TNEF part when kept) are not added as alternatives, which mail clients would hide: the TNEF part is
 * removed from the alternative and the files are attached next to it, in its enclosing
 * <code>multipart/mixed</code> or in a new <code>multipart/mixed</code> wrapping the alternative. An alternative
 * left empty is dropped.</p>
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
 * <p>The MIME tree is walked once, recording TNEF parts without parsing them: mails without TNEF part are left
 * untouched at the cost of that walk only, and TNEF parts are only parsed once the walk completed without meeting
 * a signed or encrypted part nor an excessive depth.</p>
 *
 * <p>Filenames are untrusted (they come from the TNEF container or from the original part headers): control
 * characters (including CR and LF), Unicode format characters (such as bidirectional overrides) and line
 * separators are removed, as well as any leading path, before they are written to MIME headers. A generated name
 * is used when nothing is left.</p>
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
    // Control characters (CR, LF, NUL, NEL...), format characters (bidi overrides such as U+202E...) and Unicode
    // line/paragraph separators must never reach MIME headers
    private static final Pattern HEADER_UNSAFE_CHARACTERS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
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
     * A multipart of the MIME tree, with the part owning it and its enclosing container ({@code null} for the root).
     */
    private record Container(Part owner, MimeMultipart multipart, Container parent, boolean alternative, boolean mixed) {
        static Container of(Part owner, MimeMultipart multipart, Container parent) throws MessagingException {
            return new Container(owner, multipart, parent,
                owner.isMimeType("multipart/alternative"), owner.isMimeType("multipart/mixed"));
        }

        boolean hasMixedParent() {
            return parent != null && parent.mixed();
        }
    }

    /**
     * A TNEF part found in the MIME tree. The container is {@code null} when the message itself is the TNEF part.
     */
    private record TnefCandidate(Part part, Container container) {
    }

    /**
     * Result of the walk of the MIME tree: TNEF candidates and multiparts (children first), recorded without parsing
     * any TNEF content. Aborted scans (signed or encrypted part, excessive depth) must leave the mail untouched.
     */
    private static final class Scan {
        private final Mail mail;
        private final List<TnefCandidate> candidates = new ArrayList<>();
        private final List<Container> containers = new ArrayList<>();
        private boolean aborted = false;

        private Scan(Mail mail) {
            this.mail = mail;
        }

        Mail mail() {
            return mail;
        }

        void add(TnefCandidate candidate) {
            candidates.add(candidate);
        }

        void add(Container container) {
            containers.add(container);
        }

        List<TnefCandidate> candidates() {
            return candidates;
        }

        List<Container> containers() {
            return containers;
        }

        void abort() {
            aborted = true;
        }

        boolean isAborted() {
            return aborted;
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
            Scan scan = scan(mail, message);
            if (scan.isAborted() || scan.candidates().isEmpty()) {
                return;
            }
            List<Action> actions = plan(scan);
            if (actions.isEmpty()) {
                return;
            }
            for (Action action : actions) {
                action.apply();
            }
            message.saveChanges();
            LOGGER.info("Unwrapped TNEF attachment(s) of mail {}", mail.getName());
        } catch (Exception e) {
            LOGGER.warn("Failed to unwrap TNEF attachment(s) of mail {}, leaving it untouched", mail.getName(), e);
        }
    }

    /**
     * Single bounded walk of the MIME tree, recording TNEF candidates without parsing them. The walk stops as soon as
     * a signed or encrypted part, or a structure deeper than {@link #MAX_MIME_DEPTH}, is met: the scan is then
     * aborted and the message is left untouched.
     */
    private Scan scan(Mail mail, MimeMessage message) throws MessagingException, IOException {
        Scan scan = new Scan(mail);
        if (isSignedOrEncrypted(message)) {
            abortOnSignedOrEncryptedPart(scan);
        } else if (message.isMimeType("multipart/*")) {
            scanMultipartPart(scan, message, null, MimeDepth.ROOT);
        } else if (isTnef(message)) {
            scan.add(new TnefCandidate(message, null));
        }
        return scan;
    }

    private void scanMultipartPart(Scan scan, Part part, Container parent, MimeDepth depth) throws MessagingException, IOException {
        if (part.getContent() instanceof MimeMultipart multipart) {
            scanMultipart(scan, Container.of(part, multipart, parent), depth);
        }
    }

    private void scanMultipart(Scan scan, Container container, MimeDepth depth) throws MessagingException, IOException {
        if (depth.exceedsLimit()) {
            LOGGER.info("Mail {} has a MIME structure deeper than {} levels, leaving it untouched", scan.mail().getName(), MAX_MIME_DEPTH);
            scan.abort();
            return;
        }
        MimeMultipart multipart = container.multipart();
        for (int i = 0; i < multipart.getCount() && !scan.isAborted(); i++) {
            scanChild(scan, container, multipart.getBodyPart(i), depth);
        }
        // Recorded after its children, so that modified multiparts are re-attached from the innermost one
        scan.add(container);
    }

    private void scanChild(Scan scan, Container container, BodyPart child, MimeDepth depth) throws MessagingException, IOException {
        if (isSignedOrEncrypted(child)) {
            abortOnSignedOrEncryptedPart(scan);
        } else if (child.isMimeType("multipart/*")) {
            scanMultipartPart(scan, child, container, depth.deeper());
        } else if (isTnef(child)) {
            scan.add(new TnefCandidate(child, container));
        }
    }

    private static void abortOnSignedOrEncryptedPart(Scan scan) {
        LOGGER.debug("Mail {} contains a signed or encrypted part, leaving it untouched", scan.mail().getName());
        scan.abort();
    }

    /**
     * Parses the TNEF candidates of a successful scan and computes the modifications to apply, without touching the
     * message, so that any parsing failure leaves it untouched.
     */
    private List<Action> plan(Scan scan) throws MessagingException, IOException {
        List<Action> actions = new ArrayList<>();
        Set<MimeMultipart> modifiedMultiparts = new HashSet<>();
        // Parts taken out of a multipart/alternative, to be attached next to it rather than as alternatives
        Map<MimeMultipart, List<BodyPart>> movedOutOfAlternatives = new HashMap<>();
        for (TnefCandidate candidate : scan.candidates()) {
            extract(scan.mail(), candidate.part()).ifPresent(extraction -> {
                actions.add(replacement(candidate, extraction, movedOutOfAlternatives));
                markModified(candidate.container(), modifiedMultiparts);
            });
        }
        // Re-attach the modified multiparts once all their children were processed, innermost first
        scan.containers().stream()
            .filter(container -> modifiedMultiparts.contains(container.multipart()))
            .forEach(container -> actions.add(reattachment(container,
                movedOutOfAlternatives.getOrDefault(container.multipart(), ImmutableList.of()))));
        return actions;
    }

    private Action replacement(TnefCandidate candidate, Extraction extraction, Map<MimeMultipart, List<BodyPart>> movedOutOfAlternatives) {
        Container container = candidate.container();
        if (container == null) {
            return () -> replaceMessageContent((MimeMessage) candidate.part(), extraction);
        }
        BodyPart tnefPart = (BodyPart) candidate.part();
        if (!container.alternative()) {
            return () -> replacePart(container.multipart(), tnefPart, extraction);
        }
        // Extracted files are not alternative representations of the message: move them next to the alternative
        movedOutOfAlternatives.computeIfAbsent(container.multipart(), key -> new ArrayList<>())
            .addAll(partsMovedOutOfAlternative(tnefPart, extraction));
        return () -> container.multipart().removeBodyPart(tnefPart);
    }

    private static List<BodyPart> partsMovedOutOfAlternative(BodyPart tnefPart, Extraction extraction) {
        ImmutableList.Builder<BodyPart> parts = ImmutableList.builder();
        if (extraction.keepOriginal()) {
            parts.add(tnefPart);
        }
        return parts.addAll(extraction.parts()).build();
    }

    private static Action reattachment(Container container, List<BodyPart> movedOutOfAlternative) {
        if (movedOutOfAlternative.isEmpty()) {
            return () -> container.owner().setContent(container.multipart());
        }
        if (container.hasMixedParent()) {
            return () -> attachNextToAlternative(container, movedOutOfAlternative);
        }
        return () -> wrapAlternative(container, movedOutOfAlternative);
    }

    /**
     * The alternative already lives in a multipart/mixed: add the moved parts right after it in there, dropping the
     * alternative if nothing is left in it.
     */
    private static void attachNextToAlternative(Container alternative, List<BodyPart> movedParts) throws MessagingException {
        MimeMultipart mixed = alternative.parent().multipart();
        BodyPart alternativePart = (BodyPart) alternative.owner();
        int insertAt = indexOf(mixed, alternativePart);
        if (alternative.multipart().getCount() == 0) {
            mixed.removeBodyPart(insertAt);
        } else {
            alternativePart.setContent(alternative.multipart());
            insertAt++;
        }
        for (BodyPart part : movedParts) {
            mixed.addBodyPart(part, insertAt++);
        }
    }

    /**
     * Replaces the alternative, in its owner, by a new multipart/mixed holding the alternative (unless nothing is
     * left in it) followed by the moved parts.
     */
    private static void wrapAlternative(Container alternative, List<BodyPart> movedParts) throws MessagingException {
        MimeMultipart mixed = new MimeMultipart("mixed");
        if (alternative.multipart().getCount() > 0) {
            MimeBodyPart alternativePart = new MimeBodyPart();
            alternativePart.setContent(alternative.multipart());
            mixed.addBodyPart(alternativePart);
        }
        for (BodyPart part : movedParts) {
            mixed.addBodyPart(part);
        }
        alternative.owner().setContent(mixed);
    }

    private static void markModified(Container container, Set<MimeMultipart> modifiedMultiparts) {
        for (Container current = container; current != null; current = current.parent()) {
            modifiedMultiparts.add(current.multipart());
        }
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

    /**
     * Attachments are base64 encoded, which RFC 2046 forbids for message/* (eg message/rfc822 for .eml files): such
     * types, as well as types carrying header unsafe characters, fall back to application/octet-stream.
     */
    private static String base64CompatibleContentType(String contentType) {
        if (HEADER_UNSAFE_CHARACTERS.matcher(contentType).find() || contentType.toLowerCase(Locale.US).startsWith("message/")) {
            return OCTET_STREAM;
        }
        return contentType;
    }

    private static String removeHeaderUnsafeCharacters(String value) {
        return HEADER_UNSAFE_CHARACTERS.matcher(value).replaceAll("");
    }

    @VisibleForTesting
    static MimeBodyPart attachmentPart(String filename, String contentType, byte[] contents) throws MessagingException {
        // Single sanitization point for every attachment: filenames come from the (untrusted) TNEF container or
        // from the decoded MIME headers of the original part. Defend against header injection.
        String safeFilename = Optional.of(removeHeaderUnsafeCharacters(filename).trim())
            .filter(name -> !name.isEmpty())
            .orElse(DEFAULT_ATTACHMENT_NAME);
        String safeContentType = base64CompatibleContentType(contentType);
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
