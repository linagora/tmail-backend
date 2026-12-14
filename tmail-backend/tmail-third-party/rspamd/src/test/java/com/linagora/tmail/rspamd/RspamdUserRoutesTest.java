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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.util.Arrays;
import java.util.List;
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

    private static RspamdPluginClient pluginClient(URL rspamdUrl) {
        return new RspamdPluginClient(new RspamdClientConfiguration(rspamdUrl, PASSWORD, Optional.empty(), true));
    }

    private static WebAdminServer startWebAdmin(URL rspamdUrl) throws Exception {
        DomainList domainList = mock(DomainList.class);
        when(domainList.containsDomain(any())).thenReturn(true);
        MemoryUsersRepository usersRepository = MemoryUsersRepository.withVirtualHosting(domainList);
        usersRepository.addUser(BOB, "password");
        usersRepository.addUser(ALICE, "password");

        RspamdPluginClient client = pluginClient(rspamdUrl);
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
                .withCopyFileToContainer(MountableFile.forClasspathResource("rspamd-config/tmail.conf"), "/etc/rspamd/local.d/tmail.conf")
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

        private void learn(Username username, int spams, int hams) {
            for (int i = 0; i < spams; i++) {
                rspamdHttpClient.reportAsSpam(message("spam"), RspamdHttpClient.Options.forUser(username)).block();
            }
            for (int i = 0; i < hams; i++) {
                rspamdHttpClient.reportAsHam(message("ham"), RspamdHttpClient.Options.forUser(username)).block();
            }
        }

        private List<String> redisKeys(String pattern) throws Exception {
            return Arrays.stream(redis.execInContainer("redis-cli", "--scan", "--pattern", pattern).getStdout().split("\n"))
                .filter(key -> !key.isBlank())
                .toList();
        }

        private void assertLearnt(Username username, int spams, int hams) {
            given()
                .get(username.asString())
            .then()
                .statusCode(HttpStatus.OK_200)
                .body("bayes.learnedSpam", is(spams))
                .body("bayes.learnedHam", is(hams));
        }

        @Test
        void deletionStepShouldDeleteTheStatisticsAndTheTokensOfTheUser() throws Exception {
            learn(BOB, 2, 1);

            Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block();

            assertLearnt(BOB, 0, 0);
            assertThat(redisKeys("RSbob@domain.tld*")).isEmpty();
            assertThat(redis.execInContainer("redis-cli", "SMEMBERS", "BAYES_SPAM_keys").getStdout())
                .doesNotContain("RSbob@domain.tld");
        }

        @Test
        void deletionStepShouldKeepTheBayesOfOtherUsers() throws Exception {
            learn(BOB, 2, 1);
            learn(ALICE, 1, 1);
            List<String> aliceKeys = redisKeys("RSalice@domain.tld*");

            Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block();

            assertLearnt(ALICE, 1, 1);
            assertThat(redisKeys("RSalice@domain.tld*")).containsExactlyInAnyOrderElementsOf(aliceKeys);
        }

        @Test
        void deletionStepShouldKeepTheBayesOfAUserWhoseNameExtendsTheOne() throws Exception {
            learn(BOB, 1, 0);
            // Users named bob@domain.tld_42 and bob@domain.tld_smith, and a token of the first
            redis.execInContainer("redis-cli", "HSET", "RSbob@domain.tld_42", "version", "2", "learns_spam", "1");
            redis.execInContainer("redis-cli", "SADD", "BAYES_SPAM_keys", "RSbob@domain.tld_42");
            redis.execInContainer("redis-cli", "HSET", "RSbob@domain.tld_42_123", "S", "1");
            redis.execInContainer("redis-cli", "HSET", "RSbob@domain.tld_smith", "version", "2", "learns_spam", "1");

            Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block();

            assertThat(redisKeys("RSbob@domain.tld*"))
                .containsExactlyInAnyOrder("RSbob@domain.tld_42", "RSbob@domain.tld_42_123", "RSbob@domain.tld_smith");
        }

        @Test
        void deletionStepShouldSucceedWhenNothingWasLearnt() {
            assertThatCode(() -> Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block())
                .doesNotThrowAnyException();
        }

        @Test
        void usernameChangeStepShouldMoveTheBayesToTheNewName() throws Exception {
            learn(BOB, 2, 1);
            int bobTokens = redisKeys("RSbob@domain.tld_*").size();

            Mono.from(new RspamdBayesUsernameChangeTaskStep(pluginClient(rspamdUrl())).changeUsername(BOB, ALICE)).block();

            assertLearnt(BOB, 0, 0);
            assertLearnt(ALICE, 2, 1);
            assertThat(redisKeys("RSbob@domain.tld*")).isEmpty();
            assertThat(redisKeys("RSalice@domain.tld_*")).hasSize(bobTokens);
        }

        @Test
        void usernameChangeStepShouldMergeIntoWhatTheNewNameLearnt() {
            learn(BOB, 2, 1);
            learn(ALICE, 1, 2);

            Mono.from(new RspamdBayesUsernameChangeTaskStep(pluginClient(rspamdUrl())).changeUsername(BOB, ALICE)).block();

            assertLearnt(ALICE, 3, 3);
        }

        @Test
        void usernameChangeStepShouldAddDecimalCounts() throws Exception {
            redis.execInContainer("redis-cli", "HSET", "RSbob@domain.tld_123", "S", "2", "H", "1");
            redis.execInContainer("redis-cli", "HSET", "RSalice@domain.tld_123", "S", "1.5");

            Mono.from(new RspamdBayesUsernameChangeTaskStep(pluginClient(rspamdUrl())).changeUsername(BOB, ALICE)).block();

            assertThat(redis.execInContainer("redis-cli", "HGET", "RSalice@domain.tld_123", "S").getStdout().trim()).isEqualTo("3.5");
            assertThat(redis.execInContainer("redis-cli", "HGET", "RSalice@domain.tld_123", "H").getStdout().trim()).isEqualTo("1");
            assertThat(redisKeys("RSbob@domain.tld*")).isEmpty();
        }

        @Test
        void usernameChangeStepShouldBeIdempotent() {
            learn(BOB, 2, 1);
            RspamdBayesUsernameChangeTaskStep step = new RspamdBayesUsernameChangeTaskStep(pluginClient(rspamdUrl()));

            Mono.from(step.changeUsername(BOB, ALICE)).block();
            Mono.from(step.changeUsername(BOB, ALICE)).block();

            assertLearnt(ALICE, 2, 1);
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
        void stepsShouldBeSkippedWhenThePluginIsMissing() throws Exception {
            startRspamdAnswering(404, "{\"error\":\"No command associated\"}");
            RspamdPluginClient client = pluginClient(new URL("http://127.0.0.1:" + rspamd.getAddress().getPort()));

            assertThatCode(() -> Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block())
                .doesNotThrowAnyException();
            assertThatCode(() -> Mono.from(new RspamdBayesUsernameChangeTaskStep(client).changeUsername(BOB, ALICE)).block())
                .doesNotThrowAnyException();
        }

        @Test
        void stepsShouldBeSkippedWhenPerUserBayesIsDisabled() throws Exception {
            startRspamdAnswering(409, "{\"error\":\"per user Bayes is disabled\"}");
            RspamdPluginClient client = pluginClient(new URL("http://127.0.0.1:" + rspamd.getAddress().getPort()));

            assertThatCode(() -> Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block())
                .doesNotThrowAnyException();
            assertThatCode(() -> Mono.from(new RspamdBayesUsernameChangeTaskStep(client).changeUsername(BOB, ALICE)).block())
                .doesNotThrowAnyException();
        }

        @Test
        void stepsShouldBeSkippedWhenThePasswordCannotChangeTheBayes() throws Exception {
            startRspamdAnswering(403, "{\"error\":\"Unauthorized\"}");
            RspamdPluginClient client = pluginClient(new URL("http://127.0.0.1:" + rspamd.getAddress().getPort()));

            assertThatCode(() -> Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block())
                .doesNotThrowAnyException();
            assertThatCode(() -> Mono.from(new RspamdBayesUsernameChangeTaskStep(client).changeUsername(BOB, ALICE)).block())
                .doesNotThrowAnyException();
        }

        @Test
        void renameStepShouldBeSkippedWhenTheUsersAreOnDifferentShards() throws Exception {
            startRspamdAnswering(501, "{\"error\":\"the per user Bayes is sharded\"}");
            RspamdPluginClient client = pluginClient(new URL("http://127.0.0.1:" + rspamd.getAddress().getPort()));

            assertThatCode(() -> Mono.from(new RspamdBayesUsernameChangeTaskStep(client).changeUsername(BOB, ALICE)).block())
                .doesNotThrowAnyException();
        }

        @Test
        void stepsShouldFailWhenRedisIsUnreachable() throws Exception {
            startRspamdAnswering(503, "{\"error\":\"cannot reach Redis\"}");
            RspamdPluginClient client = pluginClient(new URL("http://127.0.0.1:" + rspamd.getAddress().getPort()));

            assertThatThrownBy(() -> Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block())
                .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> Mono.from(new RspamdBayesUsernameChangeTaskStep(client).changeUsername(BOB, ALICE)).block())
                .isInstanceOf(IllegalStateException.class);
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
