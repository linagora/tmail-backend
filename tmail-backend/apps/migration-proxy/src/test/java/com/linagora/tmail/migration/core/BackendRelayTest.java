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

package com.linagora.tmail.migration.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.apache.james.protocols.api.ProxyInformation;
import org.apache.james.protocols.netty.ConnectionLimitUpstreamHandler;
import org.apache.james.protocols.netty.ConnectionPerIpLimitUpstreamHandler;
import org.apache.james.protocols.netty.HandlerConstants;
import org.apache.james.util.Host;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.migration.BackendTlsTestFixture;
import com.linagora.tmail.migration.StubBackendServer;
import com.linagora.tmail.migration.imap.ImapBackendDialog;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.LineBasedFrameDecoder;

class BackendRelayTest {
    private static final String LOGIN_PREFIX = ImapBackendDialog.PROXY_TAG + " LOGIN";

    private StubBackendServer backend;
    private EventLoopGroup clientFacingGroup;
    private Channel clientFacingServer;
    private final CompletableFuture<Channel> acceptedClientChannel = new CompletableFuture<>();
    private BackendRelay relay;
    private BackendTlsTestFixture tlsFixture;

    @BeforeEach
    void setUp() {
        relay = new BackendRelay(new MigrationProxyMetrics(new RecordingMetricFactory()));
        clientFacingGroup = new NioEventLoopGroup(1);
    }

    @AfterEach
    void tearDown() {
        if (clientFacingServer != null) {
            clientFacingServer.close().awaitUninterruptibly();
        }
        clientFacingGroup.shutdownGracefully();
        if (backend != null) {
            backend.close();
        }
        if (tlsFixture != null) {
            tlsFixture.close();
        }
    }

    @Test
    void shouldAuthenticateBackendThenPipeBothDirections() throws Exception {
        backend = new StubBackendServer("* OK backend ready")
            .reply(LOGIN_PREFIX, ImapBackendDialog.PROXY_TAG + " OK LOGIN completed");
        int backendPort = backend.start();
        int clientFacingPort = startClientFacingServer();

        try (Socket clientSocket = new Socket("127.0.0.1", clientFacingPort)) {
            Channel clientChannel = acceptedClientChannel.get();

            Optional<Channel> backendChannel = relay.connectAndAuthenticate(clientChannel,
                new BackendRelay.RelayRequest(new Backend("new", Host.from("127.0.0.1", backendPort), false, false, false, Optional.empty()),
                    () -> new ImapBackendDialog("bob@domain.tld", "secret"),
                    Optional.empty(), Duration.ofSeconds(10), Optional.empty()));

            assertThat(backendChannel).isPresent();
            await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(backend.receivedLines()).anyMatch(line -> line.startsWith(LOGIN_PREFIX)));

            relay.takeOverClient(clientChannel, backendChannel.get(),
                new Backend("new", Host.from("127.0.0.1", backendPort), false, false, false, Optional.empty()));

            // client -> backend
            OutputStream out = clientSocket.getOutputStream();
            out.write("a1 SELECT INBOX\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(backend.receivedLines()).contains("a1 SELECT INBOX"));

            // backend -> client
            backend.pushToClient("a1 OK SELECT completed\r\n");
            BufferedReader reader = new BufferedReader(new InputStreamReader(clientSocket.getInputStream(), StandardCharsets.UTF_8));
            assertThat(reader.readLine()).isEqualTo("a1 OK SELECT completed");
        }
    }

    @Test
    void shouldForwardInboundProxyInfoWhenEnabled() throws Exception {
        backend = new StubBackendServer("* OK backend ready")
            .reply(LOGIN_PREFIX, ImapBackendDialog.PROXY_TAG + " OK LOGIN completed");
        int backendPort = backend.start();
        int clientFacingPort = startClientFacingServer();

        ProxyInformation inboundProxyInfo = new ProxyInformation(
            new InetSocketAddress("10.0.0.9", 54321),
            new InetSocketAddress("10.0.0.1", 143));

        try (Socket clientSocket = new Socket("127.0.0.1", clientFacingPort)) {
            Channel clientChannel = acceptedClientChannel.get();

            Optional<Channel> backendChannel = relay.connectAndAuthenticate(clientChannel,
                new BackendRelay.RelayRequest(new Backend("new", Host.from("127.0.0.1", backendPort), false, false, true, Optional.empty()),
                    () -> new ImapBackendDialog("bob@domain.tld", "secret"),
                    Optional.empty(), Duration.ofSeconds(10), Optional.of(inboundProxyInfo)));

            assertThat(backendChannel).isPresent();
            await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(backend.receivedLines())
                    .contains("PROXY TCP4 10.0.0.9 10.0.0.1 54321 143"));
        }
    }

    @Test
    void shouldFailWhenForwardProxyInfoButNoInboundInfo() throws Exception {
        backend = new StubBackendServer("* OK backend ready");
        int backendPort = backend.start();
        int clientFacingPort = startClientFacingServer();

        try (Socket clientSocket = new Socket("127.0.0.1", clientFacingPort)) {
            Channel clientChannel = acceptedClientChannel.get();
            Backend forwardingBackend = new Backend("new", Host.from("127.0.0.1", backendPort), false, false, true, Optional.empty());

            assertThatThrownBy(() -> relay.connectAndAuthenticate(clientChannel,
                    new BackendRelay.RelayRequest(forwardingBackend,
                        () -> new ImapBackendDialog("bob@domain.tld", "secret"),
                        Optional.empty(), Duration.ofSeconds(10), Optional.empty())))
                .isInstanceOf(MissingProxyInformationException.class);
        }
    }

    @Test
    void shouldRejectTlsBackendWhenCertificateDoesNotMatchConfiguredHost() throws Exception {
        tlsFixture = new BackendTlsTestFixture();
        backend = tlsFixture.server("* OK backend ready")
            .reply(LOGIN_PREFIX, ImapBackendDialog.PROXY_TAG + " OK LOGIN completed");
        int backendPort = backend.start();
        int clientFacingPort = startClientFacingServer();

        try (Socket clientSocket = new Socket("127.0.0.1", clientFacingPort)) {
            Channel clientChannel = acceptedClientChannel.get();
            Backend mismatchingBackend = new Backend("new", Host.from("127.0.0.1", backendPort),
                true, false, false, Optional.empty());

            Optional<Channel> backendChannel = relay.connectAndAuthenticate(clientChannel,
                new BackendRelay.RelayRequest(mismatchingBackend,
                    () -> new ImapBackendDialog("bob@domain.tld", "secret"),
                    Optional.of(tlsFixture.clientContext()), Duration.ofSeconds(10), Optional.empty()));

            assertThat(backendChannel).isEmpty();
            assertThat(backend.receivedLines()).isEmpty();
        }
    }

    @Test
    void shouldNotBufferWhatASlowClientDidNotReadYet() throws Exception {
        int payloadSize = 64 * 1024 * 1024;
        backend = new StubBackendServer("* OK backend ready")
            .reply(LOGIN_PREFIX, ImapBackendDialog.PROXY_TAG + " OK LOGIN completed")
            .replyThenClose("a1 FETCH", "x".repeat(payloadSize));
        Backend target = new Backend("new", Host.from("127.0.0.1", backend.start()), false, false, false, Optional.empty());

        try (Socket clientSocket = new Socket("127.0.0.1", startClientFacingServer())) {
            Channel clientChannel = acceptedClientChannel.get();
            relay.takeOverClient(clientChannel, authenticate(clientChannel, target), target);
            clientSocket.getOutputStream().write("a1 FETCH\r\n".getBytes(StandardCharsets.UTF_8));

            await().atMost(Duration.ofSeconds(10)).until(() -> !clientChannel.isWritable());
            await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(clientChannel.bytesBeforeWritable()).isLessThan(1024 * 1024));

            // Nothing is lost once the client reads, the backend closing included
            assertThat(clientSocket.getInputStream().transferTo(OutputStream.nullOutputStream()))
                .isEqualTo(payloadSize + "\r\n".length());
        }
    }

    @Test
    void shouldCloseAClientThatStoppedReading() throws Exception {
        relay = new BackendRelay(new MigrationProxyMetrics(new RecordingMetricFactory()), Duration.ofSeconds(1));
        backend = new StubBackendServer("* OK backend ready")
            .reply(LOGIN_PREFIX, ImapBackendDialog.PROXY_TAG + " OK LOGIN completed")
            .replyThenClose("a1 FETCH", "x".repeat(64 * 1024 * 1024));
        Backend target = new Backend("new", Host.from("127.0.0.1", backend.start()), false, false, false, Optional.empty());

        try (Socket clientSocket = new Socket("127.0.0.1", startClientFacingServer())) {
            Channel clientChannel = acceptedClientChannel.get();
            Channel backendChannel = authenticate(clientChannel, target);
            relay.takeOverClient(clientChannel, backendChannel, target);
            clientSocket.getOutputStream().write("a1 FETCH\r\n".getBytes(StandardCharsets.UTF_8));

            await().atMost(Duration.ofSeconds(10))
                .until(() -> !clientChannel.isOpen() && !backendChannel.isOpen());
        }
    }

    @Test
    void takeOverShouldKeepCountingTheConnectionInTheConnectionLimits() throws Exception {
        backend = new StubBackendServer("* OK backend ready")
            .reply(LOGIN_PREFIX, ImapBackendDialog.PROXY_TAG + " OK LOGIN completed");
        Backend target = new Backend("new", Host.from("127.0.0.1", backend.start()), false, false, false, Optional.empty());

        try (Socket clientSocket = new Socket("127.0.0.1", startClientFacingServer())) {
            Channel clientChannel = acceptedClientChannel.get();
            relay.takeOverClient(clientChannel, authenticate(clientChannel, target), target);

            assertThat(clientChannel.pipeline().names())
                .contains(HandlerConstants.CONNECTION_LIMIT_HANDLER, HandlerConstants.CONNECTION_LIMIT_PER_IP_HANDLER)
                .doesNotContain("framer", "coreHandler");
        }
    }

    private Channel authenticate(Channel clientChannel, Backend target) {
        return relay.connectAndAuthenticate(clientChannel,
                new BackendRelay.RelayRequest(target, () -> new ImapBackendDialog("bob@domain.tld", "secret"),
                    Optional.empty(), Duration.ofSeconds(10), Optional.empty()))
            .orElseThrow();
    }

    private int startClientFacingServer() throws InterruptedException {
        clientFacingServer = new ServerBootstrap()
            .group(clientFacingGroup)
            .channel(NioServerSocketChannel.class)
            .childHandler(new ChannelInitializer<SocketChannel>() {
                @Override
                protected void initChannel(SocketChannel channel) {
                    // Mimic the James protocol pipeline the relay strips on takeover.
                    ConnectionLimitUpstreamHandler.forCount(10)
                        .ifPresent(handler -> channel.pipeline().addLast(HandlerConstants.CONNECTION_LIMIT_HANDLER, handler));
                    ConnectionPerIpLimitUpstreamHandler.forCount(10)
                        .ifPresent(handler -> channel.pipeline().addLast(HandlerConstants.CONNECTION_LIMIT_PER_IP_HANDLER, handler));
                    channel.pipeline().addLast("framer", new LineBasedFrameDecoder(65536, false, false));
                    channel.pipeline().addLast("coreHandler", new ChannelInboundHandlerAdapter());
                    acceptedClientChannel.complete(channel);
                }
            })
            .bind(new InetSocketAddress("127.0.0.1", 0))
            .sync()
            .channel();
        return ((InetSocketAddress) clientFacingServer.localAddress()).getPort();
    }
}
