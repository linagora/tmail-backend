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

package com.linagora.tmail.integration.distributed;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.Iterator;
import java.util.UUID;

import jakarta.inject.Inject;
import jakarta.mail.Flags;

import org.apache.james.GuiceJamesServer;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageUid;
import org.apache.james.mailbox.exception.MailboxException;
import org.apache.james.mailbox.model.ComposedMessageId;
import org.apache.james.mailbox.model.FetchGroup;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.MessageRange;
import org.apache.james.mailbox.model.MessageResult;
import org.apache.james.modules.MailboxProbeImpl;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.GuiceProbe;
import org.apache.james.utils.WebAdminGuiceProbe;
import org.apache.james.vault.VaultConfiguration;
import org.apache.james.vault.search.Query;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.routes.TasksRoutes;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionFactory;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.google.common.collect.ImmutableList;
import com.linagora.tmail.integration.probe.TmailBlobStoreDeletedMessageVaultProbe;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxProbe;
import com.linagora.tmail.webadmin.vault.TeamMailboxDeletedMessagesVaultRoutes;

import io.restassured.RestAssured;
import reactor.core.publisher.Flux;
import scala.jdk.javaapi.OptionConverters;

abstract class DistributedTeamMailboxDeletedMessageVaultIntegrationContract {

    static class MailboxMessageCountProbe implements GuiceProbe {
        private final MailboxManager mailboxManager;

        @Inject
        public MailboxMessageCountProbe(MailboxManager mailboxManager) {
            this.mailboxManager = mailboxManager;
        }

        public long getMessageCount(MailboxPath path) {
            try {
                MailboxSession session = mailboxManager.createSystemSession(path.getUser());
                return mailboxManager.getMailbox(path, session).getMessageCount(session);
            } catch (MailboxException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private static final String PASSWORD = "secret";
    private static final String PERSONAL_BOX = "Archive";
    private static final String TEAM_FOLDER = "Projects";
    private static final ConditionFactory WAIT_AT_MOST_ONE_MINUTE = Awaitility.await()
        .pollInterval(Duration.ofMillis(100))
        .atMost(Duration.ofMinutes(1));
    private static final byte[] MESSAGE_CONTENT = "Subject: deleted mail\r\n\r\ndeleted body".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SECOND_MESSAGE_CONTENT = "Subject: deleted mail 2\r\n\r\ndeleted body 2".getBytes(StandardCharsets.UTF_8);

    private static class TestContext {
        private final Domain domain;
        private final Username andre;
        private final Username bob;
        private final TeamMailbox teamMailbox;
        private final String teamMailboxAddress;

        private TestContext(Domain domain, Username andre, Username bob, TeamMailbox teamMailbox) {
            this.domain = domain;
            this.andre = andre;
            this.bob = bob;
            this.teamMailbox = teamMailbox;
            this.teamMailboxAddress = teamMailbox.asString();
        }

        private static TestContext create() {
            Domain domain = Domain.of("team-vault-" + UUID.randomUUID() + ".linagora.com");
            Username andre = Username.fromLocalPartWithDomain("andre", domain);
            Username bob = Username.fromLocalPartWithDomain("bob", domain);
            TeamMailbox teamMailbox = OptionConverters.toJava(TeamMailbox.fromJava(domain, "marketing")).orElseThrow();
            return new TestContext(domain, andre, bob, teamMailbox);
        }
    }

    private record CopiedTeamMessage(ComposedMessageId teamMessage, MessageUid personalCopyUid) {
    }

    private TestContext context;
    private Username andre;
    private Username bob;
    private TeamMailbox teamMailbox;
    private String teamMailboxAddress;
    private GuiceJamesServer server;
    private MailboxProbeImpl mailboxProbe;
    private TmailBlobStoreDeletedMessageVaultProbe vaultProbe;

    @BeforeEach
    void setUp(GuiceJamesServer server) throws Exception {
        context = TestContext.create();
        andre = context.andre;
        bob = context.bob;
        teamMailbox = context.teamMailbox;
        teamMailboxAddress = context.teamMailboxAddress;
        this.server = server;
        mailboxProbe = server.getProbe(MailboxProbeImpl.class);
        vaultProbe = server.getProbe(TmailBlobStoreDeletedMessageVaultProbe.class);
        server.getProbe(DataProbeImpl.class).addDomain(context.domain.asString());
        server.getProbe(DataProbeImpl.class).addUser(context.andre.asString(), PASSWORD);
        server.getProbe(DataProbeImpl.class).addUser(context.bob.asString(), PASSWORD);
        server.getProbe(TeamMailboxProbe.class).create(context.teamMailbox);

        RestAssured.requestSpecification = WebAdminUtils
            .buildRequestSpecification(server.getProbe(WebAdminGuiceProbe.class).getWebAdminPort())
            .setBasePath(TeamMailboxDeletedMessagesVaultRoutes.ROOT_PATH)
            .build();
    }

    @AfterEach
    void resetRestAssured() {
        RestAssured.reset();
    }

    @Test
    void restoreEndpointShouldBeExposed() {
        given()
            .queryParam("action", "restore")
        .when()
            .post("/" + teamMailboxAddress)
        .then()
            .statusCode(HttpStatus.CREATED_201)
            .contentType(JSON)
            .body("taskId", notNullValue());
    }

    @Test
    void restoreTaskShouldRestoreVaultedMessagesToTeamMailboxRestoreFolder() throws Exception {
        ComposedMessageId composedMessageId = appendMessage(teamMailbox.inboxPath(), MESSAGE_CONTENT);

        mailboxProbe.deleteMessage(
            ImmutableList.of(composedMessageId.getUid()),
            teamMailbox.inboxPath(),
            teamMailbox.owner());

        WAIT_AT_MOST_ONE_MINUTE
            .until(() -> vaultCount(teamMailbox.self()) > 0);

        String taskId = given()
            .queryParam("action", "restore")
        .when()
            .post("/" + teamMailboxAddress)
            .jsonPath().get("taskId");

        given()
            .basePath(TasksRoutes.BASE)
        .when()
            .get(taskId + "/await")
        .then()
            .statusCode(HttpStatus.OK_200)
            .body("status", is("completed"))
            .body("type", is("team-mailbox-deleted-messages-restore"))
            .body("additionalInformation.teamMailboxAddress", is(teamMailboxAddress))
            .body("additionalInformation.successfulRestoreCount", is(1))
            .body("additionalInformation.errorRestoreCount", is(0));

        MailboxPath restorePath = teamMailbox.mailboxPath(VaultConfiguration.DEFAULT.getRestoreLocation());
        assertThat(server.getProbe(MailboxMessageCountProbe.class).getMessageCount(restorePath))
            .isEqualTo(1);
    }

    @Test
    void expungeMessageShouldAppendToTeamMailboxVaultWhenMemberStillHasAnotherReference() throws Exception {
        // GIVEN a team mailbox member holding a copy of a team mailbox message in a personal mailbox
        CopiedTeamMessage copiedMessage = givenMemberWithPersonalCopyOfTeamMessage(teamMailbox.inboxPath());

        // WHEN the member expunges the message from the team mailbox
        mailboxProbe.deleteMessage(ImmutableList.of(copiedMessage.teamMessage().getUid()), teamMailbox.inboxPath(), bob);

        // THEN the message is appended to the team mailbox vault and not to the member personal vault
        awaitVaultCount(teamMailbox.self(), 1);
        assertThat(vaultCount(bob)).isZero();
    }

    @Test
    void expungeMessageShouldNotAppendToMemberPersonalVault() throws Exception {
        // GIVEN a team mailbox member
        addMember(bob);

        // AND a team mailbox message
        ComposedMessageId teamMessage = appendMessage(teamMailbox.inboxPath(), MESSAGE_CONTENT);

        // WHEN the member expunges the message from the team mailbox
        mailboxProbe.deleteMessage(ImmutableList.of(teamMessage.getUid()), teamMailbox.inboxPath(), bob);

        // THEN the message is not appended to the member personal vault
        awaitVaultCount(teamMailbox.self(), 1);
        assertThat(vaultCount(bob)).isZero();
    }

    @Test
    void mailboxDeletionShouldAppendDeletedMessagesToTeamMailboxVault() throws Exception {
        MailboxPath teamFolderPath = teamMailbox.mailboxPath(TEAM_FOLDER);

        // GIVEN a team mailbox folder
        mailboxProbe.createMailbox(teamFolderPath);

        // AND two messages in that folder
        appendMessage(teamFolderPath, MESSAGE_CONTENT);
        appendMessage(teamFolderPath, SECOND_MESSAGE_CONTENT);

        // WHEN the team mailbox folder is deleted
        deleteMailbox(teamFolderPath);

        // THEN both messages are appended to the team mailbox vault
        awaitVaultCount(teamMailbox.self(), 2);
    }

    @Test
    void mailboxDeletionShouldAppendToTeamMailboxVaultWhenMemberStillHasAnotherReference() throws Exception {
        MailboxPath teamFolderPath = teamMailbox.mailboxPath(TEAM_FOLDER);

        // GIVEN a team mailbox folder
        mailboxProbe.createMailbox(teamFolderPath);

        // AND a team mailbox member holding a copy of a team mailbox folder message in a personal mailbox
        givenMemberWithPersonalCopyOfTeamMessage(teamFolderPath);

        // WHEN the team mailbox folder is deleted
        deleteMailbox(teamFolderPath);

        // THEN the message is appended to the team mailbox vault and not to the member personal vault
        awaitVaultCount(teamMailbox.self(), 1);
        assertThat(vaultCount(bob)).isZero();
    }

    @Test
    void personalDeleteShouldNotAppendToMemberVaultWhileTeamMailboxReferenceStillExists() throws Exception {
        // GIVEN a team mailbox member holding a copy of a team mailbox message in a personal mailbox
        CopiedTeamMessage copiedMessage = givenMemberWithPersonalCopyOfTeamMessage(teamMailbox.inboxPath());

        // WHEN the member deletes the copied personal message while the team mailbox still contains it
        deletePersonalCopy(copiedMessage);

        // THEN the member personal vault remains empty
        awaitVaultCount(bob, 0);

        // AND the team mailbox vault remains empty
        awaitVaultCount(teamMailbox.self(), 0);
    }

    @Test
    void personalDeleteShouldAppendToMemberVaultWhenTeamMailboxReferenceNoLongerExists() throws Exception {
        // GIVEN a team mailbox member holding a copy of a team mailbox message in a personal mailbox
        CopiedTeamMessage copiedMessage = givenMemberWithPersonalCopyOfTeamMessage(teamMailbox.inboxPath());

        // AND the team mailbox reference is deleted first
        mailboxProbe.deleteMessage(ImmutableList.of(copiedMessage.teamMessage().getUid()), teamMailbox.inboxPath(), teamMailbox.owner());
        awaitVaultCount(teamMailbox.self(), 1);

        // WHEN the member deletes the copied personal message later
        deletePersonalCopy(copiedMessage);

        // THEN the copied message is appended to the member personal vault
        awaitVaultCount(teamMailbox.self(), 1);
        // AND team mailbox vault remains the same
        awaitVaultCount(bob, 1);
    }

    @Test
    void personalDeleteShouldAppendToMemberVaultAfterMembershipRevocationWhileTeamMailboxMessageStillExists() throws Exception {
        // GIVEN a team mailbox member holding a copy of a team mailbox message in a personal mailbox
        CopiedTeamMessage copiedMessage = givenMemberWithPersonalCopyOfTeamMessage(teamMailbox.inboxPath());

        // AND the copied-message owner is removed from the team mailbox membership while the team mailbox still keeps the message
        server.getProbe(TeamMailboxProbe.class).removeMember(teamMailbox, bob);

        // WHEN that user deletes the copied personal message
        deletePersonalCopy(copiedMessage);

        // THEN the user personal DMV contains the message
        awaitVaultCount(bob, 1);

        // AND the team mailbox vault remains empty because the team mailbox message still exists
        awaitVaultCount(teamMailbox.self(), 0);
    }

    @Test
    void managerAndMemberShouldBehaveTheSameForTeamMailboxDmvRouting() throws Exception {
        // GIVEN a team mailbox manager and a regular member
        server.getProbe(TeamMailboxProbe.class).addManager(teamMailbox, andre);
        addMember(bob);

        // AND two messages in the team mailbox
        ComposedMessageId message1 = appendMessage(teamMailbox.inboxPath(), MESSAGE_CONTENT);
        ComposedMessageId message2 = appendMessage(teamMailbox.inboxPath(), SECOND_MESSAGE_CONTENT);

        // WHEN the manager deletes one message from the team mailbox
        mailboxProbe.deleteMessage(ImmutableList.of(message1.getUid()), teamMailbox.inboxPath(), andre);

        // AND the regular member deletes another message from the team mailbox
        mailboxProbe.deleteMessage(ImmutableList.of(message2.getUid()), teamMailbox.inboxPath(), bob);

        // THEN both deleted messages are appended under the team mailbox identity
        awaitVaultCount(teamMailbox.self(), 2);

        // AND neither personal DMV contains the deleted messages
        awaitVaultCount(andre, 0);
        awaitVaultCount(bob, 0);
    }

    private CopiedTeamMessage givenMemberWithPersonalCopyOfTeamMessage(MailboxPath teamPath) throws Exception {
        MailboxPath personalBox = MailboxPath.forUser(bob, PERSONAL_BOX);
        addMember(bob);
        mailboxProbe.createMailbox(personalBox);

        ComposedMessageId teamMessage = appendMessage(teamPath, MESSAGE_CONTENT);
        mailboxProbe.copy(bob, teamPath, personalBox, teamMessage.getUid());
        MailboxManager mailboxManager = server.getProbe(DistributedPopulateKeywordEmailQueryViewTaskIntegrationTest.MailboxManagerProbe.class).getMailboxManager();
        return new CopiedTeamMessage(teamMessage, findFirstMessageUid(mailboxManager, bob, personalBox));
    }

    private void deletePersonalCopy(CopiedTeamMessage copiedMessage) throws Exception {
        mailboxProbe.deleteMessage(ImmutableList.of(copiedMessage.personalCopyUid()), MailboxPath.forUser(bob, PERSONAL_BOX), bob);
    }

    private void deleteMailbox(MailboxPath mailboxPath) {
        mailboxProbe.deleteMailbox(mailboxPath.getNamespace(), mailboxPath.getUser().asString(), mailboxPath.getName());
    }

    private void addMember(Username username) {
        server.getProbe(TeamMailboxProbe.class).addMember(teamMailbox, username);
    }

    private ComposedMessageId appendMessage(MailboxPath mailboxPath, byte[] content) throws Exception {
        return mailboxProbe.appendMessage(
            teamMailbox.owner().asString(),
            mailboxPath,
            new ByteArrayInputStream(content),
            new Date(),
            false,
            new Flags());
    }

    private long vaultCount(Username username) {
        return Flux.from(vaultProbe.getVault().search(username, Query.ALL))
            .count()
            .block();
    }

    private void awaitVaultCount(Username username, long expectedCount) {
        WAIT_AT_MOST_ONE_MINUTE
            .untilAsserted(() -> assertThat(vaultCount(username)).isEqualTo(expectedCount));
    }

    private MessageUid findFirstMessageUid(MailboxManager mailboxManager, Username username, MailboxPath mailboxPath) throws Exception {
        MailboxSession session = mailboxManager.createSystemSession(username);
        Iterator<MessageResult> messages = mailboxManager.getMailbox(mailboxPath, session)
            .getMessages(MessageRange.all(), FetchGroup.MINIMAL, session);

        assertThat(messages.hasNext()).isTrue();
        return messages.next().getUid();
    }
}
