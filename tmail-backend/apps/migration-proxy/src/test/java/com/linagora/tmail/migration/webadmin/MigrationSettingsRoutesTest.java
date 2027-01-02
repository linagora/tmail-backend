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

package com.linagora.tmail.migration.webadmin;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;

import java.util.Optional;

import org.apache.commons.configuration2.BaseConfiguration;
import org.apache.james.core.Domain;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.rrt.lib.Mapping;
import org.apache.james.rrt.lib.MappingSource;
import org.apache.james.rrt.memory.MemoryRecipientRewriteTable;
import org.apache.james.webadmin.WebAdminServer;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.service.DomainAliasService;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.migration.core.EncryptedPassword;
import com.linagora.tmail.migration.core.MemorySmtpRelayRepository;
import com.linagora.tmail.migration.core.MigrationSettingsService;
import com.linagora.tmail.migration.core.RelayPasswordCipher;
import com.linagora.tmail.migration.core.SmtpRelay;
import com.linagora.tmail.migration.core.SmtpRelayRepository;

import io.restassured.RestAssured;

class MigrationSettingsRoutesTest {
    private static final Domain CUSTOMER = Domain.of("customer.tld");
    private static final String CUSTOMER_SETTINGS = "/domains/customer.tld/migrationSettings";
    private static final String PASSWORD = "clearSecret";
    private static final String OTHER_PASSWORD = "otherSecret";
    private static final String RELAY_WITHOUT_LOGIN = """
        {"smtpRelay": {"host": "192.0.2.10", "port": 25, "tls": "none"}}""";
    private static final String RELAY_WITH_LOGIN = relayWithPassword(PASSWORD);

    private static String relayWithPassword(String password) {
        return """
            {"smtpRelay": {"host": "smtp.old.example", "port": 587, "tls": "starttls", "username": "relay", "password": "%s"}}"""
            .formatted(password);
    }

    private static RelayPasswordCipher cipherWithKey() {
        BaseConfiguration configuration = new BaseConfiguration();
        configuration.addProperty("smtpRelay.encryptionKey", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        return RelayPasswordCipher.from(configuration);
    }

    private final RelayPasswordCipher cipher = cipherWithKey();

    private WebAdminServer webAdminServer;
    private SmtpRelayRepository repository;
    private DomainList domainList;
    private MemoryRecipientRewriteTable recipientRewriteTable;

    @BeforeEach
    void setUp() throws Exception {
        repository = new MemorySmtpRelayRepository();
        MemoryDomainList memoryDomainList = new MemoryDomainList(mock(DNSService.class));
        memoryDomainList.configure(DomainListConfiguration.DEFAULT);
        domainList = memoryDomainList;
        recipientRewriteTable = new MemoryRecipientRewriteTable();
        startWebAdmin(cipher);
    }

    private void startWebAdmin(RelayPasswordCipher cipher) {
        MigrationSettingsService service = new MigrationSettingsService(repository, domainList,
            new DomainAliasService(recipientRewriteTable, domainList));

        webAdminServer = WebAdminUtils.createWebAdminServer(new MigrationSettingsRoutes(service, cipher, new JsonTransformer()))
            .start();
        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(webAdminServer).build();
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    @AfterEach
    void tearDown() {
        webAdminServer.destroy();
        RestAssured.reset();
    }

    @Test
    void getShouldReturnNotFoundWhenTheDomainHasNoSettings() {
        when()
            .get(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("type", equalTo("notFound"));
    }

    @Test
    void getShouldReturnTheSettingsWithoutThePassword() {
        put(RELAY_WITH_LOGIN);

        when()
            .get(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.OK_200)
            .body("smtpRelay.host", equalTo("smtp.old.example"))
            .body("smtpRelay.port", is(587))
            .body("smtpRelay.tls", equalTo("starttls"))
            .body("smtpRelay.username", equalTo("relay"))
            .body("smtpRelay.passwordSet", is(true))
            .body(not(containsString(PASSWORD)))
            .body(not(containsString(storedPassword().orElseThrow().value())));
    }

    @Test
    void getShouldTellThatNoPasswordIsSet() {
        put(RELAY_WITHOUT_LOGIN);

        when()
            .get(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.OK_200)
            .body("smtpRelay.host", equalTo("192.0.2.10"))
            .body("smtpRelay.tls", equalTo("none"))
            .body("smtpRelay.username", nullValue())
            .body("smtpRelay.passwordSet", is(false));
    }

    @Test
    void putShouldStoreThePasswordEncrypted() {
        put(RELAY_WITH_LOGIN);

        assertThat(storedPassword().map(EncryptedPassword::value)).get().asString().doesNotContain(PASSWORD);
        assertThat(storedPassword().map(cipher::decrypt)).contains(PASSWORD);
    }

    @Test
    void putShouldReplaceThePassword() {
        put(RELAY_WITH_LOGIN);
        put(relayWithPassword(OTHER_PASSWORD));

        assertThat(storedPassword().map(cipher::decrypt)).contains(OTHER_PASSWORD);
    }

    @Test
    void putWithoutPasswordShouldKeepTheStoredOne() {
        put(RELAY_WITH_LOGIN);
        Optional<EncryptedPassword> passwordBefore = storedPassword();
        put("""
            {"smtpRelay": {"host": "smtp2.old.example", "port": 465, "tls": "ssl", "username": "relay"}}""");

        assertThat(storedPassword()).isPresent().isEqualTo(passwordBefore);
        assertThat(storedRelay().orElseThrow().address().getHostName()).isEqualTo("smtp2.old.example");
    }

    @Test
    void putWithoutUsernameShouldRemoveTheStoredLogin() {
        put(RELAY_WITH_LOGIN);
        put(RELAY_WITHOUT_LOGIN);

        assertThat(storedRelay().orElseThrow().credentials()).isEmpty();
    }

    @Test
    void putShouldMakeTheProxyManageTheDomain() throws Exception {
        put(RELAY_WITHOUT_LOGIN);

        assertThat(domainList.containsDomain(CUSTOMER)).isTrue();
    }

    @Test
    void putShouldAcceptADomainThatIsAlreadyManaged() throws Exception {
        domainList.addDomain(CUSTOMER);

        put(RELAY_WITHOUT_LOGIN);

        assertThat(domainList.containsDomain(CUSTOMER)).isTrue();
        assertThat(storedRelay()).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "null",
        "{}",
        "not json",
        "{\"smtpRelay\": null}",
        "{\"smtpRelay\": {}}",
        "{\"smtpRelay\": {\"port\": 25, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"\", \"port\": 25, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp old\", \"port\": 25, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp\\u00a0old.example\", \"port\": 25, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\\u200b\", \"port\": 25, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"::1%a b\", \"port\": 25, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"fe80::1%\\u0000\", \"port\": 25, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 587.9, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 0, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 65536, \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": \"smtp\", \"tls\": \"none\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 25}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 25, \"tls\": \"other\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 25, \"tls\": \"none\", \"unknown\": true}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 587, \"tls\": \"starttls\", \"username\": \"relay\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 587, \"tls\": \"starttls\", \"username\": \"relay\", \"password\": \"\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 587, \"tls\": \"starttls\", \"username\": \"relay\", \"password\": \"clear\\r\\nSecret\"}}"
    })
    void putShouldRefuseInvalidSettings(String body) throws Exception {
        given()
            .body(body)
        .when()
            .put(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body("type", equalTo("InvalidArgument"));

        assertThat(storedRelay()).isEmpty();
        assertThat(domainList.containsDomain(CUSTOMER)).isFalse();
    }

    @Test
    void putShouldRefuseAPasswordWithoutUsername() {
        given()
            .body("""
                {"smtpRelay": {"host": "smtp.old.example", "port": 587, "tls": "starttls", "password": "%s"}}""".formatted(PASSWORD))
        .when()
            .put(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400);
    }

    @Test
    void putShouldRefuseALoginWithoutTls() {
        given()
            .body(RELAY_WITH_LOGIN.replace("starttls", "none"))
        .when()
            .put(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400);
    }

    @Test
    void putShouldRefuseToTurnTlsOffForAStoredLogin() {
        put(RELAY_WITH_LOGIN);

        given()
            .body("""
                {"smtpRelay": {"host": "smtp.old.example", "port": 25, "tls": "none", "username": "relay"}}""")
        .when()
            .put(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"port\": 25, \"tls\": \"none\", \"username\": \"relay\", \"password\": \"" + PASSWORD + "\"}}",
        "{\"smtpRelay\": {\"host\": \"smtp.old.example\", \"username\": \"relay\", \"password\": \"" + PASSWORD + "\", \"port\": \"smtp\"}}",
        "{\"smtpRelay\": {\"password\": \"" + PASSWORD + "\", oops",
        "{\"smtpRelay\": \"" + PASSWORD + "\"}"
    })
    void aRefusedPutShouldNotRepeatThePassword(String body) {
        given()
            .body(body)
        .when()
            .put(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body(not(containsString(PASSWORD)));

        assertThat(storedRelay()).isEmpty();
    }

    @Test
    void aRefusedPutShouldKeepTheStoredRelay() {
        put(RELAY_WITH_LOGIN);
        Optional<SmtpRelay> relayBefore = storedRelay();

        given()
            .body(relayWithPassword(OTHER_PASSWORD).replace("587", "0"))
        .when()
            .put(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400);

        assertThat(storedRelay()).isEqualTo(relayBefore);
    }

    @Test
    void putShouldRefuseAPasswordWhenTheProxyHasNoEncryptionKey() throws Exception {
        restartWebAdminWithoutKey();

        given()
            .body(RELAY_WITH_LOGIN)
        .when()
            .put(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body("type", equalTo("InvalidArgument"))
            .body("details", containsString("smtpRelay.encryptionKey"))
            .body(not(containsString(PASSWORD)));

        assertThat(storedRelay()).isEmpty();
        assertThat(domainList.containsDomain(CUSTOMER)).isFalse();
    }

    @Test
    void putShouldNotNeedAnEncryptionKeyWithoutPassword() {
        put(RELAY_WITH_LOGIN);
        Optional<EncryptedPassword> passwordBefore = storedPassword();
        restartWebAdminWithoutKey();

        put("""
            {"smtpRelay": {"host": "smtp2.old.example", "port": 465, "tls": "ssl", "username": "relay"}}""");
        assertThat(storedPassword()).isPresent().isEqualTo(passwordBefore);

        put(RELAY_WITHOUT_LOGIN);
        assertThat(storedRelay().orElseThrow().credentials()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/domains/invalid@domain/migrationSettings", "/domains/-invalid.tld/migrationSettings"})
    void routesShouldRefuseAnInvalidDomain(String path) {
        when().get(path).then().statusCode(HttpStatus.BAD_REQUEST_400);
        given().body(RELAY_WITHOUT_LOGIN).put(path).then().statusCode(HttpStatus.BAD_REQUEST_400);
        when().delete(path).then().statusCode(HttpStatus.BAD_REQUEST_400);
    }

    @Test
    void deleteShouldRemoveTheSettingsAndStopManagingTheDomain() throws Exception {
        put(RELAY_WITH_LOGIN);

        when().delete(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);

        when().get(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NOT_FOUND_404);
        assertThat(domainList.containsDomain(CUSTOMER)).isFalse();
    }

    @Test
    void deleteShouldRemoveTheAliasOfTheDomain() throws Exception {
        put(RELAY_WITHOUT_LOGIN);
        MappingSource source = MappingSource.fromDomain(CUSTOMER);
        recipientRewriteTable.addMapping(source, Mapping.domainAlias(Domain.of("other.tld")));

        when().delete(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(recipientRewriteTable.getStoredMappings(source).asStream()).isEmpty();
    }

    @Test
    void deleteShouldRemoveTheSettingsOfADomainThatIsNoLongerManaged() throws Exception {
        put(RELAY_WITH_LOGIN);
        domainList.removeDomain(CUSTOMER);

        when().delete(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(storedRelay()).isEmpty();
    }

    @Test
    void deleteShouldKeepADomainWithoutSettingsManaged() throws Exception {
        domainList.addDomain(CUSTOMER);

        when().delete(CUSTOMER_SETTINGS).then().statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(domainList.containsDomain(CUSTOMER)).isTrue();
    }

    @Test
    void deleteShouldRefuseTheDefaultDomain() {
        given().body(RELAY_WITHOUT_LOGIN).put("/domains/localhost/migrationSettings")
            .then().statusCode(HttpStatus.NO_CONTENT_204);

        when()
            .delete("/domains/localhost/migrationSettings")
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400);

        when().get("/domains/localhost/migrationSettings").then().statusCode(HttpStatus.OK_200);
    }

    private void restartWebAdminWithoutKey() {
        webAdminServer.destroy();
        startWebAdmin(RelayPasswordCipher.from(new BaseConfiguration()));
    }

    private void put(String body) {
        given()
            .body(body)
        .when()
            .put(CUSTOMER_SETTINGS)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);
    }

    private Optional<SmtpRelay> storedRelay() {
        return repository.find(CUSTOMER).blockOptional();
    }

    private Optional<EncryptedPassword> storedPassword() {
        return storedRelay()
            .flatMap(SmtpRelay::credentials)
            .map(SmtpRelay.Credentials::password);
    }
}
