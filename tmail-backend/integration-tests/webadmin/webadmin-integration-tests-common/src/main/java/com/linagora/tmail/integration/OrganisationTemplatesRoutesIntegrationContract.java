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

package com.linagora.tmail.integration;

import static io.restassured.RestAssured.when;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;

import java.util.UUID;

import org.apache.james.GuiceJamesServer;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.modules.ACLProbeImpl;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.WebAdminGuiceProbe;
import org.apache.james.webadmin.WebAdminUtils;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.restassured.RestAssured;

// The path is written out on purpose, rather than taken from a helper: it is part of the contract
public abstract class OrganisationTemplatesRoutesIntegrationContract {
    private static final String PASSWORD = "secret";

    private GuiceJamesServer server;
    private Domain domain;
    private Username bob;
    private Username alice;
    private String templatesPath;
    private String adminsPath;

    @BeforeEach
    void setUp(GuiceJamesServer server) throws Exception {
        this.server = server;
        // Servers are shared by the tests of a class: each test gets its own domain
        domain = Domain.of("templates-" + UUID.randomUUID() + ".linagora.com");
        bob = Username.fromLocalPartWithDomain("bob", domain);
        alice = Username.fromLocalPartWithDomain("alice", domain);
        templatesPath = "/domains/" + domain.asString() + "/organisation-templates";
        adminsPath = templatesPath + "/admins";

        DataProbeImpl dataProbe = server.getProbe(DataProbeImpl.class);
        dataProbe.addDomain(domain.asString());
        dataProbe.addUser(bob.asString(), PASSWORD);
        dataProbe.addUser(alice.asString(), PASSWORD);

        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(server.getProbe(WebAdminGuiceProbe.class).getWebAdminPort())
            .build();
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    @AfterEach
    void resetRestAssured() {
        RestAssured.reset();
    }

    @Test
    void headShouldReturnNotFoundBeforeCreation() {
        when()
            .head(templatesPath)
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404);
    }

    @Test
    void putShouldCreateTheTemplatesMailbox() {
        when()
            .put(templatesPath)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        when()
            .head(templatesPath)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);
    }

    @Test
    void putShouldBeIdempotent() {
        when().put(templatesPath);

        when()
            .put(templatesPath)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);
    }

    @Test
    void putShouldReturnNotFoundWhenTheDomainIsUnknown() {
        when()
            .put("/domains/unknown-" + UUID.randomUUID() + ".linagora.com/organisation-templates")
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404);
    }

    @Test
    void adminRoutesShouldReturnNotFoundBeforeCreation() {
        when()
            .get(adminsPath)
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404);
        when()
            .put(adminsPath + "/" + bob.asString())
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404);
        when()
            .delete(adminsPath + "/" + bob.asString())
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404);
    }

    @Test
    void grantedAdminsShouldBeListedSortedByUsername() {
        when().put(templatesPath);

        when().put(adminsPath + "/" + bob.asString()).then().statusCode(HttpStatus.NO_CONTENT_204);
        when().put(adminsPath + "/" + alice.asString()).then().statusCode(HttpStatus.NO_CONTENT_204);

        String body = when()
            .get(adminsPath)
        .then()
            .statusCode(HttpStatus.OK_200)
            .extract()
            .asString();
        assertThatJson(body).isEqualTo("[\"" + alice.asString() + "\", \"" + bob.asString() + "\"]");
    }

    @Test
    void grantShouldStoreTheFixedAdminRightsOnTheTemplatesMailbox() throws Exception {
        when().put(templatesPath);

        when().put(adminsPath + "/" + bob.asString());

        assertThat(templatesAcl().getEntries().get(MailboxACL.EntryKey.createUserEntryKey(bob)))
            .isEqualTo(MailboxACL.Rfc4314Rights.fromSerializedRfc4314Rights("lrswite"));
    }

    @Test
    void revokeShouldRemoveTheEntryAndKeepTheOtherAdmins() throws Exception {
        when().put(templatesPath).then().statusCode(HttpStatus.NO_CONTENT_204);
        when().put(adminsPath + "/" + bob.asString()).then().statusCode(HttpStatus.NO_CONTENT_204);
        when().put(adminsPath + "/" + alice.asString()).then().statusCode(HttpStatus.NO_CONTENT_204);
        assertThat(templatesAcl().getEntries())
            .containsKeys(MailboxACL.EntryKey.createUserEntryKey(bob), MailboxACL.EntryKey.createUserEntryKey(alice));

        when()
            .delete(adminsPath + "/" + bob.asString())
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(templatesAcl().getEntries())
            .doesNotContainKey(MailboxACL.EntryKey.createUserEntryKey(bob))
            .containsKey(MailboxACL.EntryKey.createUserEntryKey(alice));
    }

    @Test
    void grantShouldReturnBadRequestForAUserOfAnotherDomain() throws Exception {
        when().put(templatesPath).then().statusCode(HttpStatus.NO_CONTENT_204);
        MailboxACL aclBefore = templatesAcl();

        when()
            .put(adminsPath + "/bob@other-" + UUID.randomUUID() + ".linagora.com")
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body("type", is("InvalidArgument"));

        assertThat(templatesAcl()).isEqualTo(aclBefore);
    }

    private MailboxACL templatesAcl() throws Exception {
        MailboxPath templates = new MailboxPath("#OrganisationFolders",
            Username.fromLocalPartWithDomain("organisation-folders", domain), "Templates");
        return server.getProbe(ACLProbeImpl.class).retrieveRights(templates);
    }
}
