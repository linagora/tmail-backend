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

package com.linagora.tmail.webadmin.dkim;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static io.restassured.http.ContentType.JSON;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.jetty.http.HttpStatus.BAD_REQUEST_400;
import static org.eclipse.jetty.http.HttpStatus.NOT_FOUND_404;
import static org.eclipse.jetty.http.HttpStatus.NO_CONTENT_204;
import static org.eclipse.jetty.http.HttpStatus.OK_200;

import java.util.Map;

import org.apache.james.core.Domain;
import org.apache.james.domainlist.api.mock.SimpleDomainList;
import org.apache.james.webadmin.WebAdminServer;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.linagora.tmail.dkim.DomainDkimConfiguration;
import com.linagora.tmail.dkim.MemoryDomainDkimRepository;

import io.restassured.RestAssured;

class DomainDkimRoutesTest {
    private static final Domain DOMAIN = Domain.of("domain.tld");
    private static final String DKIM_PATH = "/domains/domain.tld/dkim";

    private static DkimTestKeys keys;

    @BeforeAll
    static void generateKeys() throws Exception {
        keys = DkimTestKeys.generate(2048);
    }

    private WebAdminServer webAdminServer;
    private MemoryDomainDkimRepository repository;
    private SimpleDomainList domainList;

    @BeforeEach
    void setUp() throws Exception {
        domainList = new SimpleDomainList();
        domainList.addDomain(DOMAIN);
        repository = new MemoryDomainDkimRepository();

        webAdminServer = WebAdminUtils.createWebAdminServer(new DomainDkimRoutes(repository, domainList, new JsonTransformer()))
            .start();
        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(webAdminServer).build();
    }

    @AfterEach
    void tearDown() {
        webAdminServer.destroy();
    }

    private String body(String selector, String privateKey) {
        return json(Map.of("selector", selector, "privateKey", privateKey));
    }

    private String json(Map<String, String> fields) {
        try {
            return new ObjectMapper().writeValueAsString(fields);
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void getShouldReturnNotFoundWhenNoDkim() {
        when().get(DKIM_PATH)
            .then()
            .statusCode(NOT_FOUND_404);
    }

    @Test
    void getShouldReturnNotFoundWhenUnknownDomain() {
        when().get("/domains/unknown.tld/dkim")
            .then()
            .statusCode(NOT_FOUND_404);
    }

    @Test
    void getShouldReturnBadRequestWhenInvalidDomain() {
        when().get("/domains/dom@in/dkim")
            .then()
            .statusCode(BAD_REQUEST_400);
    }

    @Test
    void putShouldStoreConfiguration() {
        given().body(body("s1", keys.pkcs8Pem()))
            .put(DKIM_PATH)
            .then()
            .statusCode(NO_CONTENT_204);

        assertThat(repository.get(DOMAIN).blockOptional())
            .contains(new DomainDkimConfiguration("s1", keys.pkcs8Pem(), keys.publicKey()));
    }

    @Test
    void putShouldAcceptPkcs1Keys() {
        given().body(body("s1", keys.pkcs1Pem()))
            .put(DKIM_PATH)
            .then()
            .statusCode(NO_CONTENT_204);
    }

    @Test
    void getShouldReturnSelectorAndPublicKeyButNotThePrivateKey() {
        given().body(body("s1", keys.pkcs8Pem())).put(DKIM_PATH);

        String response = when().get(DKIM_PATH)
            .then()
            .statusCode(OK_200)
            .contentType(JSON)
            .extract()
            .body()
            .asString();

        assertThatJson(response).isEqualTo("""
            {
              "selector": "s1",
              "publicKey": "%s",
              "dnsRecord": {
                "name": "s1._domainkey.domain.tld",
                "type": "TXT",
                "value": "v=DKIM1; k=rsa; p=%s"
              }
            }""".formatted(keys.publicKey(), keys.publicKey()));
    }

    @Test
    void putShouldOverridePreviousConfiguration() throws Exception {
        DkimTestKeys otherKeys = DkimTestKeys.generate(2048);
        given().body(body("s1", keys.pkcs8Pem())).put(DKIM_PATH);

        given().body(body("s2", otherKeys.pkcs8Pem()))
            .put(DKIM_PATH)
            .then()
            .statusCode(NO_CONTENT_204);

        assertThat(repository.get(DOMAIN).blockOptional())
            .contains(new DomainDkimConfiguration("s2", otherKeys.pkcs8Pem(), otherKeys.publicKey()));
    }

    @Test
    void putShouldRejectInvalidKey() {
        given().body(body("s1", "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----"))
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);

        assertThat(repository.get(DOMAIN).blockOptional()).isEmpty();
    }

    @Test
    void putShouldRejectTooLargeKey() throws Exception {
        DkimTestKeys largeKeys = DkimTestKeys.generate(DkimPrivateKeys.MAXIMUM_KEY_SIZE + 8);

        given().body(body("s1", largeKeys.pkcs8Pem()))
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);

        assertThat(repository.get(DOMAIN).blockOptional()).isEmpty();
    }

    @Test
    void putShouldRejectInvalidSelector() {
        given().body(body("s1; d=evil.com", keys.pkcs8Pem()))
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);
    }

    @Test
    void putShouldRejectTooLongDnsRecordName() throws Exception {
        // 4 labels of 61 characters + 3 dots: 247 characters, a valid domain name
        String label = "a".repeat(61);
        Domain longDomain = Domain.of(String.join(".", label, label, label, label));
        domainList.addDomain(longDomain);

        // s12._domainkey.<domain> is 262 characters long
        given().body("{\"selector\":\"s12\"}")
            .put("/domains/" + longDomain.asString() + "/dkim")
            .then()
            .statusCode(BAD_REQUEST_400);

        assertThat(repository.get(longDomain).blockOptional()).isEmpty();
    }

    @Test
    void putShouldRejectMissingSelector() {
        given().body(json(Map.of("privateKey", keys.pkcs8Pem())))
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);
    }

    @Test
    void putShouldGenerateKeyWhenMissing() throws Exception {
        given().body("{\"selector\":\"s1\"}")
            .put(DKIM_PATH)
            .then()
            .statusCode(NO_CONTENT_204);

        DomainDkimConfiguration stored = repository.get(DOMAIN).block();
        assertThat(stored.selector()).isEqualTo("s1");
        assertThat(DkimPrivateKeys.parse(stored.privateKey()).getModulus().bitLength()).isEqualTo(2048);
        assertThat(stored.publicKey()).isEqualTo(DkimPrivateKeys.publicKey(DkimPrivateKeys.parse(stored.privateKey())));
    }

    @Test
    void getShouldExposePublicKeyOfGeneratedKey() throws Exception {
        given().body("{\"selector\":\"s1\"}").put(DKIM_PATH);
        String expectedPublicKey = DkimPrivateKeys.publicKey(DkimPrivateKeys.parse(repository.get(DOMAIN).block().privateKey()));

        String response = when().get(DKIM_PATH)
            .then()
            .statusCode(OK_200)
            .extract()
            .body()
            .asString();

        assertThatJson(response).node("publicKey").isEqualTo(expectedPublicKey);
        assertThatJson(response).node("dnsRecord.value").isEqualTo("v=DKIM1; k=rsa; p=" + expectedPublicKey);
    }

    @Test
    void putShouldGenerateANewKeyEachTime() {
        given().body("{\"selector\":\"s1\"}").put(DKIM_PATH);
        String firstKey = repository.get(DOMAIN).block().privateKey();

        given().body("{\"selector\":\"s2\"}").put(DKIM_PATH);

        assertThat(repository.get(DOMAIN).block().privateKey()).isNotEqualTo(firstKey);
    }

    @Test
    void putShouldRejectBlankKey() {
        given().body(body("s1", " "))
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);

        assertThat(repository.get(DOMAIN).blockOptional()).isEmpty();
    }

    @Test
    void putShouldNotGenerateKeyWhenSelectorIsInvalid() {
        given().body("{\"selector\":\"s 1\"}")
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);

        assertThat(repository.get(DOMAIN).blockOptional()).isEmpty();
    }

    @Test
    void putShouldRejectNullBody() {
        given().body("null")
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);
    }

    @Test
    void putShouldRejectEmptyBody() {
        given().body("")
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);
    }

    @Test
    void putShouldRejectInvalidJson() {
        given().body("{")
            .put(DKIM_PATH)
            .then()
            .statusCode(BAD_REQUEST_400);
    }

    @Test
    void putShouldReturnNotFoundWhenUnknownDomain() {
        given().body(body("s1", keys.pkcs8Pem()))
            .put("/domains/unknown.tld/dkim")
            .then()
            .statusCode(NOT_FOUND_404);

        assertThat(repository.get(Domain.of("unknown.tld")).blockOptional()).isEmpty();
    }

    @Test
    void deleteShouldRemoveConfiguration() {
        given().body(body("s1", keys.pkcs8Pem())).put(DKIM_PATH);

        when().delete(DKIM_PATH)
            .then()
            .statusCode(NO_CONTENT_204);

        assertThat(repository.get(DOMAIN).blockOptional()).isEmpty();
    }

    @Test
    void deleteShouldBeIdempotent() {
        when().delete(DKIM_PATH)
            .then()
            .statusCode(NO_CONTENT_204);
    }

    @Test
    void deleteShouldReturnNotFoundWhenUnknownDomain() {
        when().delete("/domains/unknown.tld/dkim")
            .then()
            .statusCode(NOT_FOUND_404);
    }
}
