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
 *******************************************************************/

package com.linagora.tmail.rspamd;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Optional;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.rspamd.client.RspamdClientConfiguration;
import org.apache.james.rspamd.client.RspamdHttpClient;
import org.apache.james.user.memory.MemoryUsersRepository;
import org.apache.james.webadmin.WebAdminServer;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import com.sun.net.httpserver.HttpServer;

import io.restassured.RestAssured;
import reactor.core.publisher.Mono;

class RspamdUserRoutesTest {
    private static final String PASSWORD = "admin";
    private static final Domain DOMAIN = Domain.of("domain.tld");
    private static final Username BOB = Username.fromLocalPartWithDomain("bob", DOMAIN);
    private static final Username ALICE = Username.fromLocalPartWithDomain("alice", DOMAIN);

    private static WebAdminServer startWebAdmin(URL rspamdUrl) throws Exception {
        DomainList domainList = mock(DomainList.class);
        when(domainList.containsDomain(any())).thenReturn(true);
        MemoryUsersRepository usersRepository = MemoryUsersRepository.withVirtualHosting(domainList);
        usersRepository.addUser(BOB, "password");
        usersRepository.addUser(ALICE, "password");

        RspamdPluginClient client = new RspamdPluginClient(new RspamdClientConfiguration(rspamdUrl, PASSWORD, Optional.empty(), true));
        WebAdminServer webAdminServer = WebAdminUtils.createWebAdminServer(new RspamdUserRoutes(client, usersRepository, new JsonTransformer()))
            .start();
        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(webAdminServer)
            .setBasePath(RspamdUserRoutes.BASE_PATH)
            .build();
        return webAdminServer;
    }

    @Nested
    class WithTheLinagoraRspamdImage {
        static Network network;
        static GenericContainer<?> redis;
        static GenericContainer<?> rspamd;
        static RspamdHttpClient rspamdHttpClient;
        static int learnt;

        WebAdminServer webAdminServer;

        @BeforeAll
        static void startRspamd() {
            network = Network.newNetwork();
            redis = new GenericContainer<>(DockerImageName.parse("redis").withTag("7.4"))
                .withNetwork(network)
                .withNetworkAliases("redis");
            redis.start();
            rspamd = new GenericContainer<>(new ImageFromDockerfile("linagora/rspamd-tmail-plugin-test", false)
                    .withFileFromPath(".", Paths.get("docker")))
                .withNetwork(network)
                .withExposedPorts(11334)
                .withEnv("RSPAMD_REDIS_SERVERS", "redis:6379")
                .withEnv("RSPAMD_PASSWORD", PASSWORD)
                .withCopyFileToContainer(MountableFile.forClasspathResource("rspamd-config/statistic.conf"), "/etc/rspamd/local.d/statistic.conf")
                .withCopyFileToContainer(MountableFile.forClasspathResource("rspamd-config/redis.conf"), "/etc/rspamd/local.d/redis.conf")
                .withCopyFileToContainer(MountableFile.forClasspathResource("rspamd-config/worker-controller.inc"), "/etc/rspamd/local.d/worker-controller.inc")
                .waitingFor(Wait.forHttp("/ping").forPort(11334).withStartupTimeout(Duration.ofMinutes(2)));
            rspamd.start();
            rspamdHttpClient = new RspamdHttpClient(new RspamdClientConfiguration(rspamdUrl(), PASSWORD, Optional.empty(), true));
        }

        @AfterAll
        static void stopRspamd() {
            rspamd.stop();
            redis.stop();
            network.close();
        }

        static URL rspamdUrl() {
            try {
                return new URL("http://" + rspamd.getHost() + ":" + rspamd.getMappedPort(11334));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @BeforeEach
        void setUp() throws Exception {
            webAdminServer = startWebAdmin(rspamdUrl());
            redis.execInContainer("redis-cli", "FLUSHALL");
        }

        @AfterEach
        void tearDown() {
            webAdminServer.destroy();
        }

        // Each message differs, as Rspamd learns a message once
        private Mono<ByteBuffer> message(String kind) {
            learnt++;
            return Mono.just(ByteBuffer.wrap(("From: sender" + learnt + "@other.tld\r\n"
                + "To: bob@domain.tld\r\n"
                + "Subject: " + kind + " message number " + learnt + "\r\n"
                + "Message-ID: <" + kind + learnt + "@other.tld>\r\n"
                + "\r\n"
                + "This " + kind + " message number " + learnt + " holds enough words for the Bayes classifier "
                + "to find tokens in it, about meetings, invoices, offers, watches and various topics " + learnt + ".\r\n")
                .getBytes(StandardCharsets.UTF_8)));
        }

        @Test
        void shouldReturnNothingLearntByDefault() {
            given()
                .get(BOB.asString())
            .then()
                .statusCode(HttpStatus.OK_200)
                .body("user", is(BOB.asString()))
                .body("bayes.learnedSpam", is(0))
                .body("bayes.learnedHam", is(0))
                .body("bayes.minLearns", is(2))
                .body("bayes.active", is(false));
        }

        @Test
        void shouldReturnTheMessagesLearntForTheUser() {
            rspamdHttpClient.reportAsSpam(message("spam"), RspamdHttpClient.Options.forUser(BOB)).block();
            rspamdHttpClient.reportAsSpam(message("spam"), RspamdHttpClient.Options.forUser(BOB)).block();
            rspamdHttpClient.reportAsSpam(message("spam"), RspamdHttpClient.Options.forUser(BOB)).block();
            rspamdHttpClient.reportAsHam(message("ham"), RspamdHttpClient.Options.forUser(BOB)).block();

            given()
                .get(BOB.asString())
            .then()
                .statusCode(HttpStatus.OK_200)
                .body("bayes.learnedSpam", is(3))
                .body("bayes.learnedHam", is(1))
                .body("bayes.active", is(false));
        }

        @Test
        void shouldBeActiveOnceBothCountsReachMinLearns() {
            rspamdHttpClient.reportAsSpam(message("spam"), RspamdHttpClient.Options.forUser(BOB)).block();
            rspamdHttpClient.reportAsSpam(message("spam"), RspamdHttpClient.Options.forUser(BOB)).block();
            rspamdHttpClient.reportAsHam(message("ham"), RspamdHttpClient.Options.forUser(BOB)).block();
            rspamdHttpClient.reportAsHam(message("ham"), RspamdHttpClient.Options.forUser(BOB)).block();

            given()
                .get(BOB.asString())
            .then()
                .statusCode(HttpStatus.OK_200)
                .body("bayes.learnedSpam", is(2))
                .body("bayes.learnedHam", is(2))
                .body("bayes.active", is(true));
        }

        @Test
        void shouldNotCountTheMessagesLearntForAnotherUser() {
            rspamdHttpClient.reportAsSpam(message("spam"), RspamdHttpClient.Options.forUser(BOB)).block();

            given()
                .get(ALICE.asString())
            .then()
                .statusCode(HttpStatus.OK_200)
                .body("bayes.learnedSpam", is(0))
                .body("bayes.learnedHam", is(0));
        }

        @Test
        void shouldReturnNotFoundForAnUnknownUser() {
            given()
                .get("unknown@domain.tld")
            .then()
                .statusCode(HttpStatus.NOT_FOUND_404)
                .body("message", is("User 'unknown@domain.tld' does not exist"));
        }
    }

    @Nested
    class WithoutThePlugin {
        HttpServer rspamd;
        WebAdminServer webAdminServer;

        void startRspamdAnswering(int status, String body) throws Exception {
            rspamd = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            rspamd.createContext("/", exchange -> {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            rspamd.start();
            webAdminServer = startWebAdmin(new URL("http://127.0.0.1:" + rspamd.getAddress().getPort()));
        }

        @AfterEach
        void tearDown() {
            webAdminServer.destroy();
            rspamd.stop(0);
        }

        @Test
        void shouldExplainThatThePluginIsMissing() throws Exception {
            startRspamdAnswering(404, "{\"error\":\"No command associated\"}");

            given()
                .get(BOB.asString())
            .then()
                .statusCode(HttpStatus.SERVICE_UNAVAILABLE_503)
                .body("message", is("The tmail plugin of Rspamd is not installed: use the linagora/rspamd image"));
        }

        @Test
        void shouldExplainThatPerUserBayesIsDisabled() throws Exception {
            startRspamdAnswering(409, "{\"error\":\"per user Bayes is disabled\"}");

            given()
                .get(BOB.asString())
            .then()
                .statusCode(HttpStatus.SERVICE_UNAVAILABLE_503)
                .body("message", is("Rspamd does not use per user Bayes: set per_user = true in its Bayes classifier"));
        }
    }
}
