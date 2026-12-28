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

package com.linagora.tmail.webadmin.migrationproxy;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static io.restassured.http.ContentType.JSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.jetty.http.HttpStatus.BAD_REQUEST_400;
import static org.eclipse.jetty.http.HttpStatus.NOT_FOUND_404;
import static org.eclipse.jetty.http.HttpStatus.NO_CONTENT_204;
import static org.eclipse.jetty.http.HttpStatus.OK_200;
import static org.hamcrest.Matchers.is;

import org.apache.james.core.Domain;
import org.apache.james.domainlist.api.mock.SimpleDomainList;
import org.apache.james.webadmin.WebAdminServer;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.saas.api.memory.MemoryDomainMigrationProxyRepository;

import io.restassured.RestAssured;

class DomainMigrationProxyRoutesTest {
    private static final Domain DOMAIN = Domain.of("domain.tld");
    private static final Domain UNKNOWN_DOMAIN = Domain.of("unknown.tld");
    private static final String MIGRATION_PROXY_PATH = "/domains/domain.tld/migration-proxy";
    private static final String UNKNOWN_DOMAIN_PATH = "/domains/unknown.tld/migration-proxy";
    private static final String INVALID_DOMAIN_PATH = "/domains/dom@in/migration-proxy";

    private WebAdminServer webAdminServer;
    private MemoryDomainMigrationProxyRepository repository;
    private SimpleDomainList domainList;

    @BeforeEach
    void setUp() throws Exception {
        domainList = new SimpleDomainList();
        domainList.addDomain(DOMAIN);
        repository = new MemoryDomainMigrationProxyRepository();

        webAdminServer = WebAdminUtils.createWebAdminServer(new DomainMigrationProxyRoutes(repository, domainList, new JsonTransformer()))
            .start();
        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(webAdminServer).build();
    }

    @AfterEach
    void tearDown() {
        webAdminServer.destroy();
    }

    @Test
    void getShouldReturnFalseByDefault() {
        when()
            .get(MIGRATION_PROXY_PATH)
        .then()
            .statusCode(OK_200)
            .contentType(JSON)
            .body("enabled", is(false));
    }

    @Test
    void putShouldTurnTheFlagOn() {
        given()
            .body("{\"enabled\": true}")
        .when()
            .put(MIGRATION_PROXY_PATH)
        .then()
            .statusCode(NO_CONTENT_204);

        when()
            .get(MIGRATION_PROXY_PATH)
        .then()
            .statusCode(OK_200)
            .body("enabled", is(true));
    }

    @Test
    void putShouldTurnTheFlagOff() {
        repository.setEnabled(DOMAIN, true).block();

        given()
            .body("{\"enabled\": false}")
        .when()
            .put(MIGRATION_PROXY_PATH)
        .then()
            .statusCode(NO_CONTENT_204);

        when()
            .get(MIGRATION_PROXY_PATH)
        .then()
            .statusCode(OK_200)
            .body("enabled", is(false));
    }

    @Test
    void getShouldReturnNotFoundWhenUnknownDomain() {
        when()
            .get(UNKNOWN_DOMAIN_PATH)
        .then()
            .statusCode(NOT_FOUND_404)
            .body("message", is("Domain 'unknown.tld' does not exist"));
    }

    @Test
    void putShouldReturnNotFoundAndStoreNothingWhenUnknownDomain() throws Exception {
        given()
            .body("{\"enabled\": true}")
        .when()
            .put(UNKNOWN_DOMAIN_PATH)
        .then()
            .statusCode(NOT_FOUND_404)
            .body("message", is("Domain 'unknown.tld' does not exist"));

        assertThat(domainList.containsDomain(UNKNOWN_DOMAIN)).isFalse();
        assertThat(repository.isEnabled(UNKNOWN_DOMAIN).block()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "null", "true", "not json", "{\"enabled\": null}", "{\"enabled\": \"yes\"}", "{\"enabled\": {}}", "{\"enabled\": true, \"other\": 1}"})
    void putShouldReturnBadRequestAndKeepTheFlagWhenInvalidBody(String body) {
        repository.setEnabled(DOMAIN, true).block();

        given()
            .body(body)
        .when()
            .put(MIGRATION_PROXY_PATH)
        .then()
            .statusCode(BAD_REQUEST_400);

        assertThat(repository.isEnabled(DOMAIN).block()).isTrue();
    }

    @Test
    void getShouldReturnBadRequestWhenInvalidDomain() {
        when()
            .get(INVALID_DOMAIN_PATH)
        .then()
            .statusCode(BAD_REQUEST_400);
    }

    @Test
    void putShouldReturnBadRequestWhenInvalidDomain() {
        given()
            .body("{\"enabled\": true}")
        .when()
            .put(INVALID_DOMAIN_PATH)
        .then()
            .statusCode(BAD_REQUEST_400);
    }
}
