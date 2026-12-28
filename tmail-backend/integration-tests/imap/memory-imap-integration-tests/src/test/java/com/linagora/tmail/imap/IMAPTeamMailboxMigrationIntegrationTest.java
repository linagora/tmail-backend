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

package com.linagora.tmail.imap;

import static org.apache.james.data.UsersRepositoryModuleChooser.Implementation.DEFAULT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerBuilder;
import org.apache.james.JamesServerExtension;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mime4j.dom.Message;
import org.apache.james.modules.MailboxProbeImpl;
import org.apache.james.modules.protocols.ImapGuiceProbe;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.GuiceProbe;
import org.apache.james.utils.TestIMAPClient;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.github.fge.lambdas.Throwing;
import com.google.common.collect.ImmutableList;
import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.encrypted.MailboxManagerClassProbe;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.organisation.OrganisationFolders;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxName;
import com.linagora.tmail.team.TeamMailboxProbe;

class IMAPTeamMailboxMigrationIntegrationTest {
    static final String DOMAIN = "domain.tld";
    static final Username MINISTER = Username.of("minister@" + DOMAIN);
    static final Username OTHER = Username.of("other@" + DOMAIN);
    static final Username MANAGER = Username.of("manager@" + DOMAIN);
    static final Username READER = Username.of("reader@" + DOMAIN);
    static final Username ADMIN = Username.of("admin@" + DOMAIN);
    static final Username IMAP_ADMIN = Username.of("imapadmin@" + DOMAIN);
    static final String MINISTER_PASSWORD = "secret";
    static final String OTHER_PASSWORD = "secret";
    static final String MANAGER_PASSWORD = "secret";
    static final String READER_PASSWORD = "secret";
    static final String ADMIN_PASSWORD = "secret";
    static final String IMAP_ADMIN_PASSWORD = "secret";
    static final String IMAP_HOST = "127.0.0.1";
    static int imapPort;
    static final Pattern MY_RIGHTS_RESPONSE = Pattern.compile("\\* MYRIGHTS \"[^\"]*\" \"([^\"]*)\"");
    static final TeamMailbox MARKETING_TEAM_MAILBOX = TeamMailbox.apply(Domain.of(DOMAIN),
        TeamMailboxName.fromString("marketing").toOption().get());

    @RegisterExtension
    static JamesServerExtension jamesServerExtension = new JamesServerBuilder<MemoryConfiguration>(tmpDir ->
        MemoryConfiguration.builder()
            .workingDirectory(tmpDir)
            .configurationFromClasspath()
            .usersRepository(DEFAULT)
            .build())
        .server(configuration -> MemoryServer.createServer(configuration)
            .overrideWith(binder -> Multibinder.newSetBinder(binder, GuiceProbe.class)
                .addBinding().to(MailboxManagerClassProbe.class))
            .overrideWith(binder -> Multibinder.newSetBinder(binder, GuiceProbe.class)
                .addBinding().to(TeamMailboxProbe.class)))
        .build();

    @RegisterExtension
    TestIMAPClient testIMAPClient = new TestIMAPClient();

    @BeforeEach
    void setup(GuiceJamesServer server) throws Exception {
        server.getProbe(DataProbeImpl.class).fluent()
            .addDomain(DOMAIN)
            .addUser(MINISTER.asString(), MINISTER_PASSWORD)
            .addUser(OTHER.asString(), OTHER_PASSWORD)
            .addUser(MANAGER.asString(), MANAGER_PASSWORD)
            .addUser(READER.asString(), READER_PASSWORD)
            .addUser(ADMIN.asString(), ADMIN_PASSWORD)
            .addUser(IMAP_ADMIN.asString(), IMAP_ADMIN_PASSWORD);

        MailboxProbeImpl mailboxProbe = server.getProbe(MailboxProbeImpl.class);
        mailboxProbe.createMailbox(MailboxPath.inbox(MINISTER));

        server.getProbe(TeamMailboxProbe.class)
            .create(MARKETING_TEAM_MAILBOX)
            .addMember(MARKETING_TEAM_MAILBOX, MINISTER)
            .addManager(MARKETING_TEAM_MAILBOX, MANAGER)
            .addReader(MARKETING_TEAM_MAILBOX, READER);

        mailboxProbe.appendMessage(MINISTER.asString(), MARKETING_TEAM_MAILBOX.mailboxPath("INBOX"),
            MessageManager.AppendCommand.from(Message.Builder.of()
                .setSubject("Mail in marketing team mailbox")
                .setBody("This is content of the team mailbox", StandardCharsets.UTF_8)
                .build()));

        imapPort = server.getProbe(ImapGuiceProbe.class).getImapPort();
    }

    private Username scopedLogin(Username member) {
        return Username.fromLocalPartWithDomain(member.getLocalPart() + "+marketing", DOMAIN);
    }

    /**
     * The rights the scoped session holds on the designated team mailbox folder, as reported by MYRIGHTS.
     */
    private String myRights(TestIMAPClient imapClient, String mailbox) throws IOException {
        String response = imapClient.sendCommand("MYRIGHTS \"" + mailbox + "\"");
        Matcher matcher = MY_RIGHTS_RESPONSE.matcher(response);
        assertThat(matcher.find()).describedAs("MYRIGHTS untagged response in [%s]", response).isTrue();
        return matcher.group(1);
    }

    private Username delegatedLogin(Username delegate, String authorizationLocalPart) {
        return Username.fromLocalPartWithDomain(delegate.getLocalPart() + "+" + authorizationLocalPart, DOMAIN);
    }

    @Test
    void memberShouldLoginWhenScopedToTeamMailbox() throws Exception {
        assertThat(testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD)
            .sendCommand("NOOP"))
            .contains("OK NOOP completed");
    }

    @Test
    void listShouldPresentTeamMailboxLayoutAsRoot() throws Exception {
        assertThat(testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD)
            .sendCommand("LIST \"\" \"*\""))
            .contains("* LIST (\\HasNoChildren) \".\" \"INBOX\"")
            .contains("* LIST (\\HasNoChildren) \".\" \"Sent\"")
            .doesNotContain("#TeamMailbox");
    }

    @Test
    void organisationFolderListedByLsubShouldBeSelectable(GuiceJamesServer server) throws Exception {
        server.getProbe(MailboxProbeImpl.class).createMailbox(OrganisationFolders.templates(Domain.of(DOMAIN)));
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);

        assertThat(imapClient.sendCommand("LSUB \"\" \"*\""))
            .contains("\"#OrganisationFolders.Templates\"");
        assertThat(imapClient.sendCommand("SELECT \"#OrganisationFolders.Templates\""))
            .contains("[READ-ONLY]");
    }

    @Test
    void selectAndFetchShouldReturnTeamMailboxMessage() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);

        assertThat(imapClient.sendCommand("SELECT INBOX"))
            .contains("SELECT completed");

        assertThat(imapClient.sendCommand("FETCH 1 BODY[TEXT]"))
            .contains("This is content of the team mailbox");
    }

    @Test
    void listShouldMatchTheReferenceNameItself() throws Exception {
        assertThat(testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD)
            .sendCommand("LIST \"Sent\" \"*\""))
            .contains("* LIST (\\HasNoChildren) \".\" \"Sent\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"R&-D", "O&APk- &- quand"})
    void listShouldFindAScopedFolderByItsModifiedUtf7Name(String folder) throws Exception {
        testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);
        testIMAPClient.sendCommand("CREATE \"" + folder + "\"");
        testIMAPClient.sendCommand("CREATE \"" + folder + ".2024\"");

        assertThat(testIMAPClient.sendCommand("LIST \"\" \"" + folder + "\""))
            .contains("\"" + folder + "\"");
        assertThat(testIMAPClient.sendCommand("LIST \"" + folder + ".\" \"%\""))
            .contains("\"" + folder + ".2024\"");
    }

    @Test
    void selectShouldBeCaseInsensitiveOnInbox() throws Exception {
        assertThat(testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD)
            .sendCommand("SELECT inbox"))
            .contains("SELECT completed");
    }

    @Test
    void statusShouldReturnTeamMailboxInboxCounter() throws Exception {
        assertThat(testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD)
            .sendCommand("STATUS \"INBOX\" (MESSAGES)"))
            .contains("* STATUS \"INBOX\" (MESSAGES 1)");
    }

    @Test
    void namespaceShouldNotLeakTeamMailboxPrefix() throws Exception {
        assertThat(testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD)
            .sendCommand("NAMESPACE"))
            .doesNotContain("#TeamMailbox")
            .doesNotContain("#private");
    }

    @Test
    void storeShouldUpdateTeamMailboxMessageFlags() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);
        imapClient.sendCommand("SELECT INBOX");

        assertThat(imapClient.sendCommand("STORE 1 +FLAGS (\\Seen)"))
            .contains("\\Seen")
            .contains("STORE completed");
    }

    @Test
    void copyShouldTargetTeamMailboxSubtree() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);
        imapClient.sendCommand("SELECT INBOX");

        assertThat(imapClient.sendCommand("COPY 1 Sent"))
            .contains("COPY completed");
        assertThat(imapClient.sendCommand("STATUS \"Sent\" (MESSAGES)"))
            .contains("* STATUS \"Sent\" (MESSAGES 1)");
    }

    @Test
    void moveShouldTargetTeamMailboxSubtree() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);
        imapClient.sendCommand("SELECT INBOX");

        assertThat(imapClient.sendCommand("MOVE 1 Sent"))
            .contains("MOVE completed");
        assertThat(imapClient.sendCommand("STATUS \"Sent\" (MESSAGES)"))
            .contains("* STATUS \"Sent\" (MESSAGES 1)");
        assertThat(imapClient.sendCommand("STATUS \"INBOX\" (MESSAGES)"))
            .contains("* STATUS \"INBOX\" (MESSAGES 0)");
    }

    @Test
    void expungeShouldOperateOnTeamMailbox() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);
        imapClient.sendCommand("SELECT INBOX");
        imapClient.sendCommand("STORE 1 +FLAGS (\\Deleted)");

        assertThat(imapClient.sendCommand("EXPUNGE"))
            .contains("EXPUNGE completed");
        assertThat(imapClient.sendCommand("STATUS \"INBOX\" (MESSAGES)"))
            .contains("* STATUS \"INBOX\" (MESSAGES 0)");
    }

    @Test
    void nonMemberShouldFailToLoginScopedToTeamMailbox() {
        assertThatThrownBy(() -> testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(OTHER), OTHER_PASSWORD))
            .hasMessage("Login failed");
    }

    @Test
    void adminShouldLoginWhenScopedToTeamMailboxHeIsNotMemberOf() throws Exception {
        assertThat(testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(ADMIN), ADMIN_PASSWORD)
            .sendCommand("NOOP"))
            .contains("OK NOOP completed");
    }

    @Test
    void adminShouldAccessTeamMailboxMessageWhenScoped() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(ADMIN), ADMIN_PASSWORD);

        assertThat(imapClient.sendCommand("LIST \"\" \"*\""))
            .contains("* LIST (\\HasNoChildren) \".\" \"INBOX\"")
            .doesNotContain("#TeamMailbox");
        assertThat(imapClient.sendCommand("SELECT INBOX"))
            .contains("SELECT completed");
        assertThat(imapClient.sendCommand("FETCH 1 BODY[TEXT]"))
            .contains("This is content of the team mailbox");
    }

    @Test
    void adminShouldKeepDelegatingOntoRegularUserWhoseNameParsesAsATeamMailboxName() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(delegatedLogin(ADMIN, OTHER.getLocalPart()), ADMIN_PASSWORD);

        assertThat(imapClient.sendCommand("STATUS \"INBOX\" (MESSAGES)"))
            .contains("* STATUS \"INBOX\" (MESSAGES 0)");
    }

    @Test
    void imapConfiguredAdminShouldLoginWhenScopedToTeamMailboxHeIsNotMemberOf() throws Exception {
        assertThat(testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(IMAP_ADMIN), IMAP_ADMIN_PASSWORD)
            .sendCommand("NOOP"))
            .contains("OK NOOP completed");
    }

    @Test
    void imapConfiguredAdminShouldAccessTeamMailboxMessageWhenScoped() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(IMAP_ADMIN), IMAP_ADMIN_PASSWORD);

        assertThat(imapClient.sendCommand("LIST \"\" \"*\""))
            .contains("* LIST (\\HasNoChildren) \".\" \"INBOX\"")
            .doesNotContain("#TeamMailbox");
        assertThat(imapClient.sendCommand("SELECT INBOX"))
            .contains("SELECT completed");
        assertThat(imapClient.sendCommand("FETCH 1 BODY[TEXT]"))
            .contains("This is content of the team mailbox");
    }

    @Test
    void memberShouldNotBeGrantedAdministerRightOnTeamMailbox() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);

        assertThat(myRights(imapClient, "INBOX")).doesNotContain("a");
    }

    @Test
    void memberShouldNotBeAllowedToSetAclOnTeamMailbox() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD);

        assertThat(imapClient.sendCommand("SETACL \"INBOX\" \"" + OTHER.asString() + "\" lr"))
            .contains("NO SETACL You need the Administer right to perform command SETACL on mailbox INBOX.");
    }

    /**
     * The two ways a reader opens a session scoped to the team mailbox: both must apply the rights of the reader.
     */
    enum LoginMethod {
        LOGIN {
            @Override
            TestIMAPClient login(TestIMAPClient client, Username username, String password) throws Exception {
                return client.login(username, password);
            }
        },
        AUTHENTICATE_PLAIN {
            @Override
            TestIMAPClient login(TestIMAPClient client, Username username, String password) throws Exception {
                return client.authenticatePlain(username.asString(), password);
            }
        };

        abstract TestIMAPClient login(TestIMAPClient client, Username username, String password) throws Exception;
    }

    private TestIMAPClient readerSession(LoginMethod loginMethod) throws Exception {
        return loginMethod.login(testIMAPClient.connect(IMAP_HOST, imapPort), scopedLogin(READER), READER_PASSWORD);
    }

    /**
     * The reply to a command, a tagged NO included: the client throws upon it.
     */
    private String reply(TestIMAPClient imapClient, String command) {
        try {
            return imapClient.sendCommand(command);
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    private String messageCount(TestIMAPClient imapClient, String mailbox) throws IOException {
        return imapClient.sendCommand("STATUS \"" + mailbox + "\" (MESSAGES)");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerSessionShouldOnlyHoldTheReaderRights(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);

        SoftAssertions.assertSoftly(softly -> {
            for (String mailbox : ImmutableList.of("INBOX", "Sent", "Drafts", "Trash", "Outbox", "Templates")) {
                softly.assertThat(Throwing.supplier(() -> myRights(imapClient, mailbox)).get())
                    .as(mailbox)
                    .isEqualTo("lr");
            }
        });
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldOnlyHoldTheReaderRightsOnFoldersCreatedByMembers(LoginMethod loginMethod) throws Exception {
        TestIMAPClient memberClient = new TestIMAPClient();
        memberClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MINISTER), MINISTER_PASSWORD)
            .sendCommand("CREATE custom");

        TestIMAPClient imapClient = readerSession(loginMethod);

        assertThat(myRights(imapClient, "custom")).isEqualTo("lr");
        assertThat(reply(imapClient, "DELETE custom")).contains("NO DELETE");
        assertThat(imapClient.sendCommand("LIST \"\" \"custom\"")).contains("\"custom\"");
        memberClient.close();
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldReadTeamMailboxMessages(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);
        imapClient.sendCommand("SELECT INBOX");

        assertThat(imapClient.sendCommand("FETCH 1 BODY.PEEK[TEXT]"))
            .contains("This is content of the team mailbox");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerReadingAMessageShouldNotMarkItAsSeen(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);
        imapClient.sendCommand("SELECT INBOX");
        imapClient.sendCommand("FETCH 1 BODY[TEXT]");

        assertThat(imapClient.sendCommand("FETCH 1 FLAGS"))
            .doesNotContain("\\Seen");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotChangeTeamMailboxMessageFlags(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);
        imapClient.sendCommand("SELECT INBOX");

        assertThat(reply(imapClient, "STORE 1 +FLAGS (\\Flagged \\Seen)")).contains("NO STORE");
        assertThat(imapClient.sendCommand("FETCH 1 FLAGS"))
            .doesNotContain("\\Flagged")
            .doesNotContain("\\Seen");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotExpungeTeamMailboxMessages(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);
        imapClient.sendCommand("SELECT INBOX");

        assertThat(reply(imapClient, "STORE 1 +FLAGS (\\Deleted)")).contains("NO STORE");
        reply(imapClient, "EXPUNGE");
        assertThat(messageCount(imapClient, "INBOX")).contains("(MESSAGES 1)");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotCopyIntoTeamMailboxFolders(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);
        imapClient.sendCommand("SELECT INBOX");

        assertThat(reply(imapClient, "COPY 1 Sent")).contains("NO COPY");
        assertThat(messageCount(imapClient, "Sent")).contains("(MESSAGES 0)");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotMoveTeamMailboxMessages(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);
        imapClient.sendCommand("SELECT INBOX");

        assertThat(reply(imapClient, "MOVE 1 Sent")).contains("NO MOVE");
        assertThat(messageCount(imapClient, "INBOX")).contains("(MESSAGES 1)");
        assertThat(messageCount(imapClient, "Sent")).contains("(MESSAGES 0)");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotAppendToTeamMailbox(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);

        assertThatThrownBy(() -> imapClient.append("INBOX", "Subject: injected\r\n\r\nbody\r\n"))
            .hasMessageContaining("NO APPEND");
        assertThat(messageCount(imapClient, "INBOX")).contains("(MESSAGES 1)");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotCreateTeamMailboxFolders(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);

        assertThat(reply(imapClient, "CREATE INBOX.custom")).contains("NO CREATE");
        assertThat(reply(imapClient, "CREATE custom")).contains("NO CREATE");
        assertThat(imapClient.sendCommand("LIST \"\" \"*\"")).doesNotContain("custom");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotDeleteTeamMailboxFolders(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);

        assertThat(reply(imapClient, "DELETE Sent")).contains("NO DELETE");
        assertThat(imapClient.sendCommand("LIST \"\" \"Sent\"")).contains("\"Sent\"");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotRenameTeamMailboxFolders(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);

        assertThat(reply(imapClient, "RENAME Sent Renamed")).contains("NO RENAME");
        assertThat(imapClient.sendCommand("LIST \"\" \"*\""))
            .contains("\"Sent\"")
            .doesNotContain("Renamed");
    }

    @ParameterizedTest
    @EnumSource(LoginMethod.class)
    void readerShouldNotSetAclOnTeamMailbox(LoginMethod loginMethod) throws Exception {
        TestIMAPClient imapClient = readerSession(loginMethod);

        assertThat(reply(imapClient, "SETACL \"INBOX\" \"" + OTHER.asString() + "\" lrswipkxte")).contains("NO SETACL");
        assertThat(myRights(imapClient, "INBOX")).isEqualTo("lr");
    }

    @Test
    void managerShouldBeGrantedAdministerRightOnTeamMailbox() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MANAGER), MANAGER_PASSWORD);

        assertThat(myRights(imapClient, "INBOX")).contains("a");
    }

    @Test
    void managerShouldBeAllowedToSetAclOnTeamMailbox() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(MANAGER), MANAGER_PASSWORD);

        assertThat(imapClient.sendCommand("SETACL \"INBOX\" \"" + OTHER.asString() + "\" lr"))
            .contains("OK SETACL completed");
        assertThat(imapClient.sendCommand("GETACL \"INBOX\""))
            .contains("\"" + OTHER.asString() + "\" \"lr\"");
    }

    @Test
    void adminShouldBeGrantedAdministerRightOnTeamMailboxHeIsNotMemberOf() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(ADMIN), ADMIN_PASSWORD);

        assertThat(myRights(imapClient, "INBOX")).contains("a");
    }

    @Test
    void adminShouldBeAllowedToSetAclOnTeamMailboxHeIsNotMemberOf() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(ADMIN), ADMIN_PASSWORD);

        assertThat(imapClient.sendCommand("SETACL \"INBOX\" \"" + OTHER.asString() + "\" lr"))
            .contains("OK SETACL completed");
        assertThat(imapClient.sendCommand("GETACL \"INBOX\""))
            .contains("\"" + OTHER.asString() + "\" \"lr\"");
    }

    @Test
    void imapConfiguredAdminShouldBeGrantedAdministerRightOnTeamMailboxHeIsNotMemberOf() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(IMAP_ADMIN), IMAP_ADMIN_PASSWORD);

        assertThat(myRights(imapClient, "INBOX")).contains("a");
    }

    @Test
    void imapConfiguredAdminShouldBeAllowedToSetAclOnTeamMailboxHeIsNotMemberOf() throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(IMAP_ADMIN), IMAP_ADMIN_PASSWORD);

        assertThat(imapClient.sendCommand("SETACL \"INBOX\" \"" + OTHER.asString() + "\" lr"))
            .contains("OK SETACL completed");
        assertThat(imapClient.sendCommand("GETACL \"INBOX\""))
            .contains("\"" + OTHER.asString() + "\" \"lr\"");
    }

    // James refuses ACL changes from delegated sessions: administrators keep them, migrations rely on it
    @ParameterizedTest
    @ValueSource(strings = {"admin", "imapadmin"})
    void administratorShouldBeAllowedToDeleteAclOnTeamMailboxHeIsNotMemberOf(String administrator) throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(scopedLogin(Username.fromLocalPartWithDomain(administrator, DOMAIN)), ADMIN_PASSWORD);
        imapClient.sendCommand("SETACL \"INBOX\" \"" + OTHER.asString() + "\" lr");

        assertThat(imapClient.sendCommand("DELETEACL \"INBOX\" \"" + OTHER.asString() + "\""))
            .contains("OK DELETEACL completed");
        assertThat(imapClient.sendCommand("GETACL \"INBOX\""))
            .doesNotContain(OTHER.asString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "imapadmin"})
    void administratorImpersonatingAUserShouldBeAllowedToSetAcl(String administrator) throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(delegatedLogin(Username.fromLocalPartWithDomain(administrator, DOMAIN), MINISTER.getLocalPart()), ADMIN_PASSWORD);

        assertThat(imapClient.sendCommand("SETACL \"INBOX\" \"" + OTHER.asString() + "\" lr"))
            .contains("OK SETACL completed");
        assertThat(imapClient.sendCommand("GETACL \"INBOX\""))
            .contains("\"" + OTHER.asString() + "\" \"lr\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "imapadmin"})
    void administratorImpersonatingAUserShouldBeAllowedToDeleteAcl(String administrator) throws Exception {
        TestIMAPClient imapClient = testIMAPClient.connect(IMAP_HOST, imapPort)
            .login(delegatedLogin(Username.fromLocalPartWithDomain(administrator, DOMAIN), MINISTER.getLocalPart()), ADMIN_PASSWORD);
        imapClient.sendCommand("SETACL \"INBOX\" \"" + OTHER.asString() + "\" lr");

        assertThat(imapClient.sendCommand("DELETEACL \"INBOX\" \"" + OTHER.asString() + "\""))
            .contains("OK DELETEACL completed");
        assertThat(imapClient.sendCommand("GETACL \"INBOX\""))
            .doesNotContain(OTHER.asString());
    }
}
