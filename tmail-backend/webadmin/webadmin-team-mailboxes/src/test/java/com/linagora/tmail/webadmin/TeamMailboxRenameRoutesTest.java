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

package com.linagora.tmail.webadmin;

import static com.linagora.tmail.webadmin.TeamMailboxFixture.BOB;
import static com.linagora.tmail.webadmin.TeamMailboxFixture.TEAM_MAILBOX;
import static com.linagora.tmail.webadmin.TeamMailboxFixture.TEAM_MAILBOX_2;
import static com.linagora.tmail.webadmin.TeamMailboxFixture.TEAM_MAILBOX_DOMAIN;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.jetty.http.HttpStatus.BAD_REQUEST_400;
import static org.eclipse.jetty.http.HttpStatus.CONFLICT_409;
import static org.eclipse.jetty.http.HttpStatus.NOT_FOUND_404;
import static org.eclipse.jetty.http.HttpStatus.NO_CONTENT_204;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;

import org.apache.james.DefaultUserEntityValidator;
import org.apache.james.UserEntityValidator;
import org.apache.james.core.quota.QuotaCountLimit;
import org.apache.james.core.quota.QuotaCountUsage;
import org.apache.james.core.quota.QuotaSizeLimit;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.jmap.api.identity.IdentityCreationRequest;
import org.apache.james.jmap.api.model.Identity;
import org.apache.james.jmap.memory.identity.MemoryCustomIdentityDAO;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.SubscriptionManager;
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.CurrentQuotas;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.quota.CurrentQuotaManager;
import org.apache.james.mailbox.quota.MaxQuotaManager;
import org.apache.james.mailbox.store.StoreSubscriptionManager;
import org.apache.james.mime4j.dom.Message;
import org.apache.james.task.Task;
import org.apache.james.user.memory.MemoryUsersRepository;
import org.apache.james.webadmin.WebAdminServer;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.james.jmap.team.mailboxes.TeamMailboxIdentityRenamer;
import com.linagora.tmail.team.TMailQuotaRootResolver;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxMember;
import com.linagora.tmail.team.TeamMailboxRepositoryImpl;
import com.linagora.tmail.team.TeamMailboxUserEntityValidator;
import com.linagora.tmail.webadmin.quota.recompute.RecomputeQuotaTeamMailboxesService;

import io.restassured.RestAssured;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import scala.jdk.javaapi.OptionConverters;

class TeamMailboxRenameRoutesTest {
    private static final String BASE_PATH = "/domains/%s/team-mailboxes".formatted(TEAM_MAILBOX_DOMAIN.asString());
    private static final TeamMailbox RENAMED = OptionConverters.toJava(TeamMailbox.fromJava(TEAM_MAILBOX_DOMAIN, "communication")).orElseThrow();

    private WebAdminServer webAdminServer;
    private TeamMailboxRepositoryImpl teamMailboxRepository;
    private InMemoryMailboxManager mailboxManager;
    private MaxQuotaManager maxQuotaManager;
    private CurrentQuotaManager currentQuotaManager;
    private MemoryUsersRepository usersRepository;
    private RecomputeQuotaTeamMailboxesService recomputeQuotaService;
    private MemoryCustomIdentityDAO customIdentityDAO;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryIntegrationResources resources = InMemoryIntegrationResources.defaultResources();
        mailboxManager = resources.getMailboxManager();
        maxQuotaManager = resources.getMaxQuotaManager();
        currentQuotaManager = resources.getCurrentQuotaManager();
        SubscriptionManager subscriptionManager = new StoreSubscriptionManager(mailboxManager.getMapperFactory(),
            mailboxManager.getMapperFactory(), mailboxManager.getEventBus());
        teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager, subscriptionManager, mailboxManager.getMapperFactory(), Set.of());

        MemoryDomainList domainList = new MemoryDomainList(mock(DNSService.class));
        domainList.configure(DomainListConfiguration.DEFAULT);
        domainList.addDomain(TEAM_MAILBOX_DOMAIN);
        usersRepository = MemoryUsersRepository.withVirtualHosting(domainList);
        UserEntityValidator validator = UserEntityValidator.aggregate(
            new DefaultUserEntityValidator(usersRepository),
            new TeamMailboxUserEntityValidator(teamMailboxRepository));
        teamMailboxRepository.setValidator(validator);

        recomputeQuotaService = new RecomputeQuotaTeamMailboxesService(mailboxManager.getSessionProvider(),
            new TMailQuotaRootResolver(mailboxManager.getSessionProvider(), mailboxManager.getMapperFactory(), teamMailboxRepository),
            mailboxManager.getMapperFactory(), currentQuotaManager, teamMailboxRepository);
        customIdentityDAO = new MemoryCustomIdentityDAO(mailboxManager.getEventBus());
        TeamMailboxRenameService renameService = renameService(recomputeQuotaService);

        webAdminServer = WebAdminUtils.createWebAdminServer(new TeamMailboxRenameRoutes(renameService, new JsonTransformer())).start();
        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(webAdminServer)
            .setBasePath(BASE_PATH)
            .build();

        Mono.from(teamMailboxRepository.createTeamMailbox(TEAM_MAILBOX)).block();
    }

    @AfterEach
    void tearDown() {
        webAdminServer.destroy();
    }

    @Test
    void renameShouldReturnNoContent() {
        given()
            .post("/marketing/rename/communication")
        .then()
            .statusCode(NO_CONTENT_204);
    }

    @Test
    void renameShouldMoveTheTeamMailbox() {
        given()
            .post("/marketing/rename/communication");

        assertThat(Flux.from(teamMailboxRepository.listTeamMailboxes(TEAM_MAILBOX_DOMAIN)).collectList().block())
            .containsOnly(RENAMED);
    }

    @Test
    void renameShouldKeepTheMembers() {
        Mono.from(teamMailboxRepository.addMember(TEAM_MAILBOX, TeamMailboxMember.asManager(BOB))).block();

        given()
            .post("/marketing/rename/communication");

        assertThat(Flux.from(teamMailboxRepository.listMembers(RENAMED)).collectList().block())
            .containsOnly(TeamMailboxMember.asManager(BOB));
    }

    @Test
    void renameShouldKeepTheMessages() throws Exception {
        appendMessageTo(TEAM_MAILBOX);

        given()
            .post("/marketing/rename/communication");

        MailboxSession session = mailboxManager.createSystemSession(RENAMED.owner());
        assertThat(mailboxManager.getMailbox(RENAMED.inboxPath(), session).getMessageCount(session))
            .isEqualTo(1);
    }

    @Test
    void renameShouldMoveTheQuotaLimits() throws Exception {
        maxQuotaManager.setMaxMessage(TEAM_MAILBOX.quotaRoot(), QuotaCountLimit.count(10));
        maxQuotaManager.setMaxStorage(TEAM_MAILBOX.quotaRoot(), QuotaSizeLimit.size(1000));

        given()
            .post("/marketing/rename/communication");

        assertThat(maxQuotaManager.getMaxMessage(RENAMED.quotaRoot())).contains(QuotaCountLimit.count(10));
        assertThat(maxQuotaManager.getMaxStorage(RENAMED.quotaRoot())).contains(QuotaSizeLimit.size(1000));
        assertThat(maxQuotaManager.getMaxMessage(TEAM_MAILBOX.quotaRoot())).isEqualTo(Optional.empty());
        assertThat(maxQuotaManager.getMaxStorage(TEAM_MAILBOX.quotaRoot())).isEqualTo(Optional.empty());
    }

    @Test
    void renameShouldMoveTheCurrentQuotas() throws Exception {
        appendMessageTo(TEAM_MAILBOX);
        recomputeQuotaService.recompute(TEAM_MAILBOX, new RecomputeQuotaTeamMailboxesService.Context()).block();
        CurrentQuotas usage = Mono.from(currentQuotaManager.getCurrentQuotas(TEAM_MAILBOX.quotaRoot())).block();

        given()
            .post("/marketing/rename/communication")
        .then()
            .statusCode(NO_CONTENT_204);

        assertThat(Mono.from(currentQuotaManager.getCurrentQuotas(RENAMED.quotaRoot())).block())
            .isEqualTo(usage);
        assertThat(Mono.from(currentQuotaManager.getCurrentQuotas(TEAM_MAILBOX.quotaRoot())).block())
            .isEqualTo(CurrentQuotas.emptyQuotas());
    }

    @Test
    void renameShouldNotInheritTheQuotaLimitsLeftOnTheNewName() throws Exception {
        maxQuotaManager.setMaxMessage(RENAMED.quotaRoot(), QuotaCountLimit.count(10));
        maxQuotaManager.setMaxStorage(RENAMED.quotaRoot(), QuotaSizeLimit.size(1000));

        given()
            .post("/marketing/rename/communication");

        assertThat(maxQuotaManager.getMaxMessage(RENAMED.quotaRoot())).isEqualTo(Optional.empty());
        assertThat(maxQuotaManager.getMaxStorage(RENAMED.quotaRoot())).isEqualTo(Optional.empty());
    }

    @Test
    void renameShouldCountTheCurrentQuotasOfCustomFolders() throws Exception {
        MailboxSession session = mailboxManager.createSystemSession(TEAM_MAILBOX.owner());
        mailboxManager.createMailbox(TEAM_MAILBOX.mailboxPath("custom"), session);
        appendMessageTo(TEAM_MAILBOX.mailboxPath("custom"), session);

        given()
            .post("/marketing/rename/communication")
        .then()
            .statusCode(NO_CONTENT_204);

        assertThat(Mono.from(currentQuotaManager.getCurrentQuotas(RENAMED.quotaRoot())).block().count())
            .isEqualTo(QuotaCountUsage.count(1));
    }

    @Test
    void renameShouldMoveTheIdentitiesWhenTheQuotaRecomputationFails() {
        Mono.from(teamMailboxRepository.addMember(TEAM_MAILBOX, TeamMailboxMember.asMember(BOB))).block();
        Identity identity = Mono.from(customIdentityDAO.save(BOB, IdentityCreationRequest.fromJava(TEAM_MAILBOX.asMailAddress(),
            Optional.of("Marketing team"), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()))).block();
        RecomputeQuotaTeamMailboxesService failingRecomputeQuotaService = mock(RecomputeQuotaTeamMailboxesService.class);
        when(failingRecomputeQuotaService.recompute(any(TeamMailbox.class), any())).thenReturn(Mono.just(Task.Result.PARTIAL));

        renameService(failingRecomputeQuotaService).rename(TEAM_MAILBOX, RENAMED).block();

        assertThat(Flux.from(customIdentityDAO.list(BOB)).map(Identity::email).collectList().block())
            .containsOnly(RENAMED.asMailAddress());
        assertThat(Flux.from(customIdentityDAO.list(BOB)).map(Identity::id).collectList().block())
            .containsOnly(identity.id());
    }

    @Test
    void renameShouldReturnNotFoundWhenTheTeamMailboxDoesNotExist() {
        given()
            .post("/notfound/rename/communication")
        .then()
            .statusCode(NOT_FOUND_404)
            .body("message", is("The requested team mailbox does not exists"));
    }

    @Test
    void renameShouldReturnConflictWhenATeamMailboxHasTheNewName() {
        Mono.from(teamMailboxRepository.createTeamMailbox(TEAM_MAILBOX_2)).block();

        given()
            .post("/marketing/rename/sale")
        .then()
            .statusCode(CONFLICT_409);

        assertThat(Flux.from(teamMailboxRepository.listTeamMailboxes(TEAM_MAILBOX_DOMAIN)).collectList().block())
            .containsOnly(TEAM_MAILBOX, TEAM_MAILBOX_2);
    }

    @Test
    void renameShouldReturnConflictWhenAUserHasTheNewName() throws Exception {
        usersRepository.addUser(BOB, "secret");

        given()
            .post("/marketing/rename/bob")
        .then()
            .statusCode(CONFLICT_409);
    }

    @Test
    void renameShouldReturnBadRequestWhenTheNewNameIsInvalid() {
        given()
            .post("/marketing/rename/invalid.name")
        .then()
            .statusCode(BAD_REQUEST_400);
    }

    @Test
    void renameShouldReturnBadRequestWhenTheNewNameIsReserved() {
        given()
            .post("/marketing/rename/team-mailbox")
        .then()
            .statusCode(BAD_REQUEST_400);
    }

    private TeamMailboxRenameService renameService(RecomputeQuotaTeamMailboxesService recomputeQuotaService) {
        return new TeamMailboxRenameService(teamMailboxRepository, maxQuotaManager, currentQuotaManager, recomputeQuotaService,
            new TeamMailboxIdentityRenamer(customIdentityDAO, mailboxManager));
    }

    private void appendMessageTo(TeamMailbox teamMailbox) throws Exception {
        appendMessageTo(teamMailbox.inboxPath(), mailboxManager.createSystemSession(teamMailbox.owner()));
    }

    private void appendMessageTo(MailboxPath path, MailboxSession session) throws Exception {
        mailboxManager.getMailbox(path, session)
            .appendMessage(MessageManager.AppendCommand.from(Message.Builder.of()
                .setTo("bob@linagora.com")
                .setBody("This is a message", StandardCharsets.UTF_8)), session);
    }
}
