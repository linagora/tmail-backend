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

package com.linagora.tmail.webadmin.organisationtemplates;

import static io.restassured.RestAssured.when;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.mock;

import java.util.Date;
import java.util.List;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.Mailbox;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.search.MailboxQuery;
import org.apache.james.mailbox.store.StoreMailboxManager;
import org.apache.james.user.memory.MemoryUsersRepository;
import org.apache.james.webadmin.WebAdminServer;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.organisation.OrganisationFolders;

import io.restassured.RestAssured;
import jakarta.mail.Flags;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

class OrganisationTemplatesRoutesTest {
    private static final Domain DOMAIN = Domain.of("domain.tld");
    private static final Domain OTHER_DOMAIN = Domain.of("other.tld");
    private static final Username BOB = Username.fromLocalPartWithDomain("bob", DOMAIN);
    private static final Username ALICE = Username.fromLocalPartWithDomain("alice", DOMAIN);
    private static final Username CEDRIC = Username.fromLocalPartWithDomain("cedric", OTHER_DOMAIN);
    private static final String TEMPLATES_PATH = "/domains/domain.tld/organisation-templates";
    private static final String ADMINS_PATH = TEMPLATES_PATH + "/admins";

    private WebAdminServer webAdminServer;
    private StoreMailboxManager mailboxManager;
    private MemoryDomainList domainList;
    private MemoryUsersRepository usersRepository;
    private OrganisationTemplatesService service;

    @BeforeEach
    void setUp() throws Exception {
        mailboxManager = InMemoryIntegrationResources.defaultResources().getMailboxManager();

        domainList = new MemoryDomainList(mock(DNSService.class));
        domainList.configure(DomainListConfiguration.DEFAULT);
        domainList.addDomain(DOMAIN);
        domainList.addDomain(OTHER_DOMAIN);
        usersRepository = MemoryUsersRepository.withVirtualHosting(domainList);
        usersRepository.addUser(BOB, "anyPassword");
        usersRepository.addUser(ALICE, "anyPassword");
        usersRepository.addUser(CEDRIC, "anyPassword");

        service = new OrganisationTemplatesService(mailboxManager);
        webAdminServer = WebAdminUtils.createWebAdminServer(new OrganisationTemplatesRoutes(domainList, usersRepository, service, new JsonTransformer()))
            .start();

        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(webAdminServer).build();
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    @AfterEach
    void tearDown() {
        webAdminServer.destroy();
    }

    @Test
    void putShouldCreateTheTemplatesMailbox() {
        when()
            .put(TEMPLATES_PATH)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(templatesMailboxes())
            .containsExactly(OrganisationFolders.templates(DOMAIN));
    }

    @Test
    void putShouldReturnNotFoundWhenTheDomainIsUnknown() {
        when()
            .put("/domains/unknown.tld/organisation-templates")
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("statusCode", is(404))
            .body("type", is("notFound"))
            .body("message", is("Domain 'unknown.tld' does not exist"));

        assertThat(templatesMailboxes(Domain.of("unknown.tld"))).isEmpty();
    }

    @Test
    void putShouldReturnBadRequestWhenTheDomainIsInvalid() {
        when()
            .put("/domains/dom@in/organisation-templates")
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body("type", is("InvalidArgument"));
    }

    @Test
    void putShouldBeIdempotent() {
        when().put(TEMPLATES_PATH);

        when()
            .put(TEMPLATES_PATH)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(templatesMailboxes())
            .containsExactly(OrganisationFolders.templates(DOMAIN));
    }

    @Test
    void putAgainShouldKeepTheExistingTemplatesAndRights() throws Exception {
        when().put(TEMPLATES_PATH);
        MailboxPath templates = OrganisationFolders.templates(DOMAIN);
        MailboxSession ownerSession = mailboxManager.createSystemSession(OrganisationFolders.owner(DOMAIN));
        mailboxManager.getMailbox(templates, ownerSession)
            .appendMessage(MessageManager.AppendCommand.builder()
                .withInternalDate(new Date())
                .withFlags(new Flags(Flags.Flag.SEEN))
                .build("Subject: Leave request\r\n\r\nbody"), ownerSession);
        mailboxManager.applyRightsCommand(templates,
            MailboxACL.command().forUser(BOB).rights(MailboxACL.Right.Lookup, MailboxACL.Right.Read).asAddition(),
            ownerSession);
        MailboxACL aclBefore = mailboxManager.listRights(templates, ownerSession);

        when().put(TEMPLATES_PATH);

        assertThat(mailboxManager.getMailbox(templates, ownerSession).getMessageCount(ownerSession)).isEqualTo(1);
        assertThat(mailboxManager.listRights(templates, ownerSession)).isEqualTo(aclBefore);
    }

    @Test
    void concurrentCreationsShouldCreateASingleMailbox() {
        List<Throwable> errors = Flux.range(0, 10)
            .flatMap(i -> service.createTemplates(DOMAIN)
                .subscribeOn(Schedulers.boundedElastic())
                .then(Mono.<Throwable>empty())
                .onErrorResume(e -> Mono.just(e)))
            .collectList()
            .block();

        assertThat(errors).isEmpty();
        assertThat(templatesMailboxes())
            .containsExactly(OrganisationFolders.templates(DOMAIN));
    }

    @Test
    void headShouldReturnNotFoundBeforeCreation() {
        when()
            .head(TEMPLATES_PATH)
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404);
    }

    @Test
    void headShouldReturnNoContentAfterCreation() {
        when().put(TEMPLATES_PATH);

        when()
            .head(TEMPLATES_PATH)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);
    }

    @Test
    void headShouldReturnNotFoundWhenAnotherDomainHasItsTemplatesMailbox() {
        Domain other = Domain.of("other.tld");
        service.createTemplates(other).block();

        when()
            .head(TEMPLATES_PATH)
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404);
    }

    @Test
    void headShouldReturnNotFoundOnceTheDomainIsDeleted() throws Exception {
        when().put(TEMPLATES_PATH);
        domainList.removeDomain(DOMAIN);

        when()
            .head(TEMPLATES_PATH)
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404);
    }

    @Test
    void getAdminsShouldReturnNotFoundOnceTheDomainIsDeleted() throws Exception {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        domainList.removeDomain(DOMAIN);

        when()
            .get(ADMINS_PATH)
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("message", is("Domain 'domain.tld' does not exist"));
    }

    @Test
    void putAdminShouldReturnNotFoundOnceTheDomainIsDeleted() throws Exception {
        when().put(TEMPLATES_PATH);
        domainList.removeDomain(DOMAIN);
        MailboxACL aclBefore = templatesAcl();

        when()
            .put(ADMINS_PATH + "/bob@domain.tld")
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("message", is("Domain 'domain.tld' does not exist"));

        assertThat(templatesAcl()).isEqualTo(aclBefore);
    }

    @Test
    void deleteAdminShouldReturnNotFoundOnceTheDomainIsDeleted() throws Exception {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        domainList.removeDomain(DOMAIN);
        MailboxACL aclBefore = templatesAcl();

        when()
            .delete(ADMINS_PATH + "/bob@domain.tld")
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("message", is("Domain 'domain.tld' does not exist"));

        assertThat(templatesAcl()).isEqualTo(aclBefore);
    }

    @Test
    void getAdminsShouldReturnNotFoundWhenTheMailboxDoesNotExist() {
        when()
            .get(ADMINS_PATH)
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("type", is("notFound"))
            .body("message", is("The organisation templates mailbox of domain 'domain.tld' does not exist"));
    }

    @Test
    void putAdminShouldReportTheMissingMailboxBeforeTheMissingUser() {
        when()
            .put(ADMINS_PATH + "/unknown@domain.tld")
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("message", is("The organisation templates mailbox of domain 'domain.tld' does not exist"));
    }

    @Test
    void deleteAdminShouldReturnNotFoundWhenTheMailboxDoesNotExist() {
        when()
            .delete(ADMINS_PATH + "/bob@domain.tld")
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("message", is("The organisation templates mailbox of domain 'domain.tld' does not exist"));
    }

    @Test
    void getAdminsShouldReturnAnEmptyListByDefault() {
        when().put(TEMPLATES_PATH);

        String body = when()
            .get(ADMINS_PATH)
        .then()
            .statusCode(HttpStatus.OK_200)
            .extract()
            .asString();

        assertThatJson(body).isEqualTo("[]");
    }

    @Test
    void getAdminsShouldReturnTheAdminsSortedByUsername() {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        when().put(ADMINS_PATH + "/alice@domain.tld");

        String body = when()
            .get(ADMINS_PATH)
        .then()
            .statusCode(HttpStatus.OK_200)
            .extract()
            .asString();

        assertThatJson(body).isEqualTo("[\"alice@domain.tld\", \"bob@domain.tld\"]");
    }

    @Test
    void getAdminsShouldIgnoreNegativeEntries() throws Exception {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        mailboxManager.applyRightsCommand(OrganisationFolders.templates(DOMAIN),
            MailboxACL.command().key(MailboxACL.EntryKey.createUserEntryKey(ALICE, true))
                .rights(MailboxACL.Right.Read).asAddition(),
            ownerSession());

        String body = when()
            .get(ADMINS_PATH)
            .then()
            .extract()
            .asString();

        assertThatJson(body).isEqualTo("[\"bob@domain.tld\"]");
    }

    @Test
    void getAdminsShouldIgnoreUsersWithoutAllTheAdminRights() throws Exception {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        mailboxManager.applyRightsCommand(OrganisationFolders.templates(DOMAIN),
            MailboxACL.command().forUser(ALICE).rights(MailboxACL.Right.Lookup, MailboxACL.Right.Read).asAddition(),
            ownerSession());

        String body = when()
            .get(ADMINS_PATH)
        .then()
            .statusCode(HttpStatus.OK_200)
            .extract()
            .asString();

        assertThatJson(body).isEqualTo("[\"bob@domain.tld\"]");
    }

    @Test
    void putAdminShouldGrantTheFixedAdminRights() throws Exception {
        when().put(TEMPLATES_PATH);

        when()
            .put(ADMINS_PATH + "/bob@domain.tld")
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(rightsOf(BOB))
            .isEqualTo(MailboxACL.Rfc4314Rights.fromSerializedRfc4314Rights("lrswite"));
    }

    @Test
    void putAdminShouldReplaceTheRightsTheUserHadBefore() throws Exception {
        when().put(TEMPLATES_PATH);
        mailboxManager.applyRightsCommand(OrganisationFolders.templates(DOMAIN),
            MailboxACL.command().forUser(BOB)
                .rights(MailboxACL.Rfc4314Rights.fromSerializedRfc4314Rights("lrakx")).asAddition(),
            ownerSession());

        when().put(ADMINS_PATH + "/bob@domain.tld");

        assertThat(rightsOf(BOB))
            .isEqualTo(MailboxACL.Rfc4314Rights.fromSerializedRfc4314Rights("lrswite"));
    }

    @Test
    void putAdminShouldBeIdempotent() throws Exception {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        MailboxACL aclBefore = templatesAcl();

        when()
            .put(ADMINS_PATH + "/bob@domain.tld")
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(templatesAcl()).isEqualTo(aclBefore);
    }

    @Test
    void putAdminShouldReturnBadRequestForAUserOfAnotherDomain() throws Exception {
        when().put(TEMPLATES_PATH);
        MailboxACL aclBefore = templatesAcl();

        when()
            .put(ADMINS_PATH + "/cedric@other.tld")
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body("type", is("InvalidArgument"))
            .body("message", is("User 'cedric@other.tld' does not belong to domain 'domain.tld'"));

        assertThat(templatesAcl()).isEqualTo(aclBefore);
    }

    @Test
    void putAdminShouldReturnBadRequestForAUserWithoutDomain() {
        when().put(TEMPLATES_PATH);

        when()
            .put(ADMINS_PATH + "/bob")
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body("message", is("User 'bob' does not belong to domain 'domain.tld'"));
    }

    @Test
    void putAdminShouldReturnBadRequestForAnInvalidUsername() {
        when().put(TEMPLATES_PATH);

        when()
            .put(ADMINS_PATH + "/bob@@domain.tld")
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body("type", is("InvalidArgument"));
    }

    @Test
    void putAdminShouldReturnNotFoundWhenTheUserDoesNotExist() throws Exception {
        when().put(TEMPLATES_PATH);
        MailboxACL aclBefore = templatesAcl();

        when()
            .put(ADMINS_PATH + "/unknown@domain.tld")
        .then()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .body("type", is("notFound"))
            .body("message", is("User 'unknown@domain.tld' does not exist"));

        assertThat(templatesAcl()).isEqualTo(aclBefore);
    }

    @Test
    void deleteAdminShouldReturnBadRequestForAUserOfAnotherDomain() {
        when().put(TEMPLATES_PATH);

        when()
            .delete(ADMINS_PATH + "/cedric@other.tld")
        .then()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .body("message", is("User 'cedric@other.tld' does not belong to domain 'domain.tld'"));
    }

    @Test
    void deleteAdminShouldRemoveTheWholeEntryOfTheUser() throws Exception {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        mailboxManager.applyRightsCommand(OrganisationFolders.templates(DOMAIN),
            MailboxACL.command().forUser(BOB).rights(MailboxACL.Right.Post).asAddition(),
            ownerSession());

        when()
            .delete(ADMINS_PATH + "/bob@domain.tld")
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(templatesAcl().getEntries())
            .doesNotContainKey(MailboxACL.EntryKey.createUserEntryKey(BOB));
    }

    @Test
    void deleteAdminShouldKeepTheOtherAdmins() throws Exception {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        when().put(ADMINS_PATH + "/alice@domain.tld");

        when().delete(ADMINS_PATH + "/bob@domain.tld");

        assertThat(rightsOf(ALICE))
            .isEqualTo(MailboxACL.Rfc4314Rights.fromSerializedRfc4314Rights("lrswite"));
        String body = when().get(ADMINS_PATH).then().extract().asString();
        assertThatJson(body).isEqualTo("[\"alice@domain.tld\"]");
    }

    @Test
    void deleteAdminShouldBeIdempotent() {
        when().put(TEMPLATES_PATH);
        when().put(ADMINS_PATH + "/bob@domain.tld");
        when().delete(ADMINS_PATH + "/bob@domain.tld");

        when()
            .delete(ADMINS_PATH + "/bob@domain.tld")
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);
    }

    @Test
    void deleteAdminShouldRevokeAUserThatWasDeleted() throws Exception {
        when().put(TEMPLATES_PATH).then().statusCode(HttpStatus.NO_CONTENT_204);
        when().put(ADMINS_PATH + "/bob@domain.tld").then().statusCode(HttpStatus.NO_CONTENT_204);
        usersRepository.removeUser(BOB);
        assertThat(templatesAcl().getEntries())
            .containsKey(MailboxACL.EntryKey.createUserEntryKey(BOB));

        when()
            .delete(ADMINS_PATH + "/bob@domain.tld")
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        assertThat(templatesAcl().getEntries())
            .doesNotContainKey(MailboxACL.EntryKey.createUserEntryKey(BOB));
    }

    private MailboxSession ownerSession() {
        return mailboxManager.createSystemSession(OrganisationFolders.owner(DOMAIN));
    }

    private MailboxACL templatesAcl() throws Exception {
        return mailboxManager.listRights(OrganisationFolders.templates(DOMAIN), ownerSession());
    }

    private MailboxACL.Rfc4314Rights rightsOf(Username user) throws Exception {
        return templatesAcl().getEntries().get(MailboxACL.EntryKey.createUserEntryKey(user));
    }

    private List<MailboxPath> templatesMailboxes() {
        return templatesMailboxes(DOMAIN);
    }

    // Every mailbox of the owner in the namespace: MailboxManager::search does not list a namespace other than #private
    private List<MailboxPath> templatesMailboxes(Domain domain) {
        Username owner = OrganisationFolders.owner(domain);
        MailboxSession ownerSession = mailboxManager.createSystemSession(owner);
        return mailboxManager.getMapperFactory().getMailboxMapper(ownerSession)
            .findMailboxWithPathLike(MailboxQuery.builder()
                .namespace(OrganisationFolders.NAMESPACE())
                .user(owner)
                .matchesAllMailboxNames()
                .build()
                .asUserBound())
            .map(Mailbox::generateAssociatedPath)
            .collectList()
            .block();
    }
}
