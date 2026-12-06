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

package com.linagora.tmail.common.chatlanguagemodel;

import static com.linagora.tmail.extension.WireMockAiServerExtension.API_KEY;
import static com.linagora.tmail.extension.WireMockAiServerExtension.MODEL;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A server whose answer to a chat completion never ends: it streams the same bytes for as long as the client listens,
 * and notices when the client closes the connection, because writing to it fails then.
 */
class EndlessStreamServer implements AutoCloseable {
    private static final byte[] VALID_EVENT = "data: {}\n\n".getBytes(UTF_8);
    private static final byte[] LINE_WITHOUT_END = "x".repeat(64 * 1024).getBytes(UTF_8);

    /**
     * A model that goes on answering: a short event every 20 ms.
     */
    static EndlessStreamServer slowEvents() throws IOException {
        return new EndlessStreamServer(VALID_EVENT, Duration.ofMillis(20));
    }

    /**
     * A server that never ends a line: 64 KiB of text at a time, as fast as the client reads them.
     */
    static EndlessStreamServer lineThatNeverEnds() throws IOException {
        return new EndlessStreamServer(LINE_WITHOUT_END, Duration.ZERO);
    }

    private final HttpServer server;
    private final ExecutorService handlers = Executors.newSingleThreadExecutor();
    private final CountDownLatch clientLeft = new CountDownLatch(1);
    private final byte[] chunk;
    private final Duration pause;

    private EndlessStreamServer(byte[] chunk, Duration pause) throws IOException {
        this.chunk = chunk;
        this.pause = pause;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(handlers);
        server.createContext("/v1/chat/completions", this::stream);
        server.start();
    }

    LlmConfig llmConfig(Duration timeout) {
        try {
            return new LlmConfig(API_KEY, new LlmModel(MODEL),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1").toURL(), timeout);
        } catch (MalformedURLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Whether the client has closed the connection, at the latest when the time is over.
     */
    boolean awaitClientLeft(Duration time) throws InterruptedException {
        return clientLeft.await(time.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void stream(HttpExchange exchange) throws IOException {
        exchange.getRequestBody().readAllBytes();
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);

        try (OutputStream out = exchange.getResponseBody()) {
            while (!Thread.currentThread().isInterrupted()) {
                out.write(chunk);
                out.flush();
                Thread.sleep(pause.toMillis());
            }
        } catch (IOException e) {
            clientLeft.countDown();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        handlers.shutdownNow();
    }
}
