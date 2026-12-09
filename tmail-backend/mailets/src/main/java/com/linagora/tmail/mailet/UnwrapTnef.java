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
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

import org.apache.james.mailbox.tika.TikaConfiguration;
import org.apache.james.util.DurationParser;
import org.apache.james.util.Size;
import org.apache.mailet.Mail;
import org.apache.mailet.base.GenericMailet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;
import com.google.inject.Inject;
import com.linagora.tmail.mailet.tnef.Extraction;
import com.linagora.tmail.mailet.tnef.MimeRewriter;
import com.linagora.tmail.mailet.tnef.OutputBudget;
import com.linagora.tmail.mailet.tnef.OutputSizeLimit;
import com.linagora.tmail.mailet.tnef.PoiRecordLimits;
import com.linagora.tmail.mailet.tnef.PoiTnefExtractor;
import com.linagora.tmail.mailet.tnef.TikaArchiveReader;
import com.linagora.tmail.mailet.tnef.TikaTnefExtractor;
import com.linagora.tmail.mailet.tnef.TnefCandidate;
import com.linagora.tmail.mailet.tnef.TnefExtractor;
import com.linagora.tmail.mailet.tnef.TnefScan;
import com.linagora.tmail.mailet.tnef.TnefScanner;
import com.linagora.tmail.mailet.tnef.TnefUnwrapper;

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
 *     <li>it contains more than <code>maxTnefParts</code> TNEF parts</li>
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
 *     <li><b>maxTnefParts</b> (optional, default <code>20</code>): mails containing more TNEF parts than this value are
 *     left untouched, whatever <code>useTika</code>.</li>
 *     <li><b>maxRtfSize</b> (optional, default <code>16M</code>): TNEF parts whose compressed RTF properties declare
 *     more decompressed bytes than this value, in total, are left untouched. RTF stores pictures hex encoded, doubling
 *     their size: a rich text body with a few megabytes of inline pictures takes about twice as much. Units: B, K, M,
 *     G.</li>
 *     <li><b>maxOutputSize</b> (optional, default <code>20M</code>): mails which would be larger than this value
 *     once unwrapped are left untouched. Units: B, K, M, G.</li>
 *     <li><b>useTika</b> (optional, default <code>false</code>): delegates TNEF parsing to the Tika server of
 *     <code>tika.properties</code> instead of parsing with Apache POI in the James JVM: see {@link TikaTnefExtractor}.
 *     The JVM-wide Apache POI limits and <code>maxRtfSize</code> then do not apply; the checks performed before parsing
 *     still do.
 *     Initialization fails when Tika is not available.</li>
 *     <li><b>tikaTimeout</b> (optional, default <code>30s</code>, only when <code>useTika</code> is set): maximum
 *     time spent unwrapping the TNEF parts of a mail, all Tika calls included. The mail is left untouched beyond it.</li>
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

    private record Parameter(String name, String defaultValue) {
    }

    private static final String INCLUDE_RTF_BODY = "includeRtfBody";
    private static final String KEEP_ORIGINAL = "keepOriginal";
    private static final String USE_TIKA = "useTika";
    private static final Parameter MAX_TNEF_SIZE = new Parameter("maxTnefSize", "14M");
    private static final Parameter MAX_ATTACHMENTS = new Parameter("maxAttachments", "100");
    private static final Parameter MAX_TNEF_PARTS = new Parameter("maxTnefParts", "20");
    private static final Parameter MAX_RTF_SIZE = new Parameter("maxRtfSize", "16M");
    private static final Parameter MAX_OUTPUT_SIZE = new Parameter("maxOutputSize", "20M");
    private static final Parameter TIKA_TIMEOUT = new Parameter("tikaTimeout", "30s");

    /**
     * A modification of the copy of the message being unwrapped.
     */
    @FunctionalInterface
    public interface Action {
        void apply() throws MessagingException;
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

    private record Configuration(boolean includeRtfBody, int maxTnefParts, TnefUnwrapper.Settings unwrapping, OutputSizeLimit outputSizeLimit) {
    }

    private Optional<TikaConfiguration> tikaConfiguration = Optional.empty();
    private Configuration configuration;
    private TnefExtractor extractor;

    // Optional: some applications (eg memory) do not bind any Tika configuration
    @Inject(optional = true)
    void setTikaConfiguration(TikaConfiguration tikaConfiguration) {
        this.tikaConfiguration = Optional.of(tikaConfiguration);
    }

    @Override
    public void init() throws MessagingException {
        TnefUnwrapper.Settings unwrapping = new TnefUnwrapper.Settings(
            getInitParameter(KEEP_ORIGINAL, false),
            parseSizeParameter(MAX_TNEF_SIZE),
            parsePositiveParameter(MAX_ATTACHMENTS));
        configuration = new Configuration(
            getInitParameter(INCLUDE_RTF_BODY, true),
            parsePositiveParameter(MAX_TNEF_PARTS),
            unwrapping,
            new OutputSizeLimit(parseSizeParameter(MAX_OUTPUT_SIZE)));
        extractor = getInitParameter(USE_TIKA, false) ? tikaExtractor() : poiExtractor();
    }

    private TnefExtractor poiExtractor() throws MessagingException {
        long maxRtfSize = parseSizeParameter(MAX_RTF_SIZE);
        new PoiRecordLimits(Math.toIntExact(configuration.unwrapping().maxTnefSize()), Math.toIntExact(maxRtfSize)).adjust();
        return new PoiTnefExtractor(configuration.includeRtfBody(), maxRtfSize);
    }

    private TnefExtractor tikaExtractor() throws MessagingException {
        TikaConfiguration tika = tikaConfiguration
            .filter(TikaConfiguration::isEnabled)
            .orElseThrow(() -> new MessagingException(USE_TIKA + " requires Tika, which is either not supported by this application or not enabled in tika.properties"));
        return new TikaTnefExtractor(tika, parseTikaTimeout(), new TikaArchiveReader.Limits(configuration.includeRtfBody(),
            configuration.unwrapping().maxAttachments(), configuration.outputSizeLimit().maxSize()));
    }

    private Duration parseTikaTimeout() throws MessagingException {
        String value = getInitParameter(TIKA_TIMEOUT.name(), TIKA_TIMEOUT.defaultValue());
        Duration timeout;
        try {
            timeout = DurationParser.parse(value, ChronoUnit.SECONDS);
        } catch (Exception e) {
            throw new MessagingException("Invalid " + TIKA_TIMEOUT.name() + ": " + value, e);
        }
        if (!timeout.isPositive()) {
            throw new MessagingException(TIKA_TIMEOUT.name() + " must be strictly positive, got " + value);
        }
        return timeout;
    }

    private long parseSizeParameter(Parameter parameter) throws MessagingException {
        String value = getInitParameter(parameter.name(), parameter.defaultValue());
        long bytes;
        try {
            bytes = Size.parse(value).asBytes();
        } catch (Exception e) {
            throw new MessagingException("Invalid " + parameter.name() + ": " + value, e);
        }
        if (bytes <= 0 || bytes >= Integer.MAX_VALUE) {
            throw new MessagingException(parameter.name() + " must be strictly positive and lower than 2G, got " + value);
        }
        return bytes;
    }

    private int parsePositiveParameter(Parameter parameter) throws MessagingException {
        String value = getInitParameter(parameter.name(), parameter.defaultValue());
        int parsed;
        try {
            parsed = Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new MessagingException("Invalid " + parameter.name() + ": " + value, e);
        }
        if (parsed <= 0) {
            throw new MessagingException(parameter.name() + " must be strictly positive, got " + value);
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
            TnefScan scan = new TnefScanner(mail).scan(mail.getMessage());
            if (scan.hasCandidates() && hasAllowedTnefParts(mail, scan)) {
                // Mails whose content other than TNEF parts already exceeds the output size are neither copied nor parsed
                new OutputBudget(scan, configuration.outputSizeLimit()).check();
                unwrapCopy(mail);
            }
        } catch (OutputBudget.OutputSizeExceeded e) {
            LOGGER.info("Unwrapping TNEF attachment(s) of mail {} would generate a message of at least {} bytes (more than {}), leaving it untouched",
                mail.getName(), e.estimatedSize(), configuration.outputSizeLimit().maxSize());
        } catch (Exception e) {
            LOGGER.warn("Failed to unwrap TNEF attachment(s) of mail {}, leaving it untouched", mail.getName(), e);
        }
    }

    private boolean hasAllowedTnefParts(Mail mail, TnefScan scan) {
        int tnefParts = scan.candidates().size();
        if (tnefParts > configuration.maxTnefParts()) {
            LOGGER.info("Mail {} contains {} TNEF parts (more than {}), leaving it untouched",
                mail.getName(), tnefParts, configuration.maxTnefParts());
            return false;
        }
        return true;
    }

    /**
     * Unwraps a copy of the message, which replaces the original only once all modifications succeeded: the original
     * message is never partially modified.
     */
    private void unwrapCopy(Mail mail) throws MessagingException, IOException, OutputBudget.OutputSizeExceeded {
        MimeMessage copy = copyOf(mail.getMessage());
        TnefUnwrapper unwrapper = new TnefUnwrapper(mail, extractor, configuration.unwrapping());
        TnefScan scan = new TnefScanner(mail).scan(copy);
        if (!scan.hasCandidates()) {
            return;
        }
        List<Action> actions = plan(scan, unwrapper);
        if (actions.isEmpty()) {
            return;
        }
        for (Action action : actions) {
            apply(action);
        }
        copy.saveChanges();
        configuration.outputSizeLimit().check(copy);
        mail.setMessage(copy);
        LOGGER.info("Unwrapped TNEF attachment(s) of mail {}", mail.getName());
    }

    /**
     * Parses the TNEF candidates of a successful scan and computes the modifications to apply, without touching the
     * message. Stops, before parsing any further TNEF part, as soon as the unwrapped message would exceed the
     * maximum output size.
     */
    private List<Action> plan(TnefScan scan, TnefUnwrapper unwrapper) throws MessagingException, IOException, OutputBudget.OutputSizeExceeded {
        MimeRewriter rewriter = new MimeRewriter();
        OutputBudget budget = new OutputBudget(scan, configuration.outputSizeLimit());
        budget.check();
        for (TnefCandidate candidate : scan.candidates()) {
            Optional<Extraction> maybeExtraction = unwrapper.unwrap(candidate.part());
            budget.account(candidate, maybeExtraction);
            maybeExtraction.ifPresent(extraction -> rewriter.replace(candidate, extraction));
        }
        return rewriter.actions(scan);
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
}
