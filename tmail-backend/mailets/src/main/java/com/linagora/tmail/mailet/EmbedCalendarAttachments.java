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
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import jakarta.activation.DataHandler;
import jakarta.mail.Header;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.ContentDisposition;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetHeaders;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.internet.ParameterList;
import jakarta.mail.internet.ParseException;
import jakarta.mail.util.ByteArrayDataSource;

import org.apache.james.util.DurationParser;
import org.apache.james.util.Size;
import org.apache.mailet.Mail;
import org.apache.mailet.base.GenericMailet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Splitter;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableList;
import com.linagora.tmail.mailet.utils.AllowedDriveUrl;
import com.linagora.tmail.mailet.utils.AttachmentExtractor;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadFailedException;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadedFile;
import com.linagora.tmail.mailet.utils.HttpCalendarAttachmentDownloader;
import com.linagora.tmail.mailet.utils.ICalendarAttachExtractor;
import com.linagora.tmail.mailet.utils.ICalendarAttachExtractor.CalendarAttach;
import com.linagora.tmail.mailet.utils.PlainAttachmentExtractor;
import com.linagora.tmail.mailet.utils.TdrivePublicLinkExtractor;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.pool.InstrumentedPool;
import reactor.pool.PoolBuilder;
import reactor.util.function.Tuple2;
import reactor.util.function.Tuples;

/**
 * EmbedCalendarAttachments downloads the files that calendar invitations reference through <code>ATTACH</code>
 * properties pointing to the drive, and attaches them to the mail, so that recipients who can not reach the drive
 * (for instance external recipients of an air-gapped deployment) still get them. It is meant to be placed in the
 * <code>transport</code> processor, once local recipients are routed to <code>local-delivery</code>, and before
 * <code>DKIMSign</code>: adding attachments to a signed mail would invalidate its DKIM signature.
 *
 * <p>Only iCalendar parts (<code>text/calendar</code>, <code>application/ics</code> or a <code>.ics</code>
 * filename) are read, at any depth of the MIME tree (never inside attached messages nor encrypted parts). They are scanned line by line for URI valued <code>ATTACH</code> properties,
 * without being parsed as a whole: see {@link ICalendarAttachExtractor}. Mails without such property are left
 * untouched without any copy nor network access.</p>
 *
 * <p>SSRF: only URLs matching one of the configured <code>allowedUrls</code> HTTPS origins are downloaded (other ones
 * are ignored). The host of an origin may contain a <code>%</code> wildcard matching the user specific part of the
 * drive host, within a single DNS label: <code>https://%-drive.example.com</code> matches
 * <code>https://alice-drive.example.com/...</code> but neither <code>https://alice.evil-drive.example.com/...</code>
 * nor <code>https://alice-drive.example.com.evil.com/...</code>. URL fragments are dropped. Redirects are never
 * followed, no cookie is sent, no credential but the share code of a Twake Drive public link (see
 * <code>extractorEngine</code>), and only identity encoded <code>200</code> responses are accepted. A <code>text/html</code>
 * response is rejected unless the <code>ATTACH</code> property declares a <code>text/html</code> FMTTYPE: it is the
 * drive landing page of a link, not the file. Share links being secrets, logs only show the origin of URLs.</p>
 *
 * <p>Limits: at most <code>maxAttachments</code> distinct URLs are downloaded per mail,
 * <code>maxConcurrentDownloads</code> at a time, each one being buffered in memory and capped at
 * <code>maxAttachmentSize</code>. The resulting mail never exceeds <code>maxMessageSize</code>: downloads are capped
 * by the remaining budget, the files which no longer fit it once downloaded are dropped, and the exact size of the
 * resulting message is checked before it replaces the original. Memory held per processed mail: the message, its copy,
 * the files kept (bounded by <code>maxMessageSize</code>) and the in-flight downloads (bounded by
 * <code>maxConcurrentDownloads</code> times <code>maxAttachmentSize</code>).</p>
 *
 * <p>Files are attached, base64 encoded, to the top level <code>multipart/mixed</code> of the mail, or to a new
 * <code>multipart/mixed</code> wrapping the original content. Filename: the FILENAME (or X-FILENAME...) parameter of
 * the <code>ATTACH</code> property, else the one of the <code>Content-Disposition</code> response header, else the
 * last segment of the URL path. Content type: the FMTTYPE parameter, else the response <code>Content-Type</code>, else
 * <code>application/octet-stream</code>. Text files keep the declared or served charset; without any, the charset is
 * detected (US-ASCII or UTF-8), files in another charset being attached as <code>application/octet-stream</code>. The
 * calendar parts are left untouched.</p>
 *
 * <p>The mail is left untouched when it contains, at any depth, a signed or encrypted part (saving the modified
 * message could alter the signed content), when its MIME structure nests more than {@value #MAX_MIME_DEPTH} multiparts
 * (signed parts may hide deeper), when nothing could be downloaded,
 * or upon any failure (logged, the mail is never failed nor dropped). A failed download only skips that file.</p>
 *
 * <p>Embedding the attachments is best effort: the mail must be delivered anyway. Failures are already caught and
 * logged by the mailet; <code>onMailetException</code> set to <code>ignore</code> (handled by the mailet container)
 * also lets the mail be relayed upon any unexpected error, instead of moving it to the
 * error processor.</p>
 *
 * <p>Configuration parameters:</p>
 * <ul>
 *     <li><b>allowedUrls</b> (required): comma separated HTTPS origins files may be downloaded from, e.g.
 *     <code>https://%-drive.example.com</code>.</li>
 *     <li><b>maxMessageSize</b> (required): maximum size of the resulting mail. Units: B, K, M, G.</li>
 *     <li><b>maxAttachmentSize</b> (optional, default <code>20M</code>): maximum size of a downloaded file.</li>
 *     <li><b>maxConcurrentDownloads</b> (optional, default <code>2</code>): downloads performed at the same time by
 *     the mailet, all mails together: it bounds the memory used by the downloaded files to about
 *     <code>maxConcurrentDownloads * maxAttachmentSize</code>, plus the files waiting to be embedded.</li>
 *     <li><b>maxAttachments</b> (optional, default <code>10</code>): maximum number of files downloaded per mail.</li>
 *     <li><b>connectTimeout</b> (optional, default <code>10s</code>).</li>
 *     <li><b>downloadTimeout</b> (optional, default <code>60s</code>): bounds each download as a whole.</li>
 *     <li><b>totalTimeout</b> (optional, default <code>120s</code>): bounds the downloads of a mail as a whole: the
 *     ones still running are then cancelled, the files already downloaded are embedded.</li>
 *     <li><b>extractorEngine</b> (optional, default <code>plain</code>): how URLs turn into files.
 *     <code>plain</code> downloads them as is. <code>tdrivePublicLink</code> resolves Twake Drive public links
 *     (<code>https://alice-drive.example.com/public?sharecode=...</code>, which serve an HTML page) through the
 *     cozy-stack API of <code>alice.example.com</code>, authenticated by the share code: a shared file is downloaded,
 *     a shared directory is downloaded as a zip archive. Other URLs are downloaded as is.</li>
 *     <li><b>allowedApiUrls</b> (required with <code>tdrivePublicLink</code>, ignored otherwise): comma separated
 *     HTTPS origins of the cozy-stack APIs the share codes may be sent to, e.g. <code>https://%.example.com</code>.
 *     They are only called on the API paths resolving share links: no file is downloaded from them as is, an
 *     <code>ATTACH</code> URL being downloaded only when it matches <code>allowedUrls</code>.</li>
 * </ul>
 *
 * <pre><code>
 * &lt;mailet match="relay-allowed" class="com.linagora.tmail.mailet.EmbedCalendarAttachments"&gt;
 *   &lt;allowedUrls&gt;https://%-drive.example.com&lt;/allowedUrls&gt;
 *   &lt;maxMessageSize&gt;25M&lt;/maxMessageSize&gt;
 *   &lt;maxAttachmentSize&gt;20M&lt;/maxAttachmentSize&gt;
 *   &lt;maxConcurrentDownloads&gt;2&lt;/maxConcurrentDownloads&gt;
 *   &lt;onMailetException&gt;ignore&lt;/onMailetException&gt;
 * &lt;/mailet&gt;
 * &lt;mailet match="All" class="DKIMSign"&gt;
 *   ...
 * &lt;/mailet&gt;
 * </code></pre>
 */
public class EmbedCalendarAttachments extends GenericMailet {
    private static final Logger LOGGER = LoggerFactory.getLogger(EmbedCalendarAttachments.class);

    static final String ALLOWED_URLS = "allowedUrls";
    static final String MAX_MESSAGE_SIZE = "maxMessageSize";
    static final String MAX_ATTACHMENT_SIZE = "maxAttachmentSize";
    static final String MAX_CONCURRENT_DOWNLOADS = "maxConcurrentDownloads";
    static final String MAX_ATTACHMENTS = "maxAttachments";
    static final String CONNECT_TIMEOUT = "connectTimeout";
    static final String DOWNLOAD_TIMEOUT = "downloadTimeout";
    static final String TOTAL_TIMEOUT = "totalTimeout";
    static final String EXTRACTOR_ENGINE = "extractorEngine";
    static final String ALLOWED_API_URLS = "allowedApiUrls";

    private static final String DEFAULT_MAX_ATTACHMENT_SIZE = "20M";
    private static final String DEFAULT_MAX_CONCURRENT_DOWNLOADS = "2";
    private static final String DEFAULT_MAX_ATTACHMENTS = "10";
    private static final String DEFAULT_CONNECT_TIMEOUT = "10s";
    private static final String DEFAULT_DOWNLOAD_TIMEOUT = "60s";
    private static final String DEFAULT_TOTAL_TIMEOUT = "120s";

    static final int MAX_MIME_DEPTH = 16;
    private static final int MAX_URL_LENGTH = 4096;
    private static final int MAX_FILENAME_LENGTH = 255;
    private static final String DEFAULT_FILENAME = "attachment";
    private static final String OCTET_STREAM = "application/octet-stream";
    private static final String TEXT_HTML = "text/html";
    private static final String ICS_EXTENSION = ".ics";
    private static final List<String> CALENDAR_MIME_TYPES = ImmutableList.of("text/calendar", "application/ics");
    private static final List<String> ENCRYPTED_MIME_TYPES = ImmutableList.of("multipart/encrypted",
        "application/pkcs7-mime", "application/x-pkcs7-mime");
    private static final List<String> SIGNED_OR_ENCRYPTED_MIME_TYPES = ImmutableList.<String>builder()
        .add("multipart/signed")
        .addAll(ENCRYPTED_MIME_TYPES)
        .build();
    // Content headers moving to the part wrapping the original content
    private static final List<String> CONTENT_HEADERS = ImmutableList.of("Content-Type", "Content-Transfer-Encoding",
        "Content-Disposition", "Content-ID", "Content-Description", "Content-Language", "Content-Location", "Content-MD5");
    private static final Pattern CHARSET_UNSAFE_CHARACTERS = Pattern.compile("[^A-Za-z0-9._:+-]");
    // Control characters (CR, LF, NUL, TAB...), format characters (bidi controls such as U+202E, zero width
    // characters...), unpaired surrogates and line/paragraph separators must never reach MIME headers
    private static final Pattern HEADER_UNSAFE_CHARACTERS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    // Base64 lines of 76 characters, CRLF terminated
    private static final int BASE64_LINE_LENGTH = 76;
    private static final int BASE64_ENCODED_LINE_LENGTH = BASE64_LINE_LENGTH + 2;
    // Upper bound of the headers and boundary of an attached part, its filename excepted
    private static final int PART_OVERHEAD = 2048;
    // RFC 2231 percent encoding (3 characters per byte), continuation parameters and folding (less than 1 more)
    private static final int FILENAME_ENCODING_FACTOR = 4;

    record Configuration(List<AllowedDriveUrl> allowedUrls, long maxMessageSize, long maxAttachmentSize,
                         int maxConcurrentDownloads, int maxAttachments, Duration connectTimeout, Duration downloadTimeout, Duration totalTimeout) {
    }

    private record Candidate(URI uri, CalendarAttach attach) {
    }

    private record EmbeddedFile(String filename, String contentType, byte[] content) {
    }

    private static final class MessageSizeExceeded extends Exception {
        private static final long serialVersionUID = 1L;

        MessageSizeExceeded() {
            super("Resulting message exceeds the maximum size", null, false, false);
        }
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
    }

    /**
     * Copy of the message, keeping its Message-ID upon {@link #saveChanges()}.
     */
    private static final class ModifiedMessage extends MimeMessage {
        ModifiedMessage(MimeMessage original) throws MessagingException {
            super(original);
        }

        @Override
        protected void updateMessageID() throws MessagingException {
            if (getMessageID() == null) {
                super.updateMessageID();
            }
        }
    }

    private Configuration configuration;
    private CalendarAttachmentDownloader downloader;
    private AttachmentExtractor extractor;
    // Permits to download, shared by all the mails processed concurrently
    private InstrumentedPool<DownloadPermit> downloadPermits;

    public EmbedCalendarAttachments() {
    }

    @VisibleForTesting
    EmbedCalendarAttachments(CalendarAttachmentDownloader downloader) {
        this.downloader = downloader;
    }

    @Override
    public void init() throws MessagingException {
        configuration = new Configuration(
            parseAllowedUrls(),
            read(MAX_MESSAGE_SIZE_PARAMETER),
            read(MAX_ATTACHMENT_SIZE_PARAMETER),
            read(MAX_CONCURRENT_DOWNLOADS_PARAMETER),
            read(MAX_ATTACHMENTS_PARAMETER),
            read(CONNECT_TIMEOUT_PARAMETER),
            read(DOWNLOAD_TIMEOUT_PARAMETER),
            read(TOTAL_TIMEOUT_PARAMETER));
        if (downloader == null) {
            downloader = new HttpCalendarAttachmentDownloader(configuration.connectTimeout(), configuration.downloadTimeout());
        }
        extractor = parseExtractorEngine().create(downloader, this::parseAllowedApiUrls);
        downloadPermits = PoolBuilder.from(Mono.fromSupplier(DownloadPermit::new))
            .sizeBetween(0, configuration.maxConcurrentDownloads())
            .buildPool();
    }

    /**
     * How the URLs of ATTACH properties turn into files.
     */
    enum ExtractorEngine {
        // The URL is the file
        PLAIN("plain") {
            @Override
            AttachmentExtractor create(CalendarAttachmentDownloader downloader, AllowedUrlsSupplier allowedApiUrls) {
                return new PlainAttachmentExtractor(downloader);
            }
        },
        // Twake Drive public share links, other URLs being downloaded as is
        TDRIVE_PUBLIC_LINK("tdrivePublicLink") {
            @Override
            AttachmentExtractor create(CalendarAttachmentDownloader downloader, AllowedUrlsSupplier allowedApiUrls)
                throws MessagingException {
                List<AllowedDriveUrl> apiUrls = allowedApiUrls.get();
                return new TdrivePublicLinkExtractor(downloader, uri -> matchesAny(apiUrls, uri));
            }
        };

        private final String value;

        ExtractorEngine(String value) {
            this.value = value;
        }

        abstract AttachmentExtractor create(CalendarAttachmentDownloader downloader, AllowedUrlsSupplier allowedApiUrls)
            throws MessagingException;

        static Optional<ExtractorEngine> parse(String value) {
            return Arrays.stream(values())
                .filter(engine -> engine.value.equalsIgnoreCase(value.trim()))
                .findFirst();
        }
    }

    /**
     * A permit to download a file.
     */
    private static final class DownloadPermit {
    }

    @FunctionalInterface
    private interface AllowedUrlsSupplier {
        List<AllowedDriveUrl> get() throws MessagingException;
    }

    private static boolean matchesAny(List<AllowedDriveUrl> allowedUrls, URI uri) {
        return allowedUrls.stream().anyMatch(allowedUrl -> allowedUrl.match(uri).isPresent());
    }

    private ExtractorEngine parseExtractorEngine() throws MessagingException {
        String value = getInitParameter(EXTRACTOR_ENGINE, ExtractorEngine.PLAIN.value);
        return ExtractorEngine.parse(value)
            .orElseThrow(() -> new MessagingException("Invalid " + EXTRACTOR_ENGINE + ": " + value + ", expecting one of "
                + Arrays.stream(ExtractorEngine.values()).map(engine -> engine.value).toList()));
    }

    private List<AllowedDriveUrl> parseAllowedUrls() throws MessagingException {
        return parseOrigins(ALLOWED_URLS);
    }

    private List<AllowedDriveUrl> parseAllowedApiUrls() throws MessagingException {
        return parseOrigins(ALLOWED_API_URLS);
    }

    private List<AllowedDriveUrl> parseOrigins(String parameter) throws MessagingException {
        String value = Strings.nullToEmpty(getInitParameter(parameter));
        try {
            List<AllowedDriveUrl> origins = Splitter.on(',').trimResults().omitEmptyStrings().splitToStream(value)
                .map(AllowedDriveUrl::parse)
                .collect(ImmutableList.toImmutableList());
            if (origins.isEmpty()) {
                throw new MessagingException(parameter + " is required");
            }
            return origins;
        } catch (IllegalArgumentException e) {
            throw new MessagingException("Invalid " + parameter + ": " + e.getMessage(), e);
        }
    }

    @FunctionalInterface
    private interface Parser<T> {
        T parse(String value) throws Exception;
    }

    /**
     * An init parameter: its name, its default value (none when required), how to parse it and its constraint.
     */
    private record InitParameter<T>(String name, Optional<String> defaultValue, Parser<T> parser, Predicate<T> isValid,
                                    String expectation) {
    }

    private static final Parser<Long> SIZE = raw -> Size.parse(raw).asBytes();
    private static final Predicate<Long> IS_VALID_SIZE = bytes -> bytes > 0 && bytes < Integer.MAX_VALUE;
    private static final String VALID_SIZE = "strictly positive and lower than 2G";
    private static final Parser<Integer> INTEGER = raw -> Integer.parseInt(raw.trim());
    private static final Parser<Duration> DURATION = raw -> DurationParser.parse(raw, ChronoUnit.SECONDS);
    private static final Predicate<Duration> IS_POSITIVE_DURATION = duration -> !duration.isZero() && !duration.isNegative();
    private static final String STRICTLY_POSITIVE = "strictly positive";

    private static final InitParameter<Long> MAX_MESSAGE_SIZE_PARAMETER = new InitParameter<>(MAX_MESSAGE_SIZE,
        Optional.empty(), SIZE, IS_VALID_SIZE, VALID_SIZE);
    private static final InitParameter<Long> MAX_ATTACHMENT_SIZE_PARAMETER = new InitParameter<>(MAX_ATTACHMENT_SIZE,
        Optional.of(DEFAULT_MAX_ATTACHMENT_SIZE), SIZE, IS_VALID_SIZE, VALID_SIZE);
    private static final InitParameter<Integer> MAX_CONCURRENT_DOWNLOADS_PARAMETER = new InitParameter<>(MAX_CONCURRENT_DOWNLOADS,
        Optional.of(DEFAULT_MAX_CONCURRENT_DOWNLOADS), INTEGER, count -> count > 0, STRICTLY_POSITIVE);
    private static final InitParameter<Integer> MAX_ATTACHMENTS_PARAMETER = new InitParameter<>(MAX_ATTACHMENTS,
        Optional.of(DEFAULT_MAX_ATTACHMENTS), INTEGER, count -> count > 0, STRICTLY_POSITIVE);
    private static final InitParameter<Duration> CONNECT_TIMEOUT_PARAMETER = new InitParameter<>(CONNECT_TIMEOUT,
        Optional.of(DEFAULT_CONNECT_TIMEOUT), DURATION, IS_POSITIVE_DURATION, STRICTLY_POSITIVE);
    private static final InitParameter<Duration> DOWNLOAD_TIMEOUT_PARAMETER = new InitParameter<>(DOWNLOAD_TIMEOUT,
        Optional.of(DEFAULT_DOWNLOAD_TIMEOUT), DURATION, IS_POSITIVE_DURATION, STRICTLY_POSITIVE);
    private static final InitParameter<Duration> TOTAL_TIMEOUT_PARAMETER = new InitParameter<>(TOTAL_TIMEOUT,
        Optional.of(DEFAULT_TOTAL_TIMEOUT), DURATION, IS_POSITIVE_DURATION, STRICTLY_POSITIVE);

    private <T> T read(InitParameter<T> parameter) throws MessagingException {
        String value = Optional.ofNullable(getInitParameter(parameter.name())).or(parameter::defaultValue)
            .orElseThrow(() -> new MessagingException(parameter.name() + " is required"));
        return Optional.of(parse(parameter, value))
            .filter(parameter.isValid())
            .orElseThrow(() -> new MessagingException(parameter.name() + " must be " + parameter.expectation() + ", got " + value));
    }

    private static <T> T parse(InitParameter<T> parameter, String value) throws MessagingException {
        try {
            return parameter.parser().parse(value);
        } catch (Exception e) {
            throw new MessagingException("Invalid " + parameter.name() + ": " + value, e);
        }
    }

    @Override
    public String getMailetInfo() {
        return "EmbedCalendarAttachments Mailet";
    }

    @Override
    public void service(Mail mail) {
        try {
            Scan scan = scan(mail, mail.getMessage());
            if (scan.isUnsafeToModify()) {
                return;
            }
            List<Candidate> candidates = scan.candidates();
            if (candidates.isEmpty()) {
                return;
            }
            long budget = configuration.maxMessageSize() - mail.getMessageSize() - PART_OVERHEAD;
            if (maxDecodedSize(budget) <= 0) {
                LOGGER.info("Mail {} is too large to embed its calendar attachments", mail.getName());
                return;
            }
            List<EmbeddedFile> files = download(mail, candidates, new AtomicLong(budget));
            if (!files.isEmpty()) {
                embed(mail, files);
            }
        } catch (MessageSizeExceeded e) {
            LOGGER.info("Embedding calendar attachments of mail {} would exceed {} bytes, leaving it untouched",
                mail.getName(), configuration.maxMessageSize());
        } catch (Exception e) {
            LOGGER.warn("Failed to embed calendar attachments of mail {}, leaving it untouched", mail.getName(), e);
        }
    }

    /**
     * Result of the walk of the MIME tree: the distinct allowed URLs of the ATTACH properties of the calendar parts,
     * in order of appearance, unless the mail is unsafe to modify (signed or encrypted part, too deep MIME structure).
     */
    private final class Scan {
        private final Mail mail;
        // Keyed by normalized URI: a file referenced by several calendar parts, or spelled differently, is embedded once
        // Linked: the first maxAttachments files in order of appearance are kept, and attached in that order
        private final Map<URI, Candidate> candidates = new LinkedHashMap<>();
        private boolean unsafeToModify = false;
        private boolean tooManyCandidates = false;

        Scan(Mail mail) {
            this.mail = mail;
        }

        void add(CalendarAttach attach) {
            allowedUri(attach)
                .filter(uri -> !candidates.containsKey(uri))
                .ifPresent(uri -> {
                    // Bounds the memory used by mails referencing many files: the walk goes on, a later part may be signed
                    if (candidates.size() < configuration.maxAttachments()) {
                        candidates.put(uri, new Candidate(uri, attach));
                    } else {
                        tooManyCandidates = true;
                    }
                });
        }

        boolean isUnsafeToModify() {
            return unsafeToModify;
        }

        List<Candidate> candidates() {
            if (tooManyCandidates) {
                LOGGER.info("Mail {} references more than {} drive files, only the first {} are embedded",
                    mail.getName(), configuration.maxAttachments(), configuration.maxAttachments());
            }
            return ImmutableList.copyOf(candidates.values());
        }
    }

    private Scan scan(Mail mail, MimeMessage message) throws MessagingException, IOException {
        Scan scan = new Scan(mail);
        scan(scan, message, MimeDepth.ROOT);
        return scan;
    }

    /**
     * Number of multiparts enclosing a part.
     */
    private record MimeDepth(int value) {
        static final MimeDepth ROOT = new MimeDepth(0);

        MimeDepth child() {
            return new MimeDepth(value + 1);
        }

        boolean exceedsLimit() {
            return value >= MAX_MIME_DEPTH;
        }
    }

    private void scan(Scan scan, Part part, MimeDepth depth) throws MessagingException, IOException {
        if (scan.unsafeToModify) {
            return;
        }
        if (isAnyMimeType(part, SIGNED_OR_ENCRYPTED_MIME_TYPES)) {
            // Saving the modified message could alter the signed content (header folding, transfer encodings...)
            scan.unsafeToModify = true;
        } else if (part.isMimeType("multipart/*")) {
            scanMultipart(scan, part, depth);
        } else if (isCalendar(part)) {
            scanCalendar(scan, part);
        }
    }

    private void scanMultipart(Scan scan, Part part, MimeDepth depth) throws MessagingException, IOException {
        if (depth.exceedsLimit()) {
            // Its deepest parts, which are not walked, may be signed
            LOGGER.info("Mail {} has a MIME structure deeper than {} levels, leaving it untouched", scan.mail.getName(), MAX_MIME_DEPTH);
            scan.unsafeToModify = true;
            return;
        }
        if (part.getContent() instanceof MimeMultipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                scan(scan, multipart.getBodyPart(i), depth.child());
            }
        }
    }

    private static void scanCalendar(Scan scan, Part part) throws MessagingException, IOException {
        try (InputStream calendar = part.getInputStream()) {
            ICalendarAttachExtractor.extract(calendar, scan::add);
        }
    }

    private static boolean isCalendar(Part part) throws MessagingException {
        // An attached message named *.ics is not a calendar: its own calendars are never read
        if (part.isMimeType("message/*")) {
            return false;
        }
        return isAnyMimeType(part, CALENDAR_MIME_TYPES)
            || filename(part).map(name -> name.toLowerCase(Locale.US).endsWith(ICS_EXTENSION)).orElse(false);
    }

    private static Optional<String> filename(Part part) {
        try {
            return Optional.ofNullable(part.getFileName());
        } catch (MessagingException e) {
            return Optional.empty();
        }
    }

    private static boolean isAnyMimeType(Part part, List<String> mimeTypes) throws MessagingException {
        for (String mimeType : mimeTypes) {
            if (part.isMimeType(mimeType)) {
                return true;
            }
        }
        return false;
    }

    private Optional<URI> allowedUri(CalendarAttach attach) {
        if (attach.uri().length() > MAX_URL_LENGTH) {
            return Optional.empty();
        }
        try {
            return allowed(new URI(attach.uri()));
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    private Optional<URI> allowed(URI uri) {
        return configuration.allowedUrls().stream()
            .flatMap(allowedUrl -> allowedUrl.match(uri).stream())
            .findFirst();
    }

    /**
     * Downloads the candidates, at most maxConcurrentDownloads at a time (all mails together) and within totalTimeout,
     * keeping the files fitting the budget (the encoded size the resulting message can still grow by), in order of
     * appearance.
     *
     * <p>The budget is charged once a file is downloaded, its size being unknown before: concurrent downloads may each
     * fetch up to the whole remaining budget, the ones not fitting anymore once done being dropped. Charging the
     * maximum size upfront would avoid downloading them, but would also skip files that fit, as long as a larger
     * download holds the budget.</p>
     */
    private List<EmbeddedFile> download(Mail mail, List<Candidate> candidates, AtomicLong budget) {
        return Flux.fromIterable(candidates)
            .index()
            // Not flatMapSequential: files downloaded after a slow one would be lost upon timeout; sorted back below
            .flatMap(indexed -> download(mail, indexed.getT2(), budget).map(file -> Tuples.of(indexed.getT1(), file)),
                configuration.maxConcurrentDownloads())
            // Bounds the time a mail is held: the downloads still running are cancelled, the files already available kept
            .take(configuration.totalTimeout())
            .sort(Comparator.comparing(Tuple2::getT1))
            .map(Tuple2::getT2)
            .collectList()
            .blockOptional()
            .orElse(ImmutableList.of());
    }

    private Mono<EmbeddedFile> download(Mail mail, Candidate candidate, AtomicLong budget) {
        return Mono.defer(() -> {
            long maxSize = Math.min(configuration.maxAttachmentSize(), maxDecodedSize(budget.get()));
            if (maxSize <= 0) {
                LOGGER.info("No room left in mail {} for the calendar attachment from {}", mail.getName(), origin(candidate.uri()));
                return Mono.empty();
            }
            // Waiting for a permit is bounded by totalTimeout only. A single extraction may take several HTTP requests:
            // downloadTimeout bounds them as a whole
            return downloadPermits.withPoolable(permit -> extractor.extract(candidate.uri(), maxSize)
                    .timeout(configuration.downloadTimeout()))
                .next()
                .flatMap(file -> Mono.justOrEmpty(toEmbeddedFile(mail, candidate, file)))
                .filter(file -> reserve(mail, candidate, file, budget));
        }).onErrorResume(e -> {
            LOGGER.warn("Failed to download the calendar attachment of mail {} from {}: {}",
                mail.getName(), origin(candidate.uri()), describe(e));
            return Mono.empty();
        });
    }

    private static String describe(Throwable e) {
        if (e instanceof DownloadFailedException) {
            return e.getMessage();
        }
        return e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    private boolean reserve(Mail mail, Candidate candidate, EmbeddedFile file, AtomicLong budget) {
        long encodedSize = encodedPartSize(file.content().length) + filenameOverhead(file.filename())
            + contentTypeOverhead(file.contentType());
        long previous = budget.getAndUpdate(remaining -> remaining >= encodedSize ? remaining - encodedSize : remaining);
        if (previous < encodedSize) {
            LOGGER.info("No room left in mail {} for the calendar attachment from {} ({} bytes)",
                mail.getName(), origin(candidate.uri()), file.content().length);
            return false;
        }
        return true;
    }

    /**
     * Upper bound of the size of a part holding that many bytes, base64 encoded.
     */
    @VisibleForTesting
    static long encodedPartSize(long decodedSize) {
        long base64Size = 4 * ((decodedSize + 2) / 3);
        long lines = (base64Size + BASE64_LINE_LENGTH - 1) / BASE64_LINE_LENGTH;
        return base64Size + 2 * lines + PART_OVERHEAD;
    }

    /**
     * Upper bound of the size the filename adds to the headers of its part: it is set as both the Content-Type name
     * and the Content-Disposition filename parameters, which RFC 2231 encodes with up to 3 characters per UTF-8 byte,
     * plus the continuation parameters and folding of long values.
     */
    @VisibleForTesting
    static long filenameOverhead(String filename) {
        return 2L * FILENAME_ENCODING_FACTOR * filename.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Upper bound of the size the content type, which may come from the calendar (FMTTYPE), adds to the headers of its
     * part, folding included.
     */
    @VisibleForTesting
    static long contentTypeOverhead(String contentType) {
        return 2L * contentType.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Lower bound of the number of bytes whose part fits the given size once base64 encoded.
     */
    @VisibleForTesting
    static long maxDecodedSize(long encodedPartSize) {
        long encodedContent = encodedPartSize - PART_OVERHEAD;
        if (encodedContent <= 0) {
            return 0;
        }
        long base64Size = encodedContent / BASE64_ENCODED_LINE_LENGTH * BASE64_LINE_LENGTH;
        return base64Size / 4 * 3;
    }

    private Optional<EmbeddedFile> toEmbeddedFile(Mail mail, Candidate candidate, DownloadedFile file) {
        Optional<ContentType> declaredType = candidate.attach().formatType().flatMap(EmbedCalendarAttachments::parseContentType);
        Optional<ContentType> responseType = file.contentType().flatMap(EmbedCalendarAttachments::parseContentType);
        boolean landingPage = responseType.filter(type -> type.match(TEXT_HTML)).isPresent()
            && declaredType.filter(type -> type.match(TEXT_HTML)).isEmpty();
        if (landingPage) {
            LOGGER.warn("The calendar attachment of mail {} from {} is an HTML page, not embedding it",
                mail.getName(), origin(candidate.uri()));
            return Optional.empty();
        }
        String contentType = declaredType.or(() -> responseType)
            .filter(type -> !type.match("multipart/*") && !type.match("message/*"))
            .flatMap(type -> withCharset(type, declaredType, responseType, file.content()))
            .orElse(OCTET_STREAM);
        return Optional.of(new EmbeddedFile(filename(candidate, file), contentType, file.content()));
    }

    private static Optional<ContentType> parseContentType(String contentType) {
        try {
            return Optional.of(new ContentType(contentType));
        } catch (ParseException e) {
            return Optional.empty();
        }
    }

    /**
     * The base type, with the charset of text types as only parameter: the declared one, else the served one, else
     * the one detected from the content (US-ASCII or UTF-8). Empty for text types in an unknown charset: labelling
     * them would let jakarta.mail add the JVM default charset, that nobody declared.
     */
    private static Optional<String> withCharset(ContentType type, Optional<ContentType> declaredType,
                                                Optional<ContentType> responseType, byte[] content) {
        if (!type.match("text/*")) {
            return Optional.of(type.getBaseType().toLowerCase(Locale.US));
        }
        return knownCharset(type, declaredType, responseType)
            .or(() -> detectCharset(content))
            .map(charset -> {
                ParameterList parameters = new ParameterList();
                parameters.set("charset", charset);
                return new ContentType(type.getPrimaryType().toLowerCase(Locale.US), type.getSubType().toLowerCase(Locale.US), parameters).toString();
            });
    }

    private static Optional<String> knownCharset(ContentType type, Optional<ContentType> declaredType, Optional<ContentType> responseType) {
        return declaredType.or(() -> responseType)
            .flatMap(declared -> Optional.ofNullable(declared.getParameter("charset")))
            .or(() -> responseType.filter(served -> served.match(type.getBaseType())).flatMap(served -> Optional.ofNullable(served.getParameter("charset"))))
            .map(EmbedCalendarAttachments::sanitizeCharset)
            .filter(charset -> !charset.isEmpty());
    }

    @VisibleForTesting
    static Optional<String> detectCharset(byte[] content) {
        if (StandardCharsets.US_ASCII.newEncoder().canEncode(new String(content, StandardCharsets.ISO_8859_1))) {
            return Optional.of("us-ascii");
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(content));
            return Optional.of("utf-8");
        } catch (CharacterCodingException e) {
            return Optional.empty();
        }
    }

    private static String sanitizeCharset(String charset) {
        return CHARSET_UNSAFE_CHARACTERS.matcher(charset).replaceAll("");
    }

    /**
     * The first usable filename once sanitized: the one of the calendar, of the response, then of the URL.
     */
    private static String filename(Candidate candidate, DownloadedFile file) {
        return candidate.attach().filename().flatMap(EmbedCalendarAttachments::usableFilename)
            .or(() -> file.contentDisposition()
                .flatMap(EmbedCalendarAttachments::dispositionFilename)
                .flatMap(EmbedCalendarAttachments::usableFilename))
            .or(() -> lastPathSegment(candidate.uri()).flatMap(EmbedCalendarAttachments::usableFilename))
            .orElse(DEFAULT_FILENAME);
    }

    private static Optional<String> usableFilename(String filename) {
        return Optional.of(sanitizeFilename(filename))
            .filter(name -> !name.isEmpty() && !name.equals(".") && !name.equals(".."));
    }

    private static Optional<String> dispositionFilename(String contentDisposition) {
        try {
            return Optional.ofNullable(new ContentDisposition(contentDisposition).getParameter("filename"));
        } catch (ParseException e) {
            return Optional.empty();
        }
    }

    private static Optional<String> lastPathSegment(URI uri) {
        return Optional.ofNullable(uri.getRawPath())
            .map(path -> path.substring(path.lastIndexOf('/') + 1))
            .filter(segment -> !segment.isEmpty())
            .flatMap(segment -> {
                try {
                    return Optional.of(URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8));
                } catch (IllegalArgumentException e) {
                    return Optional.empty();
                }
            });
    }

    @VisibleForTesting
    static String sanitizeFilename(String filename) {
        String safe = HEADER_UNSAFE_CHARACTERS.matcher(filename).replaceAll("");
        String withoutPath = safe.substring(Math.max(safe.lastIndexOf('/'), safe.lastIndexOf('\\')) + 1).trim();
        if (withoutPath.codePointCount(0, withoutPath.length()) <= MAX_FILENAME_LENGTH) {
            return withoutPath;
        }
        return withoutPath.substring(0, withoutPath.offsetByCodePoints(0, MAX_FILENAME_LENGTH));
    }

    private static String origin(URI uri) {
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() >= 0 ? ":" + uri.getPort() : "");
    }

    /**
     * Modifies a copy of the message, which replaces the original only once fully modified and checked.
     */
    private void embed(Mail mail, List<EmbeddedFile> files) throws MessagingException, IOException, MessageSizeExceeded {
        MimeMessage copy = copyOf(mail.getMessage());
        MimeMultipart mixed = topLevelMixed(copy);
        for (EmbeddedFile file : files) {
            mixed.addBodyPart(toBodyPart(file));
        }
        copy.setContent(mixed);
        copy.saveChanges();
        checkSize(copy);
        mail.setMessage(copy);
        LOGGER.info("Embedded {} calendar attachment(s) in mail {}", files.size(), mail.getName());
    }

    @VisibleForTesting
    MimeMessage copyOf(MimeMessage original) throws MessagingException {
        return new ModifiedMessage(original);
    }

    /**
     * The top level multipart/mixed of the message, or a new one wrapping its original content (raw, with its content
     * headers, so that it is not re-encoded).
     */
    private static MimeMultipart topLevelMixed(MimeMessage message) throws MessagingException, IOException {
        if (message.isMimeType("multipart/mixed") && message.getContent() instanceof MimeMultipart multipart) {
            return multipart;
        }
        InternetHeaders contentHeaders = new InternetHeaders();
        for (Header header : Collections.list(message.getMatchingHeaders(CONTENT_HEADERS.toArray(String[]::new)))) {
            contentHeaders.addHeader(header.getName(), header.getValue());
        }
        byte[] rawContent;
        try (var rawStream = message.getRawInputStream()) {
            rawContent = rawStream.readAllBytes();
        }
        MimeBodyPart original = new MimeBodyPart(contentHeaders, rawContent);
        for (String header : CONTENT_HEADERS) {
            message.removeHeader(header);
        }
        MimeMultipart mixed = new MimeMultipart("mixed");
        mixed.addBodyPart(original);
        return mixed;
    }

    private static MimeBodyPart toBodyPart(EmbeddedFile file) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(file.content(), file.contentType())));
        part.setFileName(file.filename());
        part.setDisposition(Part.ATTACHMENT);
        part.setHeader("Content-Transfer-Encoding", "base64");
        return part;
    }

    private void checkSize(MimeMessage message) throws IOException, MessagingException, MessageSizeExceeded {
        SizeLimitedOutputStream outputStream = new SizeLimitedOutputStream(configuration.maxMessageSize());
        try {
            message.writeTo(outputStream);
        } catch (IOException e) {
            // jakarta.mail may wrap the exception thrown by the stream: rely on the stream state
            if (!outputStream.isLimitExceeded()) {
                throw e;
            }
            throw new MessageSizeExceeded();
        }
        if (outputStream.isLimitExceeded()) {
            throw new MessageSizeExceeded();
        }
    }
}
