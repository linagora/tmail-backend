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

import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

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
import org.testcontainers.images.builder.Transferable;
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

    private static GenericContainer<?> linagoraRspamd(Network network, String redisServers) {
        return new GenericContainer<>(new ImageFromDockerfile("linagora/rspamd-tmail-plugin-test", false)
                .withFileFromPath(".", Paths.get("docker")))
            .withNetwork(network)
            .withExposedPorts(11334)
            .withEnv("RSPAMD_REDIS_SERVERS", redisServers)
            .withEnv("RSPAMD_PASSWORD", PASSWORD)
            .withCopyFileToContainer(MountableFile.forClasspathResource("rspamd-config/redis.conf"), "/etc/rspamd/local.d/redis.conf")
            .withCopyFileToContainer(MountableFile.forClasspathResource("rspamd-config/worker-controller.inc"), "/etc/rspamd/local.d/worker-controller.inc")
            .withCopyFileToContainer(MountableFile.forClasspathResource("rspamd-config/tmail.conf"), "/etc/rspamd/local.d/tmail.conf")
            .waitingFor(Wait.forHttp("/ping").forPort(11334).withStartupTimeout(Duration.ofMinutes(2)));
    }

    private static URL urlOf(GenericContainer<?> rspamd) {
        try {
            return new URL("http://" + rspamd.getHost() + ":" + rspamd.getMappedPort(11334));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // Each message differs, as Rspamd learns a message once
    private static final AtomicInteger LEARNT = new AtomicInteger();

    private static Mono<ByteBuffer> message(String kind) {
        int learnt = LEARNT.incrementAndGet();
        return Mono.just(ByteBuffer.wrap(("From: sender" + learnt + "@other.tld\r\n"
            + "To: bob@domain.tld\r\n"
            + "Subject: " + kind + " message number " + learnt + "\r\n"
            + "Message-ID: <" + kind + learnt + "@other.tld>\r\n"
            + "\r\n"
            + "This " + kind + " message number " + learnt + " holds enough words for the Bayes classifier "
            + "to find tokens in it, about meetings, invoices, offers, watches and various topics " + learnt + ".\r\n")
            .getBytes(StandardCharsets.UTF_8)));
    }

    private static void learn(RspamdHttpClient rspamdHttpClient, Username username, int spams, int hams) {
        for (int i = 0; i < spams; i++) {
            rspamdHttpClient.reportAsSpam(message("spam"), RspamdHttpClient.Options.forUser(username)).block();
        }
        for (int i = 0; i < hams; i++) {
            rspamdHttpClient.reportAsHam(message("ham"), RspamdHttpClient.Options.forUser(username)).block();
        }
    }

    @Nested
    class WithTheLinagoraRspamdImage {
        static Network network;
        static GenericContainer<?> redis;
        static GenericContainer<?> rspamd;
        static RspamdHttpClient rspamdHttpClient;

        WebAdminServer webAdminServer;

        @BeforeAll
        static void startRspamd() {
            network = Network.newNetwork();
            redis = new GenericContainer<>(DockerImageName.parse("redis").withTag("7.4"))
                .withNetwork(network)
                .withNetworkAliases("redis");
            redis.start();
            rspamd = linagoraRspamd(network, "redis:6379")
                .withCopyFileToContainer(MountableFile.forClasspathResource("rspamd-config/statistic.conf"), "/etc/rspamd/local.d/statistic.conf");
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
            return urlOf(rspamd);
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
            RspamdUserRoutesTest.learn(rspamdHttpClient, username, spams, hams);
        }

        private int postToPlugin(String endpoint, String... params) throws Exception {
            StringBuilder query = new StringBuilder();
            for (int i = 0; i < params.length; i += 2) {
                query.append(i == 0 ? "?" : "&").append(params[i]).append("=")
                    .append(URLEncoder.encode(params[i + 1], StandardCharsets.UTF_8));
            }
            HttpURLConnection connection = (HttpURLConnection) new URL(rspamdUrl() + endpoint + query).openConnection();
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Password", PASSWORD);
            return connection.getResponseCode();
        }

        private String redisCli(String... command) throws Exception {
            String[] full = new String[command.length + 1];
            full[0] = "redis-cli";
            System.arraycopy(command, 0, full, 1, command.length);
            return redis.execInContainer(full).getStdout().trim();
        }

        @Test
        void deletionShouldIgnoreAPendingKeyOutOfTheUser() throws Exception {
            // RSeve@domain.tld is as long as RSbob@domain.tld: its token looks like one of bob after the prefix
            redisCli("HSET", "RSeve@domain.tld_123", "S", "1");

            assertThat(postToPlugin(RspamdPluginClient.BAYES_DELETE_ENDPOINT,
                "user", BOB.asString(), "cursor", "0", "pending", "RSeve@domain.tld_123")).isEqualTo(200);

            assertThat(redisKeys("RSeve@domain.tld_123")).containsExactly("RSeve@domain.tld_123");
        }

        @Test
        void continuationShouldBeRefusedOnAnotherRedisServer() throws Exception {
            learn(BOB, 1, 0);

            assertThat(postToPlugin(RspamdPluginClient.BAYES_DELETE_ENDPOINT,
                "user", BOB.asString(), "cursor", "5", "pending", "", "server", "elsewhere:6379")).isEqualTo(503);

            assertLearnt(BOB, 1, 0);
        }

        @Test
        void usernameChangeStepShouldKeepTheExpiryOfAMovedToken() throws Exception {
            redisCli("HSET", "RSbob@domain.tld_123", "S", "2");
            redisCli("PEXPIRE", "RSbob@domain.tld_123", "3600000");

            Mono.from(new RspamdBayesUsernameChangeTaskStep(pluginClient(rspamdUrl())).changeUsername(BOB, ALICE)).block();

            assertThat(Long.parseLong(redisCli("PTTL", "RSalice@domain.tld_123"))).isPositive();
        }

        @Test
        void usernameChangeStepShouldKeepTheExpiryOfTheTokenMergedInto() throws Exception {
            redisCli("HSET", "RSbob@domain.tld_123", "S", "2");
            redisCli("PEXPIRE", "RSbob@domain.tld_123", "3600000");
            redisCli("HSET", "RSalice@domain.tld_123", "S", "1");

            Mono.from(new RspamdBayesUsernameChangeTaskStep(pluginClient(rspamdUrl())).changeUsername(BOB, ALICE)).block();

            assertThat(redisCli("HGET", "RSalice@domain.tld_123", "S")).isEqualTo("3");
            assertThat(redisCli("PTTL", "RSalice@domain.tld_123")).isEqualTo("-1");
        }

        // store_tokens: more members than a slice processes (max_keys = 5)
        private void storeTokens(String stats, int count) throws Exception {
            for (int i = 0; i < count; i++) {
                redisCli("ZADD", stats + "_z", "2", stats + "_" + (1000 + i));
            }
        }

        @Test
        void deletionStepShouldDeleteTheStoredTokens() throws Exception {
            storeTokens("RSbob@domain.tld", 12);

            Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block();

            assertThat(redisKeys("RSbob@domain.tld*")).isEmpty();
        }

        @Test
        void usernameChangeStepShouldMergeTheStoredTokens() throws Exception {
            storeTokens("RSbob@domain.tld", 12);
            redisCli("ZADD", "RSalice@domain.tld_z", "1", "RSalice@domain.tld_1000");

            Mono.from(new RspamdBayesUsernameChangeTaskStep(pluginClient(rspamdUrl())).changeUsername(BOB, ALICE)).block();

            assertThat(redisKeys("RSbob@domain.tld*")).isEmpty();
            assertThat(redisCli("ZCARD", "RSalice@domain.tld_z")).isEqualTo("12");
            assertThat(redisCli("ZSCORE", "RSalice@domain.tld_z", "RSalice@domain.tld_1000")).isEqualTo("3");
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
        record Answer(int status, String body) {
        }

        HttpServer rspamd;
        WebAdminServer webAdminServer;
        List<String> queries = new CopyOnWriteArrayList<>();

        void startRspamdAnswering(int status, String body) throws Exception {
            startRspamdAnswering(new Answer(status, body));
        }

        // The answers in turn, the last one repeated
        void startRspamdAnswering(Answer... answers) throws Exception {
            AtomicInteger calls = new AtomicInteger();
            rspamd = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            rspamd.createContext("/", exchange -> {
                queries.add(exchange.getRequestURI().getRawQuery());
                Answer answer = answers[Math.min(calls.getAndIncrement(), answers.length - 1)];
                byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(answer.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            rspamd.start();
            webAdminServer = startWebAdmin(rspamdUrl());
        }

        URL rspamdUrl() throws Exception {
            return new URL("http://127.0.0.1:" + rspamd.getAddress().getPort());
        }

        @Test
        void deletionStepShouldFailWhenRspamdRefusesAContinuation() throws Exception {
            startRspamdAnswering(new Answer(200, "{\"cursor\":\"5\",\"deleted\":1,\"pending\":\"\"}"),
                new Answer(409, "{\"error\":\"per user Bayes is disabled\"}"));

            assertThatThrownBy(() -> Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block())
                .isInstanceOf(RspamdPluginClient.IncompleteBayesOperationException.class);
        }

        @Test
        void renameStepShouldFailWhenRspamdRefusesAContinuation() throws Exception {
            startRspamdAnswering(new Answer(200, "{\"cursor\":\"5\",\"moved\":1,\"pending\":\"\"}"),
                new Answer(404, "{\"error\":\"No command associated\"}"));

            assertThatThrownBy(() -> Mono.from(new RspamdBayesUsernameChangeTaskStep(pluginClient(rspamdUrl())).changeUsername(BOB, ALICE)).block())
                .isInstanceOf(RspamdPluginClient.IncompleteBayesOperationException.class);
        }

        @Test
        void continuationShouldGoBackToTheRedisServerOfTheCursor() throws Exception {
            startRspamdAnswering(new Answer(200, "{\"cursor\":\"5\",\"deleted\":0,\"pending\":\"\",\"server\":\"redis:6379\"}"),
                new Answer(200, "{\"cursor\":\"0\",\"deleted\":0,\"pending\":\"\"}"));

            Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block();

            assertThat(queries).hasSize(2);
            assertThat(queries.get(1)).contains("server=redis%3A6379");
        }

        @Test
        void stepsShouldFailWhenRspamdAnswersNoCursor() throws Exception {
            startRspamdAnswering(200, "{}");

            assertThatThrownBy(() -> Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block())
                .isInstanceOf(IllegalStateException.class);
        }

        @Test
        void stepsShouldFailWhenAContinuationHasNoPendingKey() throws Exception {
            startRspamdAnswering(200, "{\"cursor\":\"5\",\"deleted\":0}");

            assertThatThrownBy(() -> Mono.from(new RspamdBayesDeletionTaskStep(pluginClient(rspamdUrl())).deleteUserData(BOB)).block())
                .isInstanceOf(IllegalStateException.class);
        }

        @Test
        void statisticsShouldFailWithoutLearnCounts() throws Exception {
            startRspamdAnswering(200, "{}");

            assertThatThrownBy(() -> pluginClient(rspamdUrl()).bayes(BOB).block())
                .isInstanceOf(IllegalStateException.class);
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
        void stepsShouldFailWhenThePasswordCannotChangeTheBayes() throws Exception {
            // The Bayes of the user may exist, maybe half changed by an earlier run: a retry must not skip it
            startRspamdAnswering(403, "{\"error\":\"Unauthorized\"}");
            RspamdPluginClient client = pluginClient(new URL("http://127.0.0.1:" + rspamd.getAddress().getPort()));

            assertThatThrownBy(() -> Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block())
                .isInstanceOf(RspamdPluginClient.EnablePasswordRequiredException.class);
            assertThatThrownBy(() -> Mono.from(new RspamdBayesUsernameChangeTaskStep(client).changeUsername(BOB, ALICE)).block())
                .isInstanceOf(RspamdPluginClient.EnablePasswordRequiredException.class);
        }

        @Test
        void renameStepShouldFailWhenTheUsersAreOnDifferentShards() throws Exception {
            startRspamdAnswering(501, "{\"error\":\"the per user Bayes is sharded\"}");
            RspamdPluginClient client = pluginClient(new URL("http://127.0.0.1:" + rspamd.getAddress().getPort()));

            assertThatThrownBy(() -> Mono.from(new RspamdBayesUsernameChangeTaskStep(client).changeUsername(BOB, ALICE)).block())
                .isInstanceOf(RspamdPluginClient.ShardedRenameException.class);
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

    // A Rspamd per classifier setup: each test starts its own
    @Nested
    class WithOtherClassifierSetups {
        static Network network;
        static GenericContainer<?> redis;

        GenericContainer<?> rspamd;

        @BeforeAll
        static void startRedis() {
            network = Network.newNetwork();
            redis = new GenericContainer<>(DockerImageName.parse("redis").withTag("7.4"))
                .withNetwork(network)
                .withNetworkAliases("redis");
            redis.start();
        }

        @AfterAll
        static void stopRedis() {
            redis.stop();
            network.close();
        }

        @AfterEach
        void tearDown() throws Exception {
            if (rspamd != null) {
                rspamd.stop();
            }
            redis.execInContainer("redis-cli", "FLUSHALL");
        }

        private RspamdPluginClient startRspamd(String globalRedisServers, String perUser, String classifierOptions, String statfileOptions) {
            String statistic = "classifier \"bayes\" {\n"
                + "  tokenizer { name = \"osb\"; }\n"
                + "  new_schema = true;\n"
                + "  per_user = " + perUser + ";\n"
                + "  min_tokens = 11;\n"
                + "  backend = \"redis\";\n"
                + "  min_learns = 2;\n"
                + classifierOptions + "\n"
                + "  statfile { symbol = \"BAYES_HAM\"; spam = false; " + statfileOptions.replace("%class", "ham") + " }\n"
                + "  statfile { symbol = \"BAYES_SPAM\"; spam = true; " + statfileOptions.replace("%class", "spam") + " }\n"
                + "  learn_condition = 'return require(\"lua_bayes_learn\").can_learn';\n"
                + "}\n";
            rspamd = linagoraRspamd(network, globalRedisServers)
                .withCopyToContainer(Transferable.of(statistic), "/etc/rspamd/local.d/statistic.conf");
            rspamd.start();
            return pluginClient(urlOf(rspamd));
        }

        private RspamdHttpClient learner() {
            return new RspamdHttpClient(new RspamdClientConfiguration(urlOf(rspamd), PASSWORD, Optional.empty(), true));
        }

        @Test
        void shouldReadTheRedisServersOfTheClassifierAndDropTheModifierOfAVariable() {
            // The global Redis is not the one of the Bayes; %rd expands to the recipient alone
            RspamdPluginClient client = startRspamd("nowhere:6379", "true", "servers = \"redis:6379\"; prefix = \"%s%rd\";", "");
            learn(learner(), BOB, 2, 1);

            assertThat(client.bayes(BOB).block())
                .isEqualTo(new BayesStatistics(2, 1, Optional.of(2)));
        }

        @Test
        void shouldFollowStatfilesSharingTheirRedisServers() {
            RspamdPluginClient client = startRspamd("redis:6379", "true", "", "servers = \"redis:6379\";");
            learn(learner(), BOB, 2, 1);

            assertThat(client.bayes(BOB).block())
                .isEqualTo(new BayesStatistics(2, 1, Optional.of(2)));
        }

        @Test
        void stepsShouldFailWhenPerUserIsAScript() {
            RspamdPluginClient client = startRspamd("redis:6379", "'return function(task) return \"someone\" end'", "", "");

            assertThatThrownBy(() -> client.bayes(BOB).block())
                .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block())
                .isInstanceOf(IllegalStateException.class);
        }

        @Test
        void stepsShouldFailWhenThePrefixHoldsTheLabelsOfTheStatfiles() {
            RspamdPluginClient client = startRspamd("redis:6379", "true", "", "label = \"%class\";");

            assertThatThrownBy(() -> Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block())
                .isInstanceOf(IllegalStateException.class);
        }

        private GenericContainer<?> secondRedis() {
            GenericContainer<?> secondRedis = new GenericContainer<>(DockerImageName.parse("redis").withTag("7.4"))
                .withNetwork(network)
                .withNetworkAliases("redis2");
            secondRedis.start();
            return secondRedis;
        }

        private static List<String> bayesKeysOfBob(GenericContainer<?> redisServer) throws Exception {
            return Arrays.stream(redisServer.execInContainer("redis-cli", "--scan", "--pattern", "RSbob@domain.tld*").getStdout().split("\n"))
                .map(String::trim)
                .filter(key -> !key.isEmpty())
                .toList();
        }

        @Test
        void deletionStepShouldDeleteTheBayesOfTheUserOnEveryRedisServer() throws Exception {
            GenericContainer<?> secondRedis = secondRedis();
            try {
                RspamdPluginClient client = startRspamd("redis:6379,redis2:6379", "true", "", "");
                learn(learner(), BOB, 2, 1);
                // During an outage of its Redis server, Rspamd learns for the user on another one
                for (GenericContainer<?> redisServer : List.of(redis, secondRedis)) {
                    redisServer.execInContainer("redis-cli", "HINCRBY", "RSbob@domain.tld", "learns_spam", "1");
                    redisServer.execInContainer("redis-cli", "HSET", "RSbob@domain.tld_42", "S", "1");
                }

                Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block();

                assertThat(bayesKeysOfBob(redis)).isEmpty();
                assertThat(bayesKeysOfBob(secondRedis)).isEmpty();
            } finally {
                secondRedis.stop();
            }
        }

        @Test
        void deletionStepShouldFailWhenARedisServerOfTheBayesIsUnreachable() throws Exception {
            GenericContainer<?> secondRedis = secondRedis();
            RspamdPluginClient client;
            try {
                client = startRspamd("redis:6379,redis2:6379", "true", "", "");
                learn(learner(), BOB, 2, 1);
            } finally {
                secondRedis.stop();
            }

            assertThatThrownBy(() -> Mono.from(new RspamdBayesDeletionTaskStep(client).deleteUserData(BOB)).block())
                .isInstanceOf(IllegalStateException.class);
        }
    }
}
