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
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Optional;

import org.apache.james.mailbox.tika.TikaConfiguration;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.ImmutableList;
import com.linagora.tmail.mailet.UnwrapTnef;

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
public class TikaTnefExtractor implements TnefExtractor {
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
    private final TikaArchiveReader.Limits limits;

    public TikaTnefExtractor(TikaConfiguration tika, Duration timeout, TikaArchiveReader.Limits limits) {
        this.httpClient = HttpClient.create()
            .host(tika.getHost())
            .port(tika.getPort())
            .headers(headers -> headers
                .set(HttpHeaderNames.CONTENT_TYPE, "application/vnd.ms-tnef")
                .set(HttpHeaderNames.ACCEPT, "application/zip"));
        this.timeout = timeout;
        this.limits = limits;
    }

    @Override
    public Optional<Content> extract(TnefPart tnefPart) throws IOException {
        if (!limits.includeRtfBody() && tnefPart.structure().attachments() == 0) {
            return Optional.empty();
        }
        String mailName = tnefPart.mail().getName();
        try {
            return Optional.of(toContent(unpack(tnefPart), tnefPart.structure()));
        } catch (TikaArchiveReader.LimitExceeded e) {
            LOGGER.info("Tika response for a TNEF part of mail {} exceeds {}, leaving it untouched", mailName, e.getMessage());
            return Optional.empty();
        } catch (RefusedByTika e) {
            LOGGER.warn("Tika can not parse a TNEF part of mail {}, leaving it untouched", mailName);
            return Optional.empty();
        }
    }

    private Content toContent(TikaArchive archive, TnefStructure structure) {
        ImmutableList.Builder<ExtractedFile> files = ImmutableList.builder();
        archive.rtfBody()
            .filter(rtfBody -> limits.includeRtfBody())
            .ifPresent(files::add);
        files.addAll(archive.attachments());
        // An attached file named as the RTF body may be mistaken for it: the original part is then needlessly kept, at worst
        int missing = structure.attachments() - archive.attachmentCount();
        return new Content(files.build(), Math.max(0, missing));
    }

    private TikaArchive unpack(TnefPart tnefPart) throws IOException, TikaArchiveReader.LimitExceeded {
        Flux<ByteBuffer> response = httpClient.put()
            .uri("/unpack")
            .send(Mono.fromSupplier(() -> Unpooled.wrappedBuffer(tnefPart.bytes())))
            .response(TikaTnefExtractor::content)
            .takeUntilOther(Mono.delay(remainingTime(tnefPart))
                .then(Mono.error(this::timeoutException)));
        return new TikaArchiveReader(limits).read(response);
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
}
