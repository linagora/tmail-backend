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
import java.io.OutputStream;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import jakarta.activation.DataHandler;
import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.internet.MimePart;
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
import org.apache.poi.util.RecordFormatException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;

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
 * <p>When the TNEF part lives, at any depth, in a <code>multipart/alternative</code> or a
 * <code>multipart/related</code>, the extracted files (and the original TNEF part when kept) are not added there,
 * where mail clients would hide them: the TNEF part is removed and the files are attached next to the outermost
 * alternative or related multipart enclosing it (for instance next to the outer alternative of
 * <code>alternative{text, alternative{html, winmail.dat}}</code>, or next to the alternative of
 * <code>alternative{mixed{text, winmail.dat}, html}</code>), in its enclosing <code>multipart/mixed</code> or in a new
 * <code>multipart/mixed</code> wrapping it. Multiparts left empty in there are dropped. A TNEF part in a
 * <code>multipart/mixed</code> without such ancestor is replaced in place.</p>
 *
 * <p>The mail is left untouched when:</p>
 * <ul>
 *     <li>it contains, at any depth, a signed or encrypted part (<code>multipart/signed</code>,
 *     <code>multipart/encrypted</code>, <code>application/pkcs7-mime</code>): re-serializing the MIME tree
 *     could invalidate the signature, so even TNEF parts outside of the signed part are left alone</li>
 *     <li>its MIME structure nests more than 16 multiparts: the MIME tree is never walked deeper, which bounds
 *     the processing of maliciously nested mails</li>
 *     <li>the unwrapped message would be larger than <code>maxOutputSize</code></li>
 *     <li>a TNEF part can not be parsed (a warning is logged; the mail is never failed nor dropped)</li>
 * </ul>
 * <p>The MIME tree is walked once, recording TNEF parts without parsing them: mails without TNEF part are left
 * untouched at the cost of that walk only, and TNEF parts are only parsed once the walk completed without meeting
 * a signed or encrypted part nor an excessive depth. The modifications are then computed and applied on a copy of
 * the message, which only replaces the original once fully modified: a failure at any step leaves the original
 * message untouched.</p>
 *
 * <p>Filenames are untrusted (they come from the TNEF container or from the original part headers): control
 * characters (including CR and LF), Unicode format characters (such as bidirectional overrides) and line
 * separators are removed, as well as any leading path, before they are used. A generated name is used when nothing
 * is left.</p>
 * <p>A given TNEF part is left untouched when it exceeds <code>maxTnefSize</code>, when it contains more than
 * <code>maxAttachments</code> files, or more than 1000 TNEF attributes and MAPI values per allowed file (plus 1000 for
 * the message, and at least 10000), when its compressed RTF properties declare more than <code>maxRtfSize</code> decompressed bytes, or
 * when there is nothing to extract from it. These limits are checked before parsing.</p>
 *
 * <p>When some files of a TNEF part can not be extracted (for instance embedded Outlook messages, which carry
 * no data section), the other files are extracted and the original TNEF part is kept as well, regardless of
 * <code>keepOriginal</code>, so that no data is lost. A warning is logged.</p>
 *
 * <p>Memory: Apache POI allocates each TNEF attribute and each MAPI value at its declared size, and keeps a MAPI value
 * cut short by the end of its attribute, completed with zeros. Before parsing, the structure of the TNEF part is
 * walked without allocating: a part with an attribute or a MAPI value declaring more bytes than its container holds
 * is malformed and left untouched (logged at WARN level). Every byte POI allocates is thus backed by the TNEF part.
 * The same walk counts the files and the objects POI would build, bounded as stated above.</p>
 *
 * <p>Apache POI also decompresses every compressed RTF property (LZFu output being capped by POI at its declared
 * size + 7 bytes) as soon as a TNEF part is parsed, whether <code>includeRtfBody</code> is set or not, without bounding
 * their number. Before parsing, the TNEF bytes are scanned for compressed RTF headers and the part is skipped when
 * their declared sizes add up to more than <code>maxRtfSize</code>. Headers found in embedded files (attached Outlook
 * messages, forwarded <code>winmail.dat</code>...) are conservatively counted too. While planning, a lower bound of
 * the size of the resulting message is maintained (the parts surely surviving unwrapping, plus the base64 content of
 * the extracted files, headers and boundaries not counted): mails whose surviving content alone already exceeds
 * <code>maxOutputSize</code> are neither copied nor parsed, and processing stops, before parsing any further TNEF
 * part, as soon as the lower bound exceeds it. The unwrapped message is finally serialized, without buffering, to
 * check its exact size before it replaces the original. Processing a mail thus holds, at most and roughly: the
 * message and its copy,
 * one TNEF part (<code>maxTnefSize</code>) and its parsed content, three times <code>maxRtfSize</code> (POI keeps
 * the decompressed RTF twice, and its compressed form) and the extracted files (bounded by
 * <code>maxOutputSize</code>), per concurrently processed mail.</p>
 *
 * <p>Apache POI bounds the size of the records it parses with JVM-wide static settings, shared by every POI user of
 * the JVM and every UnwrapTnef instance. Upon initialization this mailet:</p>
 * <ul>
 *     <li>raises the TNEF and MAPI attribute limits (1 MB by default for MAPI properties: a rich text body with
 *     inline images easily exceeds it) to at least <code>maxTnefSize</code>. They are never lowered: the highest
 *     <code>maxTnefSize</code> of all instances applies.</li>
 *     <li>lowers the compressed RTF limits (50 MB by default) to at most <code>maxRtfSize</code>. They are never
 *     raised: the smallest <code>maxRtfSize</code> of all instances applies. POI refuses a compressed RTF property
 *     declaring more than it: the TNEF part is then left untouched (logged at INFO level).</li>
 * </ul>
 *
 * <p>Configuration parameters:</p>
 * <ul>
 *     <li><b>includeRtfBody</b> (optional, default <code>true</code>): when the TNEF container carries a
 *     rich text body, add it as a <code>message.rtf</code> attachment.</li>
 *     <li><b>keepOriginal</b> (optional, default <code>false</code>): keep the original
 *     <code>winmail.dat</code> part next to the extracted attachments.</li>
 *     <li><b>maxTnefSize</b> (optional, default <code>14M</code>): TNEF parts whose decoded size exceeds this
 *     value are left untouched. Once base64 encoded again, the files of a 14M TNEF part take about 19M, which still
 *     fits the default <code>maxOutputSize</code>. Units: B, K, M, G.</li>
 *     <li><b>maxAttachments</b> (optional, default <code>100</code>): TNEF parts containing more files than this
 *     value are left untouched.</li>
 *     <li><b>maxRtfSize</b> (optional, default <code>16M</code>): TNEF parts whose compressed RTF properties declare
 *     more decompressed bytes than this value, in total, are left untouched. RTF stores pictures hex encoded, doubling
 *     their size: a rich text body with a few megabytes of inline pictures takes about twice as much. Units: B, K, M,
 *     G.</li>
 *     <li><b>maxOutputSize</b> (optional, default <code>20M</code>): mails which would be larger than this value
 *     once unwrapped are left untouched. Units: B, K, M, G.</li>
 * </ul>
 *
 * <p>Sample configuration, to be placed in the <code>local-delivery</code> processor before
 * <code>TmailLocalDelivery</code>:</p>
 * <pre><code>
 * &lt;mailet match="All" class="com.linagora.tmail.mailet.UnwrapTnef"&gt;
 *   &lt;includeRtfBody&gt;true&lt;/includeRtfBody&gt;
 *   &lt;keepOriginal&gt;false&lt;/keepOriginal&gt;
 *   &lt;maxTnefSize&gt;14M&lt;/maxTnefSize&gt;
 *   &lt;maxAttachments&gt;100&lt;/maxAttachments&gt;
 *   &lt;maxRtfSize&gt;16M&lt;/maxRtfSize&gt;
 *   &lt;maxOutputSize&gt;20M&lt;/maxOutputSize&gt;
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
    static final String MAX_RTF_SIZE = "maxRtfSize";
    static final String MAX_OUTPUT_SIZE = "maxOutputSize";

    static final String RTF_BODY_FILENAME = "message.rtf";
    private static final String DEFAULT_MAX_TNEF_SIZE = "14M";
    private static final int DEFAULT_MAX_ATTACHMENTS = 100;
    private static final String DEFAULT_MAX_RTF_SIZE = "16M";
    private static final String DEFAULT_MAX_OUTPUT_SIZE = "20M";
    static final int MAX_MIME_DEPTH = 16;
    private static final String DEFAULT_ATTACHMENT_NAME = "attachment";
    // Control characters (CR, LF, NUL, NEL...), format characters (bidi overrides such as U+202E...) and Unicode
    // line/paragraph separators must never reach MIME headers
    private static final Pattern HEADER_UNSAFE_CHARACTERS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
    private static final String WINMAIL_DAT = "winmail.dat";
    private static final String TNEF_CONTENT_TYPE = "application/ms-tnef";
    private static final String OCTET_STREAM = "application/octet-stream";
    // Compressed RTF header: compressed size, raw size, signature, CRC (little endian 32 bits integers)
    private static final int COMPRESSED_RTF_LZFU_SIGNATURE = 0x75465A4C;
    private static final int COMPRESSED_RTF_MELA_SIGNATURE = 0x414C454D;
    private static final int COMPRESSED_RTF_SIGNATURE_OFFSET = 8;
    private static final int COMPRESSED_RTF_HEADER_END_OFFSET = 8;
    private static final int TNEF_SIGNATURE = 0x223E9F78;
    private static final int TNEF_LEVEL_MESSAGE = 0x01;
    private static final int TNEF_LEVEL_ATTACHMENT = 0x02;
    private static final int TNEF_ID_ATTACH_RENDER_DATA = 0x9002;
    private static final int TNEF_ID_MAPI_PROPERTIES = 0x9003;
    private static final int TNEF_ID_ATTACHMENT = 0x9005;
    private static final int TNEF_GUID_LENGTH = 16;
    private static final int MAPI_MULTIVALUED_FLAG = 0x1000;
    private static final int MAPI_FIRST_NAMED_PROPERTY_ID = 0x8000;
    private static final int MAPI_TYPE_NULL = 0x0001;
    // Fixed length MAPI types, as Apache POI reads them (org.apache.poi.hsmf.datatypes.Types)
    private static final Map<Integer, Integer> MAPI_FIXED_LENGTHS = ImmutableMap.<Integer, Integer>builder()
        .put(MAPI_TYPE_NULL, 0)
        .put(0x0002, 2) // short
        .put(0x0003, 4) // long
        .put(0x0004, 4) // float
        .put(0x0005, 8) // double
        .put(0x0006, 8) // currency
        .put(0x0007, 8) // application time
        .put(0x000A, 4) // error
        .put(0x000B, 2) // boolean
        .put(0x0014, 8) // long long
        .put(0x0040, 8) // time
        .put(0x0048, 16) // class id
        .build();
    // ASCII string, unicode string, binary, directory: a length precedes each value
    private static final Set<Integer> MAPI_VARIABLE_LENGTH_TYPES = ImmutableSet.of(0x001E, 0x001F, 0x0102, 0x000D);
    // Objects (TNEF attributes and MAPI values) Apache POI may build for the message and for each attachment
    private static final long TNEF_ELEMENTS_PER_ENTRY = 1_000;
    private static final long MIN_TNEF_ELEMENTS = 10_000;
    private static final Set<String> COMPRESSED_RTF_CLASSES = ImmutableSet.of(CompressedRTF.class.getName(), MAPIRtfAttribute.class.getName());
    // Base64 encoding as performed by jakarta.mail: 76 characters lines
    private static final int BASE64_LINE_LENGTH = 76;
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

    /**
     * A modification of the copy of the message being unwrapped.
     */
    @FunctionalInterface
    interface Action {
        void apply() throws MessagingException;
    }

    private record Extraction(List<MimeBodyPart> parts, boolean keepOriginal, long encodedSize) {
    }

    /**
     * A file extracted from a TNEF part, its filename being already sanitized.
     */
    private record ExtractedFile(String filename, byte[] contents) {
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
     * Attachment parts extracted from a TNEF part, with a lower bound of their encoded size.
     */
    private static final class ExtractedParts {
        private final ImmutableList.Builder<MimeBodyPart> parts = ImmutableList.builder();
        private long encodedSize = 0;
        private boolean empty = true;

        void add(ExtractedFile file) throws MessagingException {
            parts.add(attachmentPart(file.filename(), guessContentType(file.filename()), file.contents()));
            encodedSize += file.minimumEncodedSize();
            empty = false;
        }

        boolean isEmpty() {
            return empty;
        }

        Extraction toExtraction(boolean keepOriginal) {
            return new Extraction(parts.build(), keepOriginal, encodedSize);
        }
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
     * Hiding containers (<code>multipart/alternative</code>, <code>multipart/related</code>) are not displayed as a
     * list of attachments by mail clients.
     */
    private record Container(Part owner, MimeMultipart multipart, Container parent, boolean hiding, boolean mixed) {
        static Container of(Part owner, MimeMultipart multipart, Container parent) throws MessagingException {
            boolean hiding = owner.isMimeType("multipart/alternative") || owner.isMimeType("multipart/related");
            return new Container(owner, multipart, parent, hiding, owner.isMimeType("multipart/mixed"));
        }

        boolean hasMixedParent() {
            return parent != null && parent.mixed();
        }

        /**
         * @return the outermost hiding container among this one and all its ancestors (whatever the containers in
         * between, a multipart/mixed nested in an alternative being hidden too), if any
         */
        Optional<Container> outermostHidingContainer() {
            Container outermost = null;
            for (Container current = this; current != null; current = current.parent()) {
                if (current.hiding()) {
                    outermost = current;
                }
            }
            return Optional.ofNullable(outermost);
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
        private final MimeMessage message;
        private final List<TnefCandidate> candidates = new ArrayList<>();
        private final List<Container> containers = new ArrayList<>();
        // TNEF parts, and multiparts made of removable parts only: unwrapping may remove them entirely
        private final Set<Part> removableParts = Collections.newSetFromMap(new IdentityHashMap<>());
        private boolean aborted = false;

        private Scan(Mail mail, MimeMessage message) {
            this.mail = mail;
            this.message = message;
        }

        Mail mail() {
            return mail;
        }

        MimeMessage message() {
            return message;
        }

        void add(TnefCandidate candidate) {
            candidates.add(candidate);
            removableParts.add(candidate.part());
        }

        void markRemovable(Part part) {
            removableParts.add(part);
        }

        boolean isRemovable(Part part) {
            return removableParts.contains(part);
        }

        /**
         * Size of the outermost removable parts: what unwrapping may remove from the message at most (headers of the
         * message itself excepted, unless it is a TNEF part).
         */
        long removableSize() throws MessagingException {
            if (isRemovable(message)) {
                return message.isMimeType("multipart/*") ? Math.max(message.getSize(), 0) : partSize(message);
            }
            long size = 0;
            for (TnefCandidate candidate : candidates) {
                size += outermostRemovableSize(candidate.part(), candidate.container());
            }
            for (Container container : containers) {
                size += outermostRemovableSize(container.owner(), container.parent());
            }
            return size;
        }

        private long outermostRemovableSize(Part part, Container parent) throws MessagingException {
            if (isOutermostRemovable(part, parent)) {
                return partSize(part);
            }
            return 0;
        }

        /**
         * @return whether the part, enclosed in the given container, is removable while its container is not
         */
        private boolean isOutermostRemovable(Part part, Container parent) {
            return parent != null && isRemovable(part) && !isRemovable(parent.owner());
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

        boolean hasCandidates() {
            return !aborted && !candidates.isEmpty();
        }
    }

    /**
     * Lower bound of the size of the unwrapped message, used to reject cheaply mails which can not fit the maximum
     * output size: starts from the parts of the message which surely survive unwrapping (TNEF parts, and multiparts
     * which may end up empty and dropped, excluded), then adds back the TNEF parts that are kept in place and a lower
     * bound of the encoded size of the extracted files. Being monotonic, it can be checked after each TNEF part, so
     * that no further TNEF part is parsed once the budget is exceeded. Header rewriting upon saving aside, it never
     * exceeds the actual output size, which is measured exactly before the unwrapped message replaces the original.
     */
    private static final class OutputBudget {
        private final long maxOutputSize;
        private long estimatedSize;

        OutputBudget(Scan scan, long maxOutputSize) throws MessagingException {
            this.maxOutputSize = maxOutputSize;
            this.estimatedSize = partSize(scan.message()) - scan.removableSize();
        }

        /**
         * @throws OutputSizeExceeded when the estimate, already a lower bound, exceeds the maximum output size
         */
        void check() throws OutputSizeExceeded {
            if (estimatedSize > maxOutputSize) {
                throw new OutputSizeExceeded(estimatedSize);
            }
        }

        void account(TnefCandidate candidate, Optional<Extraction> extraction) throws MessagingException, OutputSizeExceeded {
            boolean tnefPartRemoved = extraction.map(value -> !value.keepOriginal()).orElse(false);
            // A kept TNEF message content is re-encoded in a new part: not counted
            if (!tnefPartRemoved && candidate.container() != null) {
                estimatedSize += partSize(candidate.part());
            }
            estimatedSize += extraction.map(Extraction::encodedSize).orElse(0L);
            check();
        }
    }

    /**
     * Size of the content of a part (as encoded), plus its headers.
     */
    private static long partSize(Part part) throws MessagingException {
        long size = Math.max(part.getSize(), 0);
        if (part instanceof MimePart mimePart) {
            Enumeration<String> headerLines = mimePart.getAllHeaderLines();
            while (headerLines.hasMoreElements()) {
                size += headerLines.nextElement().length() + 2;
            }
        }
        return size;
    }

    /**
     * Counts the bytes written to it, failing as soon as they exceed the maximum size, without buffering them.
     */
    private static final class SizeLimitedOutputStream extends OutputStream {
        private final long maxSize;
        private long size = 0;

        SizeLimitedOutputStream(long maxSize) {
            this.maxSize = maxSize;
        }

        @Override
        public void write(int b) throws IOException {
            size++;
            checkSize();
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            size += length;
            checkSize();
        }

        private void checkSize() throws IOException {
            if (isLimitExceeded()) {
                throw new IOException("Maximum size exceeded");
            }
        }

        boolean isLimitExceeded() {
            return size > maxSize;
        }

        long size() {
            return size;
        }
    }

    private static final class OutputSizeExceeded extends Exception {
        private static final long serialVersionUID = 1L;

        private final long estimatedSize;

        OutputSizeExceeded(long estimatedSize) {
            super("Unwrapped message would exceed the maximum output size", null, false, false);
            this.estimatedSize = estimatedSize;
        }

        long estimatedSize() {
            return estimatedSize;
        }
    }

    /**
     * Copy of the message being unwrapped, keeping its Message-ID upon {@link #saveChanges()}.
     */
    private static final class UnwrappedMessage extends MimeMessage {
        UnwrappedMessage(MimeMessage original) throws MessagingException {
            super(original);
        }

        @Override
        protected void updateMessageID() throws MessagingException {
            if (getMessageID() == null) {
                super.updateMessageID();
            }
        }
    }

    private record Configuration(boolean includeRtfBody, boolean keepOriginal, long maxTnefSize, int maxAttachments,
                                 long maxRtfSize, long maxOutputSize) {
    }

    private Configuration configuration;

    @Override
    public void init() throws MessagingException {
        configuration = new Configuration(
            getInitParameter(INCLUDE_RTF_BODY, true),
            getInitParameter(KEEP_ORIGINAL, false),
            parseSizeParameter(MAX_TNEF_SIZE, DEFAULT_MAX_TNEF_SIZE),
            parseMaxAttachments(getInitParameter(MAX_ATTACHMENTS, String.valueOf(DEFAULT_MAX_ATTACHMENTS))),
            parseSizeParameter(MAX_RTF_SIZE, DEFAULT_MAX_RTF_SIZE),
            parseSizeParameter(MAX_OUTPUT_SIZE, DEFAULT_MAX_OUTPUT_SIZE));
        adjustPoiRecordLimits(configuration);
    }

    /**
     * Apache POI record limits are JVM-wide static settings: the TNEF and MAPI attribute limits are only ever raised
     * (highest maxTnefSize wins), the compressed RTF limits are only ever lowered (smallest maxRtfSize wins).
     */
    private static synchronized void adjustPoiRecordLimits(Configuration configuration) {
        int maxTnefSize = Math.toIntExact(configuration.maxTnefSize());
        raiseLimit(MAPIAttribute::getMaxRecordLength, MAPIAttribute::setMaxRecordLength, maxTnefSize);
        raiseLimit(TNEFAttribute::getMaxRecordLength, TNEFAttribute::setMaxRecordLength, maxTnefSize);
        int maxRtfSize = Math.toIntExact(configuration.maxRtfSize());
        lowerLimit(MAPIRtfAttribute::getMaxRecordLength, MAPIRtfAttribute::setMaxRecordLength, maxRtfSize);
        lowerLimit(CompressedRTF::getMaxRecordLength, CompressedRTF::setMaxRecordLength, maxRtfSize);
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

    private long parseSizeParameter(String parameter, String defaultValue) throws MessagingException {
        String value = getInitParameter(parameter, defaultValue);
        long bytes;
        try {
            bytes = Size.parse(value).asBytes();
        } catch (Exception e) {
            throw new MessagingException("Invalid " + parameter + ": " + value, e);
        }
        if (bytes <= 0 || bytes >= Integer.MAX_VALUE) {
            throw new MessagingException(parameter + " must be strictly positive and lower than 2G, got " + value);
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
            // Cheap walk of the original message: mails without TNEF part are neither copied nor modified
            Scan scan = scan(mail, mail.getMessage());
            if (scan.hasCandidates()) {
                // Mails whose content other than TNEF parts already exceeds the output size are neither copied nor parsed
                new OutputBudget(scan, configuration.maxOutputSize()).check();
                unwrapCopy(mail);
            }
        } catch (OutputSizeExceeded e) {
            LOGGER.info("Unwrapping TNEF attachment(s) of mail {} would generate a message of at least {} bytes (more than {}), leaving it untouched",
                mail.getName(), e.estimatedSize(), configuration.maxOutputSize());
        } catch (Exception e) {
            LOGGER.warn("Failed to unwrap TNEF attachment(s) of mail {}, leaving it untouched", mail.getName(), e);
        }
    }

    /**
     * Unwraps a copy of the message, which replaces the original only once all modifications succeeded: the original
     * message is never partially modified.
     */
    private void unwrapCopy(Mail mail) throws MessagingException, IOException, OutputSizeExceeded {
        MimeMessage copy = copyOf(mail.getMessage());
        Scan scan = scan(mail, copy);
        if (!scan.hasCandidates()) {
            return;
        }
        List<Action> actions = plan(scan);
        if (actions.isEmpty()) {
            return;
        }
        for (Action action : actions) {
            apply(action);
        }
        copy.saveChanges();
        checkOutputSize(copy);
        mail.setMessage(copy);
        LOGGER.info("Unwrapped TNEF attachment(s) of mail {}", mail.getName());
    }

    /**
     * Exact check of the size of the unwrapped message, the estimate being only a lower bound: serializes it, without
     * buffering, until the maximum output size is exceeded.
     */
    private void checkOutputSize(MimeMessage message) throws IOException, MessagingException, OutputSizeExceeded {
        SizeLimitedOutputStream outputStream = new SizeLimitedOutputStream(configuration.maxOutputSize());
        try {
            message.writeTo(outputStream);
        } catch (IOException e) {
            // jakarta.mail may wrap the exception thrown by the stream: rely on the stream state
            if (!outputStream.isLimitExceeded()) {
                throw e;
            }
            throw new OutputSizeExceeded(outputStream.size());
        }
    }

    /**
     * The copy constructor serializes the original with {@link MimeMessage#writeTo}, which calls
     * {@link MimeMessage#saveChanges()} on messages never saved. This has no side effect on the messages James hands
     * to mailets: parsed messages and {@code MimeMessageWrapper} instances are flagged as saved (the latter only
     * calls saveChanges when not saved either). Only a message built in memory and never saved would get its headers
     * updated, which any serialization of it requires anyway.
     */
    @VisibleForTesting
    MimeMessage copyOf(MimeMessage original) throws MessagingException {
        return new UnwrappedMessage(original);
    }

    @VisibleForTesting
    void apply(Action action) throws MessagingException {
        action.apply();
    }

    /**
     * Single bounded walk of the MIME tree, recording TNEF candidates without parsing them. The walk stops as soon as
     * a signed or encrypted part, or a structure deeper than {@link #MAX_MIME_DEPTH}, is met: the scan is then
     * aborted and the message is left untouched.
     */
    private Scan scan(Mail mail, MimeMessage message) throws MessagingException, IOException {
        Scan scan = new Scan(mail, message);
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
     * message. Stops, before parsing any further TNEF part, as soon as the unwrapped message would exceed the
     * maximum output size.
     */
    private List<Action> plan(Scan scan) throws MessagingException, IOException, OutputSizeExceeded {
        List<Action> actions = new ArrayList<>();
        Set<MimeMultipart> modifiedMultiparts = new HashSet<>();
        // Parts taken out of hiding containers, to be attached next to the outermost one rather than in there
        Map<MimeMultipart, List<BodyPart>> movedParts = new HashMap<>();
        OutputBudget budget = new OutputBudget(scan, configuration.maxOutputSize());
        budget.check();
        for (TnefCandidate candidate : scan.candidates()) {
            Optional<Extraction> extraction = extract(scan.mail(), candidate.part());
            budget.account(candidate, extraction);
            if (extraction.isPresent()) {
                actions.add(replacement(candidate, extraction.get(), movedParts));
                markModified(candidate.container(), modifiedMultiparts);
            }
        }
        // Re-attach the modified multiparts once all their children were processed, innermost first
        scan.containers().stream()
            .filter(container -> modifiedMultiparts.contains(container.multipart()))
            .forEach(container -> actions.add(reattachment(container,
                movedParts.getOrDefault(container.multipart(), ImmutableList.of()))));
        return actions;
    }

    private Action replacement(TnefCandidate candidate, Extraction extraction, Map<MimeMultipart, List<BodyPart>> movedParts) {
        Container container = candidate.container();
        if (container == null) {
            return () -> replaceMessageContent((MimeMessage) candidate.part(), extraction);
        }
        BodyPart tnefPart = (BodyPart) candidate.part();
        Optional<Container> hidingContainer = container.outermostHidingContainer();
        if (hidingContainer.isEmpty()) {
            return () -> replacePart(container.multipart(), tnefPart, extraction);
        }
        // Extracted files are neither alternatives nor related resources: move them next to the hiding containers
        movedParts.computeIfAbsent(hidingContainer.get().multipart(), key -> new ArrayList<>())
            .addAll(movedParts(tnefPart, extraction));
        return () -> container.multipart().removeBodyPart(tnefPart);
    }

    private static List<BodyPart> movedParts(BodyPart tnefPart, Extraction extraction) {
        ImmutableList.Builder<BodyPart> parts = ImmutableList.builder();
        if (extraction.keepOriginal()) {
            parts.add(tnefPart);
        }
        return parts.addAll(extraction.parts()).build();
    }

    private static Action reattachment(Container container, List<BodyPart> movedParts) {
        if (movedParts.isEmpty()) {
            return () -> reattachOrDrop(container);
        }
        if (container.hasMixedParent()) {
            return () -> attachNextTo(container, movedParts);
        }
        return () -> wrapInMixed(container, movedParts);
    }

    /**
     * A container nested in a hiding container is dropped from its parent when the TNEF part it held was moved out of
     * it, leaving it empty.
     */
    private static void reattachOrDrop(Container container) throws MessagingException {
        if (container.multipart().getCount() == 0 && container.parent() != null) {
            container.parent().multipart().removeBodyPart((BodyPart) container.owner());
        } else {
            container.owner().setContent(container.multipart());
        }
    }

    /**
     * The outermost hiding container lives in a multipart/mixed: add the moved parts right after it in there,
     * dropping it if nothing is left in it.
     */
    private static void attachNextTo(Container hidingContainer, List<BodyPart> movedParts) throws MessagingException {
        MimeMultipart mixed = hidingContainer.parent().multipart();
        BodyPart hidingPart = (BodyPart) hidingContainer.owner();
        int insertAt = indexOf(mixed, hidingPart);
        if (hidingContainer.multipart().getCount() == 0) {
            mixed.removeBodyPart(insertAt);
        } else {
            hidingPart.setContent(hidingContainer.multipart());
            insertAt++;
        }
        for (BodyPart part : movedParts) {
            mixed.addBodyPart(part, insertAt++);
        }
    }

    /**
     * Replaces the outermost hiding container, in its owner, by a new multipart/mixed holding it (unless nothing is
     * left in it) followed by the moved parts.
     */
    private static void wrapInMixed(Container hidingContainer, List<BodyPart> movedParts) throws MessagingException {
        MimeMultipart mixed = new MimeMultipart("mixed");
        if (hidingContainer.multipart().getCount() > 0) {
            MimeBodyPart hidingPart = new MimeBodyPart();
            hidingPart.setContent(hidingContainer.multipart());
            mixed.addBodyPart(hidingPart);
        }
        for (BodyPart part : movedParts) {
            mixed.addBodyPart(part);
        }
        hidingContainer.owner().setContent(mixed);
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
        throw new MessagingException("Part no longer found in its multipart");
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

        ExtractedParts extracted = new ExtractedParts();
        addRtfBody(maybeTnef.get(), extracted);
        int failures = extractAttachments(mail, maybeTnef.get().getAttachments(), extracted);

        if (extracted.isEmpty()) {
            return Optional.empty();
        }
        if (failures > 0) {
            LOGGER.warn("{} attachment(s) of the TNEF part of mail {} could not be extracted, keeping the original TNEF part",
                failures, mail.getName());
        }
        return Optional.of(extracted.toExtraction(configuration.keepOriginal() || failures > 0));
    }

    private Optional<HMEFMessage> parseWithinLimits(Mail mail, Part tnefPart) throws MessagingException, IOException {
        Optional<byte[]> tnefBytes = readBounded(tnefPart);
        if (tnefBytes.isEmpty()) {
            LOGGER.info("TNEF part of mail {} exceeds {} bytes, leaving it untouched", mail.getName(), configuration.maxTnefSize());
            return Optional.empty();
        }
        TnefStructure structure = TnefStructure.walk(tnefBytes.get());
        if (structure.attachments() > configuration.maxAttachments()) {
            LOGGER.info("TNEF part of mail {} contains {} attachments (more than {}), leaving it untouched",
                mail.getName(), structure.attachments(), configuration.maxAttachments());
            return Optional.empty();
        }
        long maxElements = Math.max(MIN_TNEF_ELEMENTS, TNEF_ELEMENTS_PER_ENTRY * (configuration.maxAttachments() + 1L));
        if (structure.elements() > maxElements) {
            LOGGER.info("TNEF part of mail {} contains {} attributes and MAPI values (more than {}), leaving it untouched",
                mail.getName(), structure.elements(), maxElements);
            return Optional.empty();
        }
        long declaredRtfSize = declaredRtfSize(tnefBytes.get());
        if (declaredRtfSize > configuration.maxRtfSize()) {
            LOGGER.info("TNEF part of mail {} declares {} bytes of compressed RTF (more than {}), leaving it untouched",
                mail.getName(), declaredRtfSize, configuration.maxRtfSize());
            return Optional.empty();
        }

        return parseWithinRtfLimits(mail, tnefBytes.get());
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

    /**
     * Upper bound of the memory Apache POI allocates to decompress the compressed RTF properties of a TNEF part, which
     * it does eagerly upon parsing. POI does not bound their number nor their total size: every compressed RTF header
     * found in the TNEF bytes is accounted for, as the bytes POI decompresses are always stored as is in the TNEF
     * stream ({@link TnefStructure} refused beforehand any value cut short, that POI would complete with
     * zeros). Headers declaring more than the POI per property limit are ignored, as POI refuses to decompress them.
     */
    @VisibleForTesting
    static long declaredRtfSize(byte[] tnef) {
        ByteBuffer buffer = ByteBuffer.wrap(tnef).order(ByteOrder.LITTLE_ENDIAN);
        long total = 0;
        for (int signatureAt = COMPRESSED_RTF_SIGNATURE_OFFSET; signatureAt + Integer.BYTES <= tnef.length; signatureAt++) {
            total += declaredRtfSizeAt(buffer, signatureAt);
        }
        return total;
    }

    private static long declaredRtfSizeAt(ByteBuffer buffer, int signatureAt) {
        int signature = buffer.getInt(signatureAt);
        if (signature != COMPRESSED_RTF_LZFU_SIGNATURE && signature != COMPRESSED_RTF_MELA_SIGNATURE) {
            return 0;
        }
        long rawSize = Integer.toUnsignedLong(buffer.getInt(signatureAt - Integer.BYTES));
        if (rawSize > CompressedRTF.getMaxRecordLength()) {
            return 0;
        }
        if (signature == COMPRESSED_RTF_LZFU_SIGNATURE) {
            return rawSize;
        }
        // Uncompressed (MELA) content is copied as is, up to the declared compressed size
        long compressedSize = Integer.toUnsignedLong(buffer.getInt(signatureAt - COMPRESSED_RTF_SIGNATURE_OFFSET));
        return Math.min(compressedSize, Math.max(buffer.limit() - signatureAt - COMPRESSED_RTF_HEADER_END_OFFSET, 0));
    }

    /**
     * Walks a TNEF part the way Apache POI parses it, without allocating. POI allocates each TNEF attribute and each MAPI
     * value at its declared size before reading it, and keeps a MAPI value cut short by the end of its attribute,
     * completed with zeros: a few KB declaring large values would make it hold gigabytes. The walk refuses, as
     * malformed, any attribute or MAPI value declaring more bytes than what is left of its container, and anything
     * else POI would refuse. It also counts what POI does not bound: the attachments, and the objects it builds (TNEF
     * attributes and MAPI values).
     */
    @VisibleForTesting
    static final class TnefStructure {
        private final ByteBuffer buffer;
        private int attachments;
        private long elements;

        static TnefStructure walk(byte[] tnef) throws IOException {
            TnefStructure structure = new TnefStructure(ByteBuffer.wrap(tnef).order(ByteOrder.LITTLE_ENDIAN));
            structure.walkAttributes();
            return structure;
        }

        private TnefStructure(ByteBuffer buffer) {
            this.buffer = buffer;
        }

        int attachments() {
            return attachments;
        }

        long elements() {
            return elements;
        }

        private void walkAttributes() throws IOException {
            if (readInt(buffer) != TNEF_SIGNATURE) {
                throw malformed("TNEF signature not found");
            }
            skip(buffer, Short.BYTES); // key
            while (buffer.hasRemaining()) {
                int level = Byte.toUnsignedInt(buffer.get());
                switch (level) {
                    case TNEF_LEVEL_MESSAGE -> walkAttribute(false);
                    case TNEF_LEVEL_ATTACHMENT -> walkAttribute(true);
                    case '\r', '\n' -> {
                        // skipped by POI
                    }
                    default -> throw malformed("unhandled TNEF level " + level);
                }
            }
        }

        private void walkAttribute(boolean attachmentLevel) throws IOException {
            int id = readUnsignedShort(buffer);
            skip(buffer, Short.BYTES); // type
            int length = readLength(buffer, "TNEF attribute");
            ByteBuffer data = buffer.slice(buffer.position(), length).order(ByteOrder.LITTLE_ENDIAN);
            skip(buffer, length);
            skip(buffer, Short.BYTES); // checksum
            elements++;
            // Like POI: a new attachment starts with each attachment rendering attribute, or with the first attachment attribute
            if (attachmentLevel && (attachments == 0 || id == TNEF_ID_ATTACH_RENDER_DATA)) {
                attachments++;
            }
            if (id == TNEF_ID_MAPI_PROPERTIES || id == TNEF_ID_ATTACHMENT) {
                walkMapiProperties(data);
            }
        }

        private void walkMapiProperties(ByteBuffer data) throws IOException {
            int count = readInt(data);
            for (int i = 0; i < count; i++) {
                walkMapiProperty(data);
            }
        }

        private void walkMapiProperty(ByteBuffer data) throws IOException {
            int typeAndFlag = readUnsignedShort(data);
            int id = readUnsignedShort(data);
            boolean multiValued = (typeAndFlag & MAPI_MULTIVALUED_FLAG) != 0;
            int type = typeAndFlag & ~MAPI_MULTIVALUED_FLAG;
            if (id >= MAPI_FIRST_NAMED_PROPERTY_ID) {
                walkPropertyName(data);
            }
            int values = 1;
            if (multiValued || MAPI_VARIABLE_LENGTH_TYPES.contains(type)) {
                values = readInt(data);
            }
            if (type == MAPI_TYPE_NULL && values > 1) {
                throw malformed("multi-valued null MAPI property");
            }
            for (int i = 0; i < values; i++) {
                walkMapiValue(data, type);
            }
        }

        private void walkPropertyName(ByteBuffer data) throws IOException {
            skip(data, TNEF_GUID_LENGTH);
            int kind = readInt(data);
            if (kind == 0) {
                skip(data, Integer.BYTES); // id of a standard property
            } else {
                skipPadded(data, readLength(data, "MAPI property name"));
            }
        }

        private void walkMapiValue(ByteBuffer data, int type) throws IOException {
            Integer fixedLength = MAPI_FIXED_LENGTHS.get(type);
            if (fixedLength != null) {
                skipPadded(data, fixedLength);
            } else if (MAPI_VARIABLE_LENGTH_TYPES.contains(type)) {
                skipPadded(data, readLength(data, "MAPI value"));
            } else {
                throw malformed("unknown MAPI type " + type);
            }
            elements++;
        }

        /**
         * A length that the remaining bytes of its container hold.
         */
        private static int readLength(ByteBuffer data, String what) throws IOException {
            int length = readInt(data);
            if (length < 0 || length > data.remaining()) {
                throw malformed(what + " declares " + Integer.toUnsignedString(length) + " bytes, only " + data.remaining() + " left");
            }
            return length;
        }

        private static int readInt(ByteBuffer data) throws IOException {
            require(data, Integer.BYTES);
            return data.getInt();
        }

        private static int readUnsignedShort(ByteBuffer data) throws IOException {
            require(data, Short.BYTES);
            return Short.toUnsignedInt(data.getShort());
        }

        // MAPI values and names are padded to 4 bytes
        private static void skipPadded(ByteBuffer data, int length) throws IOException {
            skip(data, length);
            skip(data, (Integer.BYTES - length % Integer.BYTES) % Integer.BYTES);
        }

        private static void skip(ByteBuffer data, int length) throws IOException {
            require(data, length);
            data.position(data.position() + length);
        }

        private static void require(ByteBuffer data, int length) throws IOException {
            if (data.remaining() < length) {
                throw malformed("truncated TNEF part");
            }
        }

        private static IOException malformed(String reason) {
            return new IOException("Malformed TNEF part: " + reason);
        }
    }

    private void addRtfBody(HMEFMessage hmefMessage, ExtractedParts extracted) throws MessagingException {
        if (!configuration.includeRtfBody()) {
            return;
        }
        String rtfBody = hmefMessage.getBody();
        if (Strings.isNullOrEmpty(rtfBody)) {
            return;
        }
        // POI decodes the RTF bytes as ISO-8859-1: encoding back yields the original bytes
        extracted.add(new ExtractedFile(RTF_BODY_FILENAME, rtfBody.getBytes(StandardCharsets.ISO_8859_1)));
    }

    /**
     * @return the number of attachments that could not be extracted
     */
    private static int extractAttachments(Mail mail, List<Attachment> attachments, ExtractedParts extracted) throws MessagingException {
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
            .orElse(DEFAULT_ATTACHMENT_NAME + "-" + (index + 1));
    }

    private static String sanitizeFilename(String filename) {
        return stripPath(HEADER_UNSAFE_CHARACTERS.matcher(filename).replaceAll("")).trim();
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

    @VisibleForTesting
    static MimeBodyPart attachmentPart(String filename, String contentType, byte[] contents) throws MessagingException {
        // Defensive sanitization point for every attachment: filenames come from the (untrusted) TNEF container or
        // from the decoded MIME headers of the original part. Defend against header injection.
        String safeFilename = Optional.of(sanitizeFilename(filename))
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
