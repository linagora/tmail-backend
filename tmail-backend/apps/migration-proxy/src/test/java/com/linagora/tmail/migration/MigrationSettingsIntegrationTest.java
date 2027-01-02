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

package com.linagora.tmail.migration;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;

import java.io.File;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;

import org.apache.commons.configuration2.BaseConfiguration;
import org.apache.james.GuiceJamesServer;
import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.core.Domain;
import org.apache.james.server.core.configuration.Configuration;
import org.apache.james.utils.WebAdminGuiceProbe;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.mdc.LoggingRequestFilter;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.migration.core.EncryptedPassword;
import com.linagora.tmail.migration.core.RelayPasswordCipher;
import com.linagora.tmail.migration.postgres.PostgresSmtpRelayRepository;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import io.restassured.RestAssured;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

class MigrationSettingsIntegrationTest {
    private static final int PUBLIC_SMTP_PORT = 10025;
    private static final String CUSTOMER_SETTINGS = "/domains/customer.tld/migrationSettings";
    private static final String LEGACY_USER = "legacy@customer.tld";
    private static final String MIGRATED_USER = "migrated@customer.tld";
    private static final String PASSWORD = "clearSecret";
    private static final String KEY_PROPERTY = "migration.smtpRelay.encryptionKey";
    private static final String KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final String SETTINGS = """
        {
          "smtpRelay": {
            "host": "smtp.old.example",
            "port": 587,
            "tls": "starttls",
            "username": "relay",
            "password": "%s"
          }
        }""".formatted(PASSWORD);

    @RegisterExtension
    static PostgresExtension postgresExtension = PostgresExtension.empty();

    @TempDir
    File workingDirectory;

    private GuiceJamesServer proxy;

    @BeforeEach
    void setUp() throws Exception {
        System.setProperty(KEY_PROPERTY, KEY);
        startProxy();
    }

    @AfterEach
    void tearDown() {
        proxy.stop();
        System.clearProperty(KEY_PROPERTY);
        RestAssured.reset();
    }

    @Test
    void publicPortShouldAcceptMailsOfADomainOnceItsRelayIsAdded() throws Exception {
        assertThat(rcptTo(LEGACY_USER)).startsWith("5");

        given().body(SETTINGS).put(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(rcptTo(LEGACY_USER)).startsWith("250 ");
        assertThat(rcptTo("bob@other.tld")).startsWith("5");
    }

    @Test
    void publicPortShouldRefuseMailsOfADomainOnceItsSettingsAreDeleted() throws Exception {
        given().body(SETTINGS).put(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);
        given().put("/migratedUsers/" + MIGRATED_USER).then().statusCode(HttpStatus.NO_CONTENT_204);
        assertThat(rcptTo(MIGRATED_USER)).startsWith("250 ");

        given().delete(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(rcptTo(LEGACY_USER)).startsWith("5");
        assertThat(rcptTo(MIGRATED_USER)).startsWith("5");
    }

    @Test
    void settingsShouldSurviveARestart() throws Exception {
        given().body(SETTINGS).put(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);

        proxy.stop();
        startProxy();

        given()
            .get(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.OK_200)
            .body("smtpRelay.host", equalTo("smtp.old.example"))
            .body("smtpRelay.passwordSet", is(true));
        assertThat(rcptTo(LEGACY_USER)).startsWith("250 ");
    }

    @Test
    void passwordShouldBeStoredEncryptedWithTheConfiguredKey() {
        given().body(SETTINGS).put(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);

        EncryptedPassword stored = new PostgresSmtpRelayRepository(postgresExtension.getExecutorFactory())
            .find(Domain.of("customer.tld")).block()
            .credentials().orElseThrow().password();

        BaseConfiguration configuration = new BaseConfiguration();
        configuration.addProperty("smtpRelay.encryptionKey", KEY);
        assertThat(stored.value()).doesNotContain(PASSWORD);
        assertThat(RelayPasswordCipher.from(configuration).decrypt(stored)).isEqualTo(PASSWORD);
    }

    @Test
    void proxyWithoutEncryptionKeyShouldOnlyAcceptARelayWithoutPassword() throws Exception {
        proxy.stop();
        System.clearProperty(KEY_PROPERTY);
        startProxy();

        given().body(SETTINGS).put(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.BAD_REQUEST_400);
        assertThat(rcptTo(LEGACY_USER)).startsWith("5");

        given().body("""
                {"smtpRelay": {"host": "192.0.2.10", "port": 25, "tls": "none"}}""")
            .put(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);
        assertThat(rcptTo(LEGACY_USER)).startsWith("250 ");
    }

    @Test
    void proxyShouldNotStartWithAMalformedEncryptionKey() {
        proxy.stop();
        System.setProperty(KEY_PROPERTY, "tooShort");

        assertThatThrownBy(this::startProxy)
            .hasStackTraceContaining("smtpRelay.encryptionKey");
    }

    @Test
    void concurrentRequestsOnADomainShouldSucceed() {
        assertThat(concurrently(() -> given().body(SETTINGS).put(CUSTOMER_SETTINGS).statusCode()))
            .containsOnly(HttpStatus.NO_CONTENT_204);
        assertThat(concurrently(() -> given().delete(CUSTOMER_SETTINGS).statusCode()))
            .containsOnly(HttpStatus.NO_CONTENT_204);
    }

    @ParameterizedTest
    @CsvSource({
        "PUT, /domains/customer.tld/migrationSettings, 204",
        "PUT, /domains/customer.tld/migration%53ettings, 404",
        "PUT, /domains/customer.tld/migrationSettings/, 404",
        "PUT, /domains/customer.tld/migrationSetting, 404",
        "PUT, /domain/customer.tld/migrationSettings, 404",
        "POST, /domains/customer.tld/migrationSettings, 404"
    })
    void passwordShouldNotBeLogged(String method, String path, int status) {
        for (String contentType : List.of("application/json", "application/x-www-form-urlencoded")) {
            List<ILoggingEvent> logs = logsOf(() -> given().urlEncodingEnabled(false).contentType(contentType).body(SETTINGS).request(method, path)
                .then().statusCode(status));

            assertThat(logs).as(contentType).noneMatch(MigrationSettingsIntegrationTest::containsThePassword);
            assertThat(logs).extracting(ILoggingEvent::getFormattedMessage)
                .contains("WebAdmin request received", "WebAdmin response received");
        }
    }

    @Test
    void requestsShouldBeLoggedWithTheirQueryParameters() {
        List<ILoggingEvent> logs = logsOf(() -> given().get("/domains?force"));

        assertThat(logs).filteredOn(event -> event.getFormattedMessage().equals("WebAdmin request received"))
            .extracting(ILoggingEvent::getMDCPropertyMap)
            .singleElement(InstanceOfAssertFactories.map(String.class, String.class))
            .containsEntry("method", "GET")
            .containsEntry("queryParameters", "[force]")
            .hasEntrySatisfying("endpoint", endpoint -> assertThat(endpoint).endsWith("/domains"));
    }

    private static boolean containsThePassword(ILoggingEvent event) {
        String thrown = Optional.ofNullable(event.getThrowableProxy())
            .map(ThrowableProxyUtil::asString)
            .orElse("");
        return (event.getFormattedMessage() + event.getMDCPropertyMap() + thrown).contains(PASSWORD);
    }

    private static List<ILoggingEvent> logsOf(Runnable request) {
        Logger rootLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Logger webAdminLogger = (Logger) LoggingRequestFilter.LOGGER;
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        rootLogger.addAppender(logs);
        webAdminLogger.setLevel(Level.DEBUG);
        try {
            request.run();
        } finally {
            rootLogger.detachAppender(logs);
            webAdminLogger.setLevel(null);
        }
        return logs.list;
    }

    private static List<Integer> concurrently(Callable<Integer> request) {
        return Flux.range(0, 40)
            .flatMap(i -> Mono.fromCallable(request).subscribeOn(Schedulers.boundedElastic()), 8)
            .collectList()
            .block();
    }

    private void startProxy() throws Exception {
        Configuration configuration = Configuration.builder()
            .workingDirectory(workingDirectory)
            .configurationFromClasspath()
            .build();
        proxy = MigrationProxyServer.createServer(configuration)
            .overrideWith(postgresExtension.getModule());
        proxy.start();

        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(
            proxy.getProbe(WebAdminGuiceProbe.class).getWebAdminPort()).build();
    }

    private static String rcptTo(String recipient) throws Exception {
        try (ProxySmtpClient client = ProxySmtpClient.plain(PUBLIC_SMTP_PORT)) {
            client.greeting();
            client.command("EHLO mx.sender.example");
            client.command("MAIL FROM:<alice@sender.example>");
            return client.reply("RCPT TO:<" + recipient + ">");
        }
    }
}
