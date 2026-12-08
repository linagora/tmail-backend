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
import java.io.PushbackInputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.james.mailbox.tika.TikaConfiguration;
import org.apache.james.util.ReactorUtils;
import org.apache.mailet.Mail;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.ImmutableList;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpHeaderNames;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.ByteBufFlux;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.client.HttpClientResponse;

/**
 * Delegates the parsing of TNEF parts to the <code>/unpack</code> endpoint of a Tika server, out of the James JVM.
 *
 * <p>Tika answers with a zip archive of the files of the TNEF part, its rich text body being
 * <code>message.rtf</code>. The archive is read as a stream, within limits. Its peculiarities, as of Tika 3.2.3:</p>
 * <ul>
 *     <li>its entries are not ordered: they are sorted by name, the rich text body first.</li>
 *     <li>a file having the same name as another one is prefixed with a random UUID, which is removed.</li>
 *     <li>empty files are omitted: missing files are reported as failures, so that the TNEF part is kept.</li>
 *     <li>the whole TNEF part is refused (422) when any of its files can not be extracted.</li>
 * </ul>
 */
class TikaTnefExtractor implements TnefExtractor {
    /**
     * @param maxSize maximum size of the extracted files, in total
     */
    record Limits(int maxAttachments, long maxSize) {
    }

    private record Entry(String name, byte[] contents) {
        boolean isRtfBody() {
            return UnwrapTnef.RTF_BODY_FILENAME.equals(name);
        }

        /**
         * Sanitized name, without the prefix Tika adds when another entry already has that name.
         */
        String filename(Set<String> names) {
            return UnwrapTnef.sanitizeFilename(nameWithoutUuidPrefix(names));
        }

        private String nameWithoutUuidPrefix(Set<String> names) {
            Matcher matcher = UUID_PREFIXED.matcher(name);
            if (matcher.matches() && names.contains(matcher.group(1))) {
                return matcher.group(1);
            }
            return name;
        }
    }

    private static final class LimitExceeded extends Exception {
        private static final long serialVersionUID = 1L;

        LimitExceeded(String limit) {
            super(limit, null, false, false);
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(UnwrapTnef.class);
    private static final Pattern UUID_PREFIXED = Pattern.compile("\\p{XDigit}{8}(?:-\\p{XDigit}{4}){3}-\\p{XDigit}{12}-(.*)", Pattern.DOTALL);
    private static final Comparator<Entry> RTF_BODY_FIRST = Comparator.comparing(entry -> !entry.isRtfBody());

    private final HttpClient httpClient;
    private final Duration timeout;
    private final Limits limits;
    private final boolean includeRtfBody;

    TikaTnefExtractor(TikaConfiguration tika, Duration timeout, Limits limits, boolean includeRtfBody) {
        this.httpClient = HttpClient.create()
            .host(tika.getHost())
            .port(tika.getPort())
            .headers(headers -> headers
                .set(HttpHeaderNames.CONTENT_TYPE, "application/vnd.ms-tnef")
                .set(HttpHeaderNames.ACCEPT, "application/zip"));
        this.timeout = timeout;
        this.limits = limits;
        this.includeRtfBody = includeRtfBody;
    }

    @Override
    public Optional<Content> extract(Mail mail, byte[] tnef, UnwrapTnef.TnefStructure structure) throws IOException {
        try {
            return Optional.of(toContent(unpack(tnef), structure));
        } catch (LimitExceeded e) {
            LOGGER.info("Tika response for a TNEF part of mail {} exceeds {}, leaving it untouched", mail.getName(), e.getMessage());
            return Optional.empty();
        }
    }

    private Content toContent(List<Entry> entries, UnwrapTnef.TnefStructure structure) {
        Set<String> names = entries.stream().map(Entry::name).collect(Collectors.toSet());
        List<Entry> sorted = entries.stream()
            .filter(entry -> includeRtfBody || !entry.isRtfBody())
            .sorted(RTF_BODY_FIRST.thenComparing(entry -> entry.filename(names)))
            .toList();
        ImmutableList.Builder<ExtractedFile> files = ImmutableList.builder();
        int index = 0;
        for (Entry entry : sorted) {
            index++;
            files.add(new ExtractedFile(filenameOrDefault(entry.filename(names), index), entry.contents()));
        }
        // An attached file named as the RTF body may be mistaken for it: the original part is then needlessly kept, at worst
        int missing = structure.attachments() - countAttachments(entries);
        return new Content(files.build(), Math.max(0, missing));
    }

    private static String filenameOrDefault(String filename, int index) {
        return filename.isEmpty() ? UnwrapTnef.DEFAULT_ATTACHMENT_NAME + "-" + index : filename;
    }

    private List<Entry> unpack(byte[] tnef) throws IOException, LimitExceeded {
        Flux<ByteBuffer> response = httpClient.put()
            .uri("/unpack")
            .send(Mono.fromSupplier(() -> Unpooled.wrappedBuffer(tnef)))
            .response(TikaTnefExtractor::content)
            // Deadline for the whole exchange, response included
            .takeUntilOther(Mono.delay(timeout)
                .then(Mono.error(() -> new TimeoutException("No complete response from Tika within " + timeout))));
        // Closing the stream cancels the call
        try (InputStream inputStream = ReactorUtils.toInputStream(response)) {
            return readZip(inputStream);
        }
    }

    private static Publisher<ByteBuffer> content(HttpClientResponse response, ByteBufFlux content) {
        return switch (response.status().code()) {
            case 200 -> content.asByteArray()
                .map(ByteBuffer::wrap)
                .switchIfEmpty(Mono.error(() -> new IOException("Empty response from Tika")));
            // Nothing to extract
            case 204 -> Flux.empty();
            default -> Flux.error(new IOException("Unexpected response from Tika: " + response.status()));
        };
    }

    private List<Entry> readZip(InputStream inputStream) throws IOException, LimitExceeded {
        PushbackInputStream pushbackInputStream = new PushbackInputStream(inputStream);
        int firstByte = pushbackInputStream.read();
        if (firstByte < 0) {
            return ImmutableList.of();
        }
        pushbackInputStream.unread(firstByte);
        List<Entry> entries = readEntries(new ZipInputStream(pushbackInputStream));
        if (entries.isEmpty()) {
            throw new IOException("The response of Tika is not a zip archive");
        }
        return entries;
    }

    private List<Entry> readEntries(ZipInputStream zip) throws IOException, LimitExceeded {
        List<Entry> entries = new ArrayList<>();
        long remainingSize = limits.maxSize();
        for (ZipEntry zipEntry = zip.getNextEntry(); zipEntry != null; zipEntry = zip.getNextEntry()) {
            Entry entry = new Entry(zipEntry.getName(), readEntry(zip, remainingSize));
            entries.add(entry);
            remainingSize -= entry.contents().length;
            // The RTF body, if any, does not count
            checkAttachments(entries.size() - 1);
        }
        checkAttachments(countAttachments(entries));
        return entries;
    }

    // Limits are bounded by Integer.MAX_VALUE - 1
    private byte[] readEntry(ZipInputStream zip, long maxSize) throws IOException, LimitExceeded {
        byte[] contents = zip.readNBytes(Math.toIntExact(maxSize + 1));
        if (contents.length > maxSize) {
            throw new LimitExceeded(limits.maxSize() + " bytes");
        }
        return contents;
    }

    private void checkAttachments(int attachments) throws LimitExceeded {
        if (attachments > limits.maxAttachments()) {
            throw new LimitExceeded(limits.maxAttachments() + " attachments");
        }
    }

    private static int countAttachments(List<Entry> entries) {
        boolean hasRtfBody = entries.stream().anyMatch(Entry::isRtfBody);
        return entries.size() - (hasRtfBody ? 1 : 0);
    }
}
