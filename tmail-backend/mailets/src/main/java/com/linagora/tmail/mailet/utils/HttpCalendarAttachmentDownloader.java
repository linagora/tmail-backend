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

package com.linagora.tmail.mailet.utils;

import static io.netty.handler.codec.http.HttpHeaderNames.ACCEPT_ENCODING;
import static io.netty.handler.codec.http.HttpHeaderNames.AUTHORIZATION;
import static io.netty.handler.codec.http.HttpHeaderNames.CONTENT_DISPOSITION;
import static io.netty.handler.codec.http.HttpHeaderNames.CONTENT_ENCODING;
import static io.netty.handler.codec.http.HttpHeaderNames.CONTENT_LENGTH;
import static io.netty.handler.codec.http.HttpHeaderNames.CONTENT_TYPE;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.function.UnaryOperator;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Splitter;
import com.google.common.primitives.Longs;

import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.ChannelOption;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpResponseStatus;
import reactor.core.publisher.Mono;
import reactor.netty.ByteBufFlux;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.client.HttpClientResponse;

/**
 * Downloads files with the reactor-netty HTTP client: redirects never followed, no retry, no cookie sent, no credential
 * but the bearer token of the request, TLS with hostname verification for https URLs, only identity encoded 200 responses accepted. The body is
 * buffered in memory up to the maximum size: a larger declared Content-Length fails before reading the body, a larger
 * body fails as soon as the maximum is exceeded. The whole exchange is bounded by the download timeout. Failing or
 * cancelling a download closes its connection.
 */
public final class HttpCalendarAttachmentDownloader implements CalendarAttachmentDownloader {
    private static final String IDENTITY = "identity";
    private static final String JSON_API = "application/vnd.api+json";
    private static final int MAX_INITIAL_CAPACITY = 1024 * 1024;

    private final HttpClient httpClient;
    private final Duration downloadTimeout;

    public HttpCalendarAttachmentDownloader(Duration connectTimeout, Duration downloadTimeout) {
        this(connectTimeout, downloadTimeout, UnaryOperator.identity());
    }

    /**
     * @param customizer adapts the HTTP client, e.g. tests resolving every host to a local container
     */
    @VisibleForTesting
    public HttpCalendarAttachmentDownloader(Duration connectTimeout, Duration downloadTimeout, UnaryOperator<HttpClient> customizer) {
        this.httpClient = customizer.apply(HttpClient.create()
            .followRedirect(false)
            .disableRetry(true)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, Math.toIntExact(connectTimeout.toMillis()))
            .headers(headers -> headers.set(ACCEPT_ENCODING, IDENTITY)));
        this.downloadTimeout = downloadTimeout;
    }

    @Override
    public Mono<DownloadedFile> download(Request request, long maxSize) {
        return send(request)
            .response((response, body) -> handle(response, body, maxSize))
            .single()
            .timeout(downloadTimeout);
    }

    private HttpClient.ResponseReceiver<?> send(Request request) {
        HttpClient client = request.bearerToken()
            .map(token -> httpClient.headers(headers -> headers.set(AUTHORIZATION, "Bearer " + token)))
            .orElse(httpClient);
        return request.jsonBody()
            .<HttpClient.ResponseReceiver<?>>map(body -> client
                .headers(headers -> headers.set(CONTENT_TYPE, JSON_API))
                .post()
                .uri(request.uri())
                .send(ByteBufFlux.fromString(Mono.just(body), StandardCharsets.UTF_8, ByteBufAllocator.DEFAULT)))
            .orElseGet(() -> client.get().uri(request.uri()));
    }

    private static Mono<DownloadedFile> handle(HttpClientResponse response, ByteBufFlux body, long maxSize) {
        HttpHeaders headers = response.responseHeaders();
        if (!response.status().equals(HttpResponseStatus.OK)) {
            return Mono.error(new DownloadFailedException("Unexpected HTTP status " + response.status().code()));
        }
        if (!isIdentityEncoded(headers)) {
            return Mono.error(new DownloadFailedException("Unsupported Content-Encoding"));
        }
        Optional<Long> contentLength = Optional.ofNullable(headers.get(CONTENT_LENGTH)).map(Longs::tryParse);
        if (contentLength.filter(length -> length > maxSize).isPresent()) {
            return Mono.error(new FileTooLargeException(maxSize));
        }
        int initialCapacity = (int) Math.min(contentLength.filter(length -> length >= 0).orElse(0L), MAX_INITIAL_CAPACITY);
        return body.asByteArray()
            .reduceWith(() -> new ByteArrayOutputStream(initialCapacity), (content, chunk) -> {
                if (content.size() + (long) chunk.length > maxSize) {
                    throw new FileTooLargeException(maxSize);
                }
                content.writeBytes(chunk);
                return content;
            })
            .map(content -> new DownloadedFile(content.toByteArray(),
                Optional.ofNullable(headers.get(CONTENT_TYPE)),
                Optional.ofNullable(headers.get(CONTENT_DISPOSITION))));
    }

    private static boolean isIdentityEncoded(HttpHeaders headers) {
        return headers.getAll(CONTENT_ENCODING).stream()
            .flatMap(value -> Splitter.on(',').trimResults().omitEmptyStrings().splitToStream(value))
            .allMatch(IDENTITY::equalsIgnoreCase);
    }
}
