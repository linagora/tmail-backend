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
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.james.mailbox.tika.TikaConfiguration;
import org.apache.james.util.ReactorUtils;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.ImmutableList;
import com.google.common.io.ByteStreams;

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
 *     <li>a file without name is named after its position (from 0, the rich text body being counted if any).</li>
 *     <li>empty files are omitted: missing files are reported as failures, so that the TNEF part is kept.</li>
 *     <li>the whole TNEF part is refused (422) when any of its files can not be extracted: it is left untouched.</li>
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
    }

    /**
     * Content of the archive returned by Tika.
     */
    private record Archive(List<Entry> entries) {
        private static final Pattern UUID_PREFIXED = Pattern.compile("\\p{XDigit}{8}(?:-\\p{XDigit}{4}){3}-\\p{XDigit}{12}-(.*)", Pattern.DOTALL);
        private static final Pattern POSITION = Pattern.compile("[0-9]{1,9}");

        int rtfBodyCount() {
            return entries.stream().anyMatch(Entry::isRtfBody) ? 1 : 0;
        }

        int attachmentCount() {
            return entries.size() - rtfBodyCount();
        }

        Optional<ExtractedFile> rtfBody() {
            return entries.stream()
                .filter(Entry::isRtfBody)
                .map(entry -> new ExtractedFile(entry.name(), entry.contents()))
                .findFirst();
        }

        /**
         * Attachments, with the filenames Apache POI would give them.
         */
        List<ExtractedFile> attachments() {
            Set<String> names = entries.stream().map(Entry::name).collect(Collectors.toSet());
            List<ExtractedFile> sorted = entries.stream()
                .filter(entry -> !entry.isRtfBody())
                .map(entry -> new ExtractedFile(filename(withoutUuidPrefix(entry.name(), names)), entry.contents()))
                .sorted(Comparator.comparing(ExtractedFile::filename))
                .toList();
            return IntStream.range(0, sorted.size())
                .mapToObj(index -> named(sorted.get(index), index))
                .toList();
        }

        private static String withoutUuidPrefix(String name, Set<String> names) {
            Matcher matcher = UUID_PREFIXED.matcher(name);
            return matcher.matches() && names.contains(matcher.group(1)) ? matcher.group(1) : name;
        }

        private String filename(String name) {
            return positionOfUnnamedAttachment(name)
                .map(Archive::generatedName)
                .orElseGet(() -> UnwrapTnef.sanitizeFilename(name));
        }

        /**
         * Numbers which can not be the position of a file of this archive are actual filenames: Tika does not count the
         * empty files that it omits.
         */
        private Optional<Integer> positionOfUnnamedAttachment(String name) {
            return Optional.of(name)
                .filter(value -> POSITION.matcher(value).matches())
                .map(value -> Integer.parseInt(value) - rtfBodyCount())
                .filter(position -> position >= 0 && position < attachmentCount());
        }

        private static ExtractedFile named(ExtractedFile file, int index) {
            return file.filename().isEmpty() ? new ExtractedFile(generatedName(index), file.contents()) : file;
        }

        private static String generatedName(int index) {
            return UnwrapTnef.DEFAULT_ATTACHMENT_NAME + "-" + (index + 1);
        }
    }

    /**
     * Remembers the last bytes read: a complete archive ends with its end of central directory record, whereas
     * {@link ZipInputStream} does not read it and takes an archive cut between two entries for a complete one.
     */
    private static final class ArchiveEndInputStream extends InputStream {
        private static final int END_RECORD_LENGTH = 22;
        private static final int END_RECORD_SIGNATURE = 0x06054B50;
        private static final int ENTRY_COUNT_OFFSET = 10;

        private final InputStream in;
        private final byte[] end = new byte[END_RECORD_LENGTH];

        ArchiveEndInputStream(InputStream in) {
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            byte[] buffer = new byte[1];
            return read(buffer, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(buffer[0]);
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int read = in.read(bytes, offset, length);
            if (read > 0) {
                int kept = Math.min(read, end.length);
                System.arraycopy(end, kept, end, 0, end.length - kept);
                System.arraycopy(bytes, offset + read - kept, end, end.length - kept, kept);
            }
            return read;
        }

        void checkComplete(int entryCount) throws IOException {
            ByteStreams.exhaust(this);
            ByteBuffer endRecord = ByteBuffer.wrap(end).order(ByteOrder.LITTLE_ENDIAN);
            if (endRecord.getInt(0) != END_RECORD_SIGNATURE || Short.toUnsignedInt(endRecord.getShort(ENTRY_COUNT_OFFSET)) != entryCount) {
                throw new IOException("The response of Tika is not a complete zip archive");
            }
        }
    }

    private static final class LimitExceeded extends Exception {
        private static final long serialVersionUID = 1L;

        LimitExceeded(String limit) {
            super(limit, null, false, false);
        }
    }

    /**
     * Unchecked, for reactor not to wrap it.
     */
    private static final class RefusedByTika extends RuntimeException {
        private static final long serialVersionUID = 1L;

        RefusedByTika() {
            super("TNEF part refused by Tika", null, false, false);
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(UnwrapTnef.class);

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
    public Optional<Content> extract(TnefPart tnefPart) throws IOException {
        if (!includeRtfBody && tnefPart.structure().attachments() == 0) {
            return Optional.empty();
        }
        String mailName = tnefPart.mail().getName();
        try {
            return Optional.of(toContent(unpack(tnefPart), tnefPart.structure()));
        } catch (LimitExceeded e) {
            LOGGER.info("Tika response for a TNEF part of mail {} exceeds {}, leaving it untouched", mailName, e.getMessage());
            return Optional.empty();
        } catch (RefusedByTika e) {
            LOGGER.warn("Tika can not parse a TNEF part of mail {}, leaving it untouched", mailName);
            return Optional.empty();
        }
    }

    private Content toContent(Archive archive, UnwrapTnef.TnefStructure structure) {
        ImmutableList.Builder<ExtractedFile> files = ImmutableList.builder();
        archive.rtfBody()
            .filter(rtfBody -> includeRtfBody)
            .ifPresent(files::add);
        files.addAll(archive.attachments());
        // An attached file named as the RTF body may be mistaken for it: the original part is then needlessly kept, at worst
        int missing = structure.attachments() - archive.attachmentCount();
        return new Content(files.build(), Math.max(0, missing));
    }

    private Archive unpack(TnefPart tnefPart) throws IOException, LimitExceeded {
        Flux<ByteBuffer> response = httpClient.put()
            .uri("/unpack")
            .send(Mono.fromSupplier(() -> Unpooled.wrappedBuffer(tnefPart.bytes())))
            .response(TikaTnefExtractor::content)
            .takeUntilOther(Mono.delay(remainingTime(tnefPart))
                .then(Mono.error(this::timeoutException)));
        // Closing the stream cancels the call
        try (InputStream inputStream = ReactorUtils.toInputStream(response)) {
            return readArchive(inputStream);
        }
    }

    /**
     * The timeout applies to all the TNEF parts of a mail, responses included.
     */
    private Duration remainingTime(TnefPart tnefPart) throws IOException {
        Duration remaining = timeout.minus(tnefPart.elapsed());
        if (!remaining.isPositive()) {
            throw timeoutException();
        }
        return remaining;
    }

    private IOException timeoutException() {
        return new IOException("TNEF parts not unpacked by Tika within " + timeout);
    }

    private static Publisher<ByteBuffer> content(HttpClientResponse response, ByteBufFlux content) {
        return switch (response.status().code()) {
            case 200 -> content.asByteArray()
                .map(ByteBuffer::wrap)
                .switchIfEmpty(Mono.error(() -> new IOException("Empty response from Tika")));
            // Nothing to extract
            case 204 -> Flux.empty();
            case 422 -> Flux.error(new RefusedByTika());
            default -> Flux.error(new IOException("Unexpected response from Tika: " + response.status()));
        };
    }

    private Archive readArchive(InputStream inputStream) throws IOException, LimitExceeded {
        ArchiveEndInputStream archiveInputStream = new ArchiveEndInputStream(inputStream);
        PushbackInputStream pushbackInputStream = new PushbackInputStream(archiveInputStream);
        int firstByte = pushbackInputStream.read();
        if (firstByte < 0) {
            return new Archive(ImmutableList.of());
        }
        pushbackInputStream.unread(firstByte);
        Archive archive = readEntries(new ZipInputStream(pushbackInputStream));
        archiveInputStream.checkComplete(archive.entries().size());
        return archive;
    }

    private Archive readEntries(ZipInputStream zip) throws IOException, LimitExceeded {
        List<Entry> entries = new ArrayList<>();
        long remainingSize = limits.maxSize();
        for (ZipEntry zipEntry = zip.getNextEntry(); zipEntry != null; zipEntry = zip.getNextEntry()) {
            Entry entry = readEntry(zip, zipEntry.getName(), remainingSize);
            entries.add(entry);
            remainingSize -= entry.contents().length;
            // The RTF body, if any, does not count
            checkAttachments(entries.size() - 1);
        }
        Archive archive = new Archive(entries);
        checkAttachments(archive.attachmentCount());
        return archive;
    }

    private Entry readEntry(ZipInputStream zip, String name, long maxSize) throws IOException, LimitExceeded {
        Entry ignored = new Entry(name, new byte[0]);
        if (!includeRtfBody && ignored.isRtfBody()) {
            checkSize(ByteStreams.exhaust(ByteStreams.limit(zip, limits.maxSize() + 1)), limits.maxSize());
            return ignored;
        }
        // Sizes are lower than Integer.MAX_VALUE
        byte[] contents = zip.readNBytes(Math.toIntExact(maxSize + 1));
        checkSize(contents.length, maxSize);
        return new Entry(name, contents);
    }

    private void checkSize(long size, long maxSize) throws LimitExceeded {
        if (size > maxSize) {
            throw new LimitExceeded(limits.maxSize() + " bytes");
        }
    }

    private void checkAttachments(int attachments) throws LimitExceeded {
        if (attachments > limits.maxAttachments()) {
            throw new LimitExceeded(limits.maxAttachments() + " attachments");
        }
    }
}
