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
import java.io.PushbackInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.james.util.ReactorUtils;

import com.google.common.collect.ImmutableList;
import com.google.common.io.ByteStreams;

import reactor.core.publisher.Flux;

/**
 * Reads a response of Tika, as a stream and within limits.
 */
public class TikaArchiveReader {
    /**
     * @param maxSize maximum size of the extracted files, in total
     */
    public record Limits(boolean includeRtfBody, int maxAttachments, long maxSize) {
    }

    static final class LimitExceeded extends Exception {
        private static final long serialVersionUID = 1L;

        private LimitExceeded(String limit) {
            super(limit, null, false, false);
        }
    }

    /**
     * Remembers the last bytes received: a complete archive ends with its end of central directory record, whereas
     * {@link ZipInputStream} does not read it and takes an archive cut between two entries for a complete one.
     */
    private static final class ArchiveEnd {
        private static final int END_RECORD_LENGTH = 22;
        private static final int END_RECORD_SIGNATURE = 0x06054B50;
        private static final int ENTRY_COUNT_OFFSET = 10;

        private final byte[] end = new byte[END_RECORD_LENGTH];

        void record(ByteBuffer chunk) {
            ByteBuffer unread = chunk.duplicate();
            int kept = Math.min(unread.remaining(), end.length);
            System.arraycopy(end, kept, end, 0, end.length - kept);
            unread.position(unread.limit() - kept);
            unread.get(end, end.length - kept, kept);
        }

        void checkComplete(TikaArchive archive) throws IOException {
            ByteBuffer endRecord = ByteBuffer.wrap(end).order(ByteOrder.LITTLE_ENDIAN);
            int entryCount = Short.toUnsignedInt(endRecord.getShort(ENTRY_COUNT_OFFSET));
            if (endRecord.getInt(0) != END_RECORD_SIGNATURE || entryCount != archive.entries().size()) {
                throw new IOException("The response of Tika is not a complete zip archive");
            }
        }
    }

    private final Limits limits;
    private final ArchiveEnd archiveEnd = new ArchiveEnd();
    private long remainingSize;

    TikaArchiveReader(Limits limits) {
        this.limits = limits;
        this.remainingSize = limits.maxSize();
    }

    /**
     * To be called once.
     */
    TikaArchive read(Flux<ByteBuffer> response) throws IOException, LimitExceeded {
        // Closing the stream cancels the call
        try (InputStream inputStream = ReactorUtils.toInputStream(response.doOnNext(archiveEnd::record))) {
            return readArchive(inputStream);
        }
    }

    private TikaArchive readArchive(InputStream inputStream) throws IOException, LimitExceeded {
        PushbackInputStream pushbackInputStream = new PushbackInputStream(inputStream);
        int firstByte = pushbackInputStream.read();
        if (firstByte < 0) {
            return new TikaArchive(ImmutableList.of());
        }
        pushbackInputStream.unread(firstByte);
        // Closed to release its Inflater, once the archive is checked: this closes the underlying stream too
        try (ZipInputStream zip = new ZipInputStream(pushbackInputStream)) {
            TikaArchive archive = readEntries(zip);
            ByteStreams.exhaust(inputStream);
            archiveEnd.checkComplete(archive);
            return archive;
        }
    }

    private TikaArchive readEntries(ZipInputStream zip) throws IOException, LimitExceeded {
        List<TikaArchive.Entry> entries = new ArrayList<>();
        for (ZipEntry zipEntry = zip.getNextEntry(); zipEntry != null; zipEntry = zip.getNextEntry()) {
            entries.add(readEntry(zip, zipEntry));
            // The RTF body, if any, does not count
            checkAttachments(entries.size() - 1);
        }
        TikaArchive archive = new TikaArchive(entries);
        checkAttachments(archive.attachmentCount());
        return archive;
    }

    private TikaArchive.Entry readEntry(ZipInputStream zip, ZipEntry zipEntry) throws IOException, LimitExceeded {
        TikaArchive.Entry ignored = new TikaArchive.Entry(zipEntry.getName(), new byte[0]);
        if (!limits.includeRtfBody() && ignored.isRtfBody()) {
            skipContents(zip);
            return ignored;
        }
        return new TikaArchive.Entry(zipEntry.getName(), readContents(zip));
    }

    private void skipContents(ZipInputStream zip) throws IOException, LimitExceeded {
        if (ByteStreams.exhaust(ByteStreams.limit(zip, limits.maxSize() + 1)) > limits.maxSize()) {
            throw sizeExceeded();
        }
    }

    private byte[] readContents(ZipInputStream zip) throws IOException, LimitExceeded {
        // Sizes are lower than Integer.MAX_VALUE
        byte[] contents = zip.readNBytes(Math.toIntExact(remainingSize + 1));
        if (contents.length > remainingSize) {
            throw sizeExceeded();
        }
        remainingSize -= contents.length;
        return contents;
    }

    private LimitExceeded sizeExceeded() {
        return new LimitExceeded(limits.maxSize() + " bytes");
    }

    private void checkAttachments(int attachments) throws LimitExceeded {
        if (attachments > limits.maxAttachments()) {
            throw new LimitExceeded(limits.maxAttachments() + " attachments");
        }
    }
}
