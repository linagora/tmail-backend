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

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

import jakarta.mail.Flags;

import org.apache.james.GuiceJamesServer;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.jmap.http.UserCredential;
import org.apache.james.jmap.rfc8621.contract.Fixture;
import org.apache.james.jmap.rfc8621.contract.tags.CategoryTags;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MailboxConstants;
import org.apache.james.mailbox.model.MailboxId;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mime4j.dom.Message;
import org.apache.james.modules.ACLProbeImpl;
import org.apache.james.modules.MailboxProbeImpl;
import org.apache.james.modules.protocols.ImapGuiceProbe;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.TestIMAPClient;
import org.apache.james.utils.WebAdminGuiceProbe;
import org.apache.james.webadmin.WebAdminUtils;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.hash.Hashing;
import com.linagora.tmail.organisation.OrganisationFolders;

import io.restassured.http.ContentType;

/// The organisation folders of a domain, as its users and the users of another domain see them over IMAP and JMAP.
///
/// The server may be shared by the tests of a class: each test uses domains of its own.
/// In the package of [TMailPathConverterFactory], to turn the full domain IMAP paths on.
public abstract class OrganisationFoldersContract {
    private static final String PASSWORD = "secret";
    private static final String IMAP_HOST = "127.0.0.1";
    private static final String IMAP_TEMPLATES = "#OrganisationFolders.Templates";
    private static final String SHARES = "\"urn:ietf:params:jmap:core\", \"urn:ietf:params:jmap:mail\", \"urn:apache:james:params:jmap:mail:shares\"";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Pattern MESSAGES = Pattern.compile("MESSAGES (\\d+)");
    private static final Pattern LISTED_NAME = Pattern.compile("^\\* LIST \\([^)]*\\) \"[^\"]*\" \"?([^\"]*)\"?$");
    private static final ConditionFactory AWAIT = Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(200));

    @RegisterExtension
    TestIMAPClient imapClient = new TestIMAPClient();

    // Checks the state with a session of its own, so that the session of the test stays as it is
    @RegisterExtension
    TestIMAPClient checkClient = new TestIMAPClient();

    private GuiceJamesServer server;
    private int imapPort;
    private Domain domain;
    private Domain otherDomain;
    private Username bob;
    private Username alice;
    private Username cedric;
    private MailboxPath templates;
    private MailboxId templatesId;
    private String templateMessageId;
    private MailboxId bobInboxId;
    private String bobMessageId;
    private String cedricMessageId;
    private MailboxACL templatesInitialAcl;

    @BeforeEach
    void setUp(GuiceJamesServer server) throws Exception {
        this.server = server;
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        domain = Domain.of("domain" + suffix + ".tld");
        otherDomain = Domain.of("other" + suffix + ".tld");
        bob = Username.fromLocalPartWithDomain("bob", domain);
        alice = Username.fromLocalPartWithDomain("alice", domain);
        cedric = Username.fromLocalPartWithDomain("cedric", otherDomain);
        templates = OrganisationFolders.templates(domain);

        server.getProbe(DataProbeImpl.class).fluent()
            .addDomain(domain.asString())
            .addDomain(otherDomain.asString())
            .addUser(bob.asString(), PASSWORD)
            .addUser(alice.asString(), PASSWORD)
            .addUser(cedric.asString(), PASSWORD);

        // As the webadmin routes of the organisation folders will: with a system session of the owner
        MailboxProbeImpl mailboxProbe = server.getProbe(MailboxProbeImpl.class);
        templatesId = mailboxProbe.createMailbox(templates);
        templateMessageId = append(templates.getUser(), templates, "Welcome template");
        bobInboxId = mailboxProbe.createMailbox(MailboxPath.inbox(bob));
        bobMessageId = append(bob, MailboxPath.inbox(bob), "Bob's own mail");
        mailboxProbe.createMailbox(MailboxPath.inbox(alice));
        mailboxProbe.createMailbox(MailboxPath.inbox(cedric));
        cedricMessageId = append(cedric, MailboxPath.inbox(cedric), "Cedric's own mail");
        templatesInitialAcl = templatesAcl();

        imapPort = server.getProbe(ImapGuiceProbe.class).getImapPort();
    }

    private String append(Username user, MailboxPath path, String subject) throws Exception {
        return server.getProbe(MailboxProbeImpl.class).appendMessage(user.asString(), path,
                MessageManager.AppendCommand.from(Message.Builder.of()
                    .setSubject(subject)
                    .setBody("Dear customer", StandardCharsets.UTF_8)
                    .build()))
            .getMessageId()
            .serialize();
    }

    private TestIMAPClient imap(Username user) throws Exception {
        imapClient.close();
        return imapClient.connect(IMAP_HOST, imapPort).login(user, PASSWORD);
    }

    // A second connection, to check the store while the first one stays as the test left it
    private TestIMAPClient check(Username user) throws Exception {
        checkClient.close();
        return checkClient.connect(IMAP_HOST, imapPort).login(user, PASSWORD);
    }

    // The organisation folder of the domain, named with its domain: the name a user of another domain would have to use
    private String qualifiedTemplates() {
        return IMAP_TEMPLATES + "@" + domain.asString().replace(".", "__");
    }

    // The plain name means the organisation folder of the user's own domain; the qualified one, that of the domain
    private List<String> templatesNames() {
        return List.of(IMAP_TEMPLATES, qualifiedTemplates());
    }

    private int messageCount(Username user, String imapName) throws Exception {
        String status = check(user)
            .sendCommand("STATUS \"" + imapName + "\" (MESSAGES)");
        Matcher matcher = MESSAGES.matcher(status);
        assertThat(matcher.find()).as(status).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    // As a reader of the domain sees it
    private int templatesCount() throws Exception {
        return messageCount(alice, IMAP_TEMPLATES);
    }

    private boolean exists(MailboxPath path) {
        try {
            server.getProbe(MailboxProbeImpl.class)
                .getMailboxId(path.getNamespace(), path.getUser().asString(), path.getName());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private MailboxPath organisationFolder(Domain domain, String name) {
        return new MailboxPath(OrganisationFolders.NAMESPACE(), OrganisationFolders.owner(domain), name);
    }

    // Renaming or deleting a sub-folder needs the rights only: the folder of the owner stays in its namespace
    private MailboxId createSalesTemplates() {
        return server.getProbe(MailboxProbeImpl.class).createMailbox(salesTemplates());
    }

    private MailboxPath salesTemplates() {
        return organisationFolder(domain, "Templates" + MailboxConstants.FOLDER_DELIMITER + "Sales");
    }

    private MailboxACL templatesAcl() throws Exception {
        return server.getProbe(ACLProbeImpl.class).retrieveRights(templates);
    }

    // The organisation folders of the domain, as a user of the domain lists them
    private List<String> organisationFolderNames() throws Exception {
        String list = check(alice)
            .sendCommand("LIST \"\" \"#OrganisationFolders.*\"");
        return list.lines()
            .map(LISTED_NAME::matcher)
            .filter(Matcher::matches)
            .map(matcher -> matcher.group(1))
            .toList();
    }

    // A refused write leaves the store as it was: the same folder, holding the same templates, with the same ACL
    // entries and no new folder, in the domain or in the other one
    private void assertOrganisationFoldersUnchanged(int templateCount, String... folders) throws Exception {
        assertThat(server.getProbe(MailboxProbeImpl.class)
            .getMailboxId(templates.getNamespace(), templates.getUser().asString(), templates.getName()))
            .isEqualTo(templatesId);
        assertThat(organisationFolderNames()).containsExactlyInAnyOrder(folders);
        assertThat(templatesCount()).isEqualTo(templateCount);
        assertThat(templatesAcl()).isEqualTo(templatesInitialAcl);
        assertThat(exists(OrganisationFolders.templates(otherDomain))).isFalse();
    }

    private void assertOrganisationFoldersUnchanged() throws Exception {
        assertOrganisationFoldersUnchanged(1, IMAP_TEMPLATES);
    }

    // With the sub-folder the owner created for the test
    private void assertOrganisationFoldersWithSalesUnchanged() throws Exception {
        assertOrganisationFoldersUnchanged(1, IMAP_TEMPLATES, IMAP_TEMPLATES + ".Sales");
    }

    private JsonNode jmap(Username user, String methodCalls) throws Exception {
        String response = given(Fixture.baseRequestSpecBuilder(server)
                .setAuth(Fixture.authScheme(new UserCredential(user, PASSWORD)))
                .build())
            .header("Accept", Fixture.ACCEPT_RFC8621_VERSION_HEADER())
            .body("{\"using\": [" + SHARES + "], \"methodCalls\": " + methodCalls + "}")
        .when()
            .post()
        .then()
            .statusCode(200)
            .contentType(ContentType.JSON)
            .extract()
            .body()
            .asString();
        return OBJECT_MAPPER.readTree(response).get("methodResponses").get(0).get(1);
    }

    private static String accountId(Username user) {
        return Hashing.sha256().hashString(user.asString(), StandardCharsets.UTF_8).toString();
    }

    private Optional<JsonNode> jmapTemplatesMailbox(Username user) throws Exception {
        JsonNode response = jmap(user, "[[\"Mailbox/get\", {\"accountId\": \"" + accountId(user) + "\", \"ids\": null}, \"c1\"]]");
        assertThat(response.has("list")).as(response.toString()).isTrue();
        return StreamSupport.stream(response.get("list").spliterator(), false)
            .filter(mailbox -> mailbox.get("id").asText().equals(templatesId.serialize()))
            .findFirst();
    }

    private JsonNode emailSet(Username user, String arguments) throws Exception {
        return jmap(user, "[[\"Email/set\", {\"accountId\": \"" + accountId(user) + "\", " + arguments + "}, \"c1\"]]");
    }

    private JsonNode mailboxSet(Username user, String arguments) throws Exception {
        return jmap(user, "[[\"Mailbox/set\", {\"accountId\": \"" + accountId(user) + "\", " + arguments + "}, \"c1\"]]");
    }

    private JsonNode emailQuery(Username user, String arguments) throws Exception {
        return jmap(user, "[[\"Email/query\", {\"accountId\": \"" + accountId(user) + "\"" + arguments + "}, \"c1\"]]");
    }

    private String mailboxState(Username user) throws Exception {
        return jmap(user, "[[\"Mailbox/get\", {\"accountId\": \"" + accountId(user) + "\", \"ids\": []}, \"c1\"]]")
            .get("state").asText();
    }

    private JsonNode mailboxChanges(Username user, String sinceState) throws Exception {
        return jmap(user, "[[\"Mailbox/changes\", {\"accountId\": \"" + accountId(user) + "\", \"sinceState\": \"" + sinceState + "\"}, \"c1\"]]");
    }

    // The ids of a response field, compared whole: in memory, ids are small numbers that also occur in other ids
    private static List<String> ids(JsonNode response, String field) {
        if (!response.has(field) || response.get(field).isNull()) {
            return List.of();
        }
        return StreamSupport.stream(response.get(field).spliterator(), false)
            .map(JsonNode::asText)
            .toList();
    }

    private static void assertRefused(JsonNode response, String refusals, String id) {
        assertThat(response.has(refusals) && response.get(refusals).has(id)).as(response.toString()).isTrue();
    }

    private static void withFullDomainPaths(ThrowingRunnable test) throws Exception {
        boolean previous = TMailPathConverterFactory.IS_FULL_DOMAIN_ENABLED;
        TMailPathConverterFactory.IS_FULL_DOMAIN_ENABLED = true;
        try {
            test.run();
        } finally {
            TMailPathConverterFactory.IS_FULL_DOMAIN_ENABLED = previous;
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    // Listed, subscribed and read by the users of the domain

    @Test
    void imapNamespaceShouldAdvertiseTheOrganisationFolders() throws Exception {
        assertThat(imap(bob).sendCommand("NAMESPACE"))
            .contains("(\"#OrganisationFolders.\" \".\")");
    }

    @Test
    void imapListShouldShowTheOrganisationFolderToAUserOfTheDomain() throws Exception {
        assertThat(imap(bob).sendCommand("LIST \"\" \"*\""))
            .contains("\"" + IMAP_TEMPLATES + "\"");
    }

    @Test
    void imapListOfTheNamespaceShouldShowTheOrganisationFolder() throws Exception {
        assertThat(imap(bob).sendCommand("LIST \"\" \"#OrganisationFolders.*\""))
            .contains("\"" + IMAP_TEMPLATES + "\"");
    }

    @Test
    void imapLsubShouldShowTheOrganisationFolderWithoutSubscribing() throws Exception {
        assertThat(imap(bob).sendCommand("LSUB \"\" \"*\""))
            .contains("\"" + IMAP_TEMPLATES + "\"");
    }

    @Test
    void imapListSubscribedShouldShowTheOrganisationFolderWithoutSubscribing() throws Exception {
        assertThat(imap(bob).sendCommand("LIST (SUBSCRIBED) \"\" \"*\""))
            .contains("\"" + IMAP_TEMPLATES + "\"");
    }

    @Test
    @Tag(CategoryTags.BASIC_FEATURE)
    void imapReaderShouldReadTheTemplates() throws Exception {
        TestIMAPClient client = imap(bob);

        assertThat(client.sendCommand("SELECT \"" + IMAP_TEMPLATES + "\"")).contains("[READ-ONLY]");
        assertThat(client.sendCommand("FETCH 1 (BODY.PEEK[HEADER.FIELDS (SUBJECT)])"))
            .contains("Subject: Welcome template")
            .contains("OK FETCH completed");
    }

    @Test
    void imapMyRightsShouldBeReadOnly() throws Exception {
        assertThat(imap(bob).sendCommand("MYRIGHTS \"" + IMAP_TEMPLATES + "\""))
            .contains("* MYRIGHTS \"" + IMAP_TEMPLATES + "\" \"lr\"");
    }

    @Test
    void imapListReturnMyRightsShouldBeReadOnly() throws Exception {
        assertThat(imap(bob).sendCommand("LIST \"\" \"#OrganisationFolders.*\" RETURN (MYRIGHTS)"))
            .contains("* MYRIGHTS \"" + IMAP_TEMPLATES + "\" \"lr\"");
    }

    @Test
    void imapFullDomainPathShouldNameTheOrganisationFolderWithItsDomain() throws Exception {
        withFullDomainPaths(() -> {
            TestIMAPClient client = imap(bob);

            assertThat(client.sendCommand("LIST \"\" \"*\"")).contains("\"" + qualifiedTemplates() + "\"");
            assertThat(client.sendCommand("SELECT \"" + qualifiedTemplates() + "\"")).contains("[READ-ONLY]");
        });
    }

    @Test
    @Tag(CategoryTags.BASIC_FEATURE)
    void jmapMailboxGetShouldListTheOrganisationFolderAsSubscribedAndReadOnly() throws Exception {
        JsonNode mailbox = jmapTemplatesMailbox(bob).orElseThrow();

        assertThat(mailbox.get("name").asText()).isEqualTo("Templates");
        assertThat(mailbox.get("namespace").asText()).isEqualTo("OrganisationFolders[" + domain.asString() + "]");
        // Not the reader's own Templates folder
        assertThat(mailbox.get("role").isNull()).as(mailbox.toString()).isTrue();
        assertThat(mailbox.get("isSubscribed").asBoolean()).isTrue();
        assertThat(mailbox.get("totalEmails").asInt()).isEqualTo(1);
        assertThat(mailbox.get("myRights").get("mayReadItems").asBoolean()).isTrue();
        assertThat(mailbox.get("myRights").get("mayAddItems").asBoolean()).isFalse();
        assertThat(mailbox.get("myRights").get("mayRemoveItems").asBoolean()).isFalse();
        assertThat(mailbox.get("myRights").get("maySetSeen").asBoolean()).isFalse();
        assertThat(mailbox.get("myRights").get("maySetKeywords").asBoolean()).isFalse();
        assertThat(mailbox.get("myRights").get("mayCreateChild").asBoolean()).isFalse();
        assertThat(mailbox.get("myRights").get("mayRename").asBoolean()).isFalse();
        assertThat(mailbox.get("myRights").get("mayDelete").asBoolean()).isFalse();
    }

    @Test
    void jmapReaderShouldReadTheTemplates() throws Exception {
        JsonNode response = jmap(bob, "[[\"Email/get\", {\"accountId\": \"" + accountId(bob) + "\", \"ids\": [\"" + templateMessageId + "\"], \"properties\": [\"subject\"]}, \"c1\"]]");

        assertThat(response.get("list").get(0).get("subject").asText()).as(response.toString()).isEqualTo("Welcome template");
    }

    @Test
    void jmapQueryInTheTemplatesShouldFindThem() {
        AWAIT.untilAsserted(() -> assertThat(ids(emailQuery(bob, ", \"filter\": {\"inMailbox\": \"" + templatesId.serialize() + "\"}"), "ids"))
            .containsExactly(templateMessageId));
    }

    @Test
    void jmapSearchAcrossMailboxesShouldIncludeTheTemplates() {
        AWAIT.untilAsserted(() -> assertThat(ids(emailQuery(bob, ""), "ids"))
            .contains(templateMessageId, bobMessageId));
    }

    // Read-only for the users of the domain: IMAP

    @Test
    void imapReaderShouldNotAppend() throws Exception {
        String response = imap(bob).sendCommand("APPEND \"" + IMAP_TEMPLATES + "\" {5+}\r\nhello");

        assertThat(response).doesNotContain("OK APPEND completed");
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void imapReaderShouldNotStoreFlags() throws Exception {
        TestIMAPClient client = imap(bob);
        client.sendCommand("SELECT \"" + IMAP_TEMPLATES + "\"");

        assertThat(client.sendCommand("STORE 1 +FLAGS (\\Flagged)")).doesNotContain("OK STORE completed");
        assertThat(client.sendCommand("FETCH 1 (FLAGS)")).doesNotContain("\\Flagged");
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void imapReaderShouldNotExpunge() throws Exception {
        // Marked deleted by the owner: only an expunge by the reader could remove it
        server.getProbe(MailboxProbeImpl.class).appendMessage(templates.getUser().asString(), templates,
            MessageManager.AppendCommand.builder()
                .withFlags(new Flags(Flags.Flag.DELETED))
                .build(Message.Builder.of()
                    .setSubject("Outdated template")
                    .setBody("Dear client", StandardCharsets.UTF_8)));
        TestIMAPClient client = imap(bob);
        client.sendCommand("SELECT \"" + IMAP_TEMPLATES + "\"");
        client.sendCommand("EXPUNGE");

        assertOrganisationFoldersUnchanged(2, IMAP_TEMPLATES);
    }

    @Test
    void imapReaderShouldNotCopyIntoTheOrganisationFolder() throws Exception {
        TestIMAPClient client = imap(bob);
        client.sendCommand("SELECT INBOX");

        assertThat(client.sendCommand("COPY 1 \"" + IMAP_TEMPLATES + "\"")).doesNotContain("OK COPY completed");
        assertOrganisationFoldersUnchanged();
        assertThat(messageCount(bob, "INBOX")).isEqualTo(1);
    }

    @Test
    void imapReaderShouldNotMoveIntoTheOrganisationFolder() throws Exception {
        TestIMAPClient client = imap(bob);
        client.sendCommand("SELECT INBOX");

        assertThat(client.sendCommand("MOVE 1 \"" + IMAP_TEMPLATES + "\"")).doesNotContain("OK MOVE completed");
        assertOrganisationFoldersUnchanged();
        assertThat(messageCount(bob, "INBOX")).isEqualTo(1);
    }

    @Test
    void imapReaderShouldNotMoveOutOfTheOrganisationFolder() throws Exception {
        TestIMAPClient client = imap(bob);
        client.sendCommand("SELECT \"" + IMAP_TEMPLATES + "\"");

        assertThat(client.sendCommand("MOVE 1 INBOX")).doesNotContain("OK MOVE completed");
        assertOrganisationFoldersUnchanged();
        assertThat(messageCount(bob, "INBOX")).isEqualTo(1);
    }

    @Test
    void imapReaderShouldNotCreateASubFolder() throws Exception {
        assertThat(imap(bob).sendCommand("CREATE \"" + IMAP_TEMPLATES + ".Mine\"")).doesNotContain("OK CREATE completed");
        assertThat(exists(organisationFolder(domain, "Templates.Mine"))).isFalse();
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void imapReaderShouldNotCreateAnOrganisationFolder() throws Exception {
        assertThat(imap(bob).sendCommand("CREATE \"#OrganisationFolders.Mine\"")).doesNotContain("OK CREATE completed");
        assertThat(exists(organisationFolder(domain, "Mine"))).isFalse();
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void imapReaderShouldNotRenameTheOrganisationFolder() throws Exception {
        createSalesTemplates();
        TestIMAPClient client = imap(bob);

        assertThat(client.sendCommand("RENAME \"" + IMAP_TEMPLATES + ".Sales\" \"" + IMAP_TEMPLATES + ".Renamed\"")).doesNotContain("OK RENAME completed");
        assertThat(client.sendCommand("RENAME \"" + IMAP_TEMPLATES + ".Sales\" \"#OrganisationFolders.Sales\"")).doesNotContain("OK RENAME completed");
        assertThat(client.sendCommand("RENAME \"" + IMAP_TEMPLATES + "\" \"#OrganisationFolders.Renamed\"")).doesNotContain("OK RENAME completed");
        assertThat(client.sendCommand("RENAME \"" + IMAP_TEMPLATES + "\" \"Renamed\"")).doesNotContain("OK RENAME completed");
        assertThat(exists(salesTemplates())).isTrue();
        assertThat(exists(organisationFolder(domain, "Templates.Renamed"))).isFalse();
        assertThat(exists(organisationFolder(domain, "Sales"))).isFalse();
        assertThat(exists(templates)).isTrue();
        assertThat(exists(MailboxPath.forUser(bob, "Renamed"))).isFalse();
        assertOrganisationFoldersWithSalesUnchanged();
    }

    @Test
    void imapReaderShouldNotDeleteTheOrganisationFolder() throws Exception {
        createSalesTemplates();
        TestIMAPClient client = imap(bob);

        assertThat(client.sendCommand("DELETE \"" + IMAP_TEMPLATES + ".Sales\"")).doesNotContain("OK DELETE completed");
        assertThat(client.sendCommand("DELETE \"" + IMAP_TEMPLATES + "\"")).doesNotContain("OK DELETE completed");
        assertOrganisationFoldersWithSalesUnchanged();
    }

    @Test
    void imapReaderShouldNotSetAcl() throws Exception {
        TestIMAPClient client = imap(bob);

        assertThat(client.sendCommand("SETACL \"" + IMAP_TEMPLATES + "\" \"" + bob.asString() + "\" \"lrswipkxtea\"")).doesNotContain("OK SETACL completed");
        assertThat(client.sendCommand("SETACL \"" + IMAP_TEMPLATES + "\" \"" + alice.asString() + "\" \"lrswipkxtea\"")).doesNotContain("OK SETACL completed");
        assertThat(client.sendCommand("DELETEACL \"" + IMAP_TEMPLATES + "\" \"" + alice.asString() + "\"")).doesNotContain("OK DELETEACL completed");
        assertThat(client.sendCommand("MYRIGHTS \"" + IMAP_TEMPLATES + "\"")).contains("\"lr\"");
        // Reading the ACL needs the administer right too
        assertThat(client.sendCommand("GETACL \"" + IMAP_TEMPLATES + "\"")).doesNotContain("* ACL");
        assertOrganisationFoldersUnchanged();
    }

    // Read-only for the users of the domain: JMAP. James has no Email/copy: copies and moves set the mailboxIds

    @Test
    void jmapReaderShouldNotSetKeywords() throws Exception {
        assertRefused(emailSet(bob, "\"update\": {\"" + templateMessageId + "\": {\"keywords/$flagged\": true}}"), "notUpdated", templateMessageId);
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void jmapReaderShouldNotMarkTemplatesAsSeen() throws Exception {
        assertRefused(emailSet(bob, "\"update\": {\"" + templateMessageId + "\": {\"keywords/$seen\": true}}"), "notUpdated", templateMessageId);
        assertThat(messageCount(alice, IMAP_TEMPLATES)).isEqualTo(1);
        assertThat(check(alice)
            .sendCommand("STATUS \"" + IMAP_TEMPLATES + "\" (UNSEEN)")).contains("UNSEEN 1");
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void jmapReaderShouldNotDestroyTemplates() throws Exception {
        assertRefused(emailSet(bob, "\"destroy\": [\"" + templateMessageId + "\"]"), "notDestroyed", templateMessageId);
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void jmapReaderShouldNotCreateTemplates() throws Exception {
        assertRefused(emailSet(bob, "\"create\": {\"k1\": {\"mailboxIds\": {\"" + templatesId.serialize() + "\": true}, \"subject\": \"forged\"}}"), "notCreated", "k1");
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void jmapReaderShouldNotCopyIntoTheOrganisationFolder() throws Exception {
        assertRefused(emailSet(bob, "\"update\": {\"" + bobMessageId + "\": {\"mailboxIds/" + templatesId.serialize() + "\": true}}"), "notUpdated", bobMessageId);
        assertOrganisationFoldersUnchanged();
        assertThat(messageCount(bob, "INBOX")).isEqualTo(1);
    }

    @Test
    void jmapReaderShouldNotMoveIntoTheOrganisationFolder() throws Exception {
        assertRefused(emailSet(bob, "\"update\": {\"" + bobMessageId + "\": {\"mailboxIds\": {\"" + templatesId.serialize() + "\": true}}}"), "notUpdated", bobMessageId);
        assertOrganisationFoldersUnchanged();
        assertThat(messageCount(bob, "INBOX")).isEqualTo(1);
    }

    @Test
    void jmapReaderShouldNotMoveTemplatesOut() throws Exception {
        assertRefused(emailSet(bob, "\"update\": {\"" + templateMessageId + "\": {\"mailboxIds\": {\"" + bobInboxId.serialize() + "\": true}}}"), "notUpdated", templateMessageId);
        assertRefused(emailSet(bob, "\"update\": {\"" + templateMessageId + "\": {\"mailboxIds/" + templatesId.serialize() + "\": null}}"), "notUpdated", templateMessageId);
        assertOrganisationFoldersUnchanged();
        assertThat(messageCount(bob, "INBOX")).isEqualTo(1);
    }

    @Test
    void jmapReaderCopyOfATemplateShouldLeaveTheTemplateUnchanged() throws Exception {
        // Reading, as an IMAP COPY out of a read-only folder: the template is then in the reader's mailbox too
        JsonNode copy = emailSet(bob, "\"update\": {\"" + templateMessageId + "\": {\"mailboxIds/" + bobInboxId.serialize() + "\": true}}");
        assertThat(copy.get("updated").has(templateMessageId)).as(copy.toString()).isTrue();
        assertThat(messageCount(bob, "INBOX")).isEqualTo(2);

        // Both copies share the email id: what changes the template in the organisation folder stays refused
        assertRefused(emailSet(bob, "\"update\": {\"" + templateMessageId + "\": {\"keywords/$flagged\": true}}"), "notUpdated", templateMessageId);
        assertRefused(emailSet(bob, "\"update\": {\"" + templateMessageId + "\": {\"keywords\": {\"$seen\": true}}}"), "notUpdated", templateMessageId);
        assertRefused(emailSet(bob, "\"update\": {\"" + templateMessageId + "\": {\"mailboxIds/" + templatesId.serialize() + "\": null}}"), "notUpdated", templateMessageId);
        TestIMAPClient client = check(alice);
        client.sendCommand("EXAMINE \"" + IMAP_TEMPLATES + "\"");
        String flags = client.sendCommand("FETCH 1 (FLAGS)");
        assertThat(flags).doesNotContain("\\Flagged").doesNotContain("\\Seen");
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void jmapReaderShouldNotCreateAChildMailbox() throws Exception {
        assertRefused(mailboxSet(bob, "\"create\": {\"k1\": {\"name\": \"Mine\", \"parentId\": \"" + templatesId.serialize() + "\"}}"), "notCreated", "k1");
        assertThat(exists(organisationFolder(domain, "Templates.Mine"))).isFalse();
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void jmapReaderShouldNotRenameTheOrganisationFolder() throws Exception {
        MailboxId salesId = createSalesTemplates();

        assertRefused(mailboxSet(bob, "\"update\": {\"" + salesId.serialize() + "\": {\"name\": \"Renamed\"}}"), "notUpdated", salesId.serialize());
        assertRefused(mailboxSet(bob, "\"update\": {\"" + templatesId.serialize() + "\": {\"name\": \"Renamed\"}}"), "notUpdated", templatesId.serialize());
        assertThat(exists(salesTemplates())).isTrue();
        assertOrganisationFoldersWithSalesUnchanged();
    }

    @Test
    void jmapReaderShouldNotMoveTheOrganisationFolder() throws Exception {
        MailboxId salesId = createSalesTemplates();
        MailboxId marketingId = server.getProbe(MailboxProbeImpl.class)
            .createMailbox(organisationFolder(domain, "Templates" + MailboxConstants.FOLDER_DELIMITER + "Marketing"));

        // Within the owner's namespace, and not a role mailbox: only the rights refuse it
        assertRefused(mailboxSet(bob, "\"update\": {\"" + salesId.serialize() + "\": {\"parentId\": \"" + marketingId.serialize() + "\"}}"), "notUpdated", salesId.serialize());
        assertRefused(mailboxSet(bob, "\"update\": {\"" + salesId.serialize() + "\": {\"parentId\": \"" + bobInboxId.serialize() + "\"}}"), "notUpdated", salesId.serialize());
        assertRefused(mailboxSet(bob, "\"update\": {\"" + templatesId.serialize() + "\": {\"parentId\": \"" + bobInboxId.serialize() + "\"}}"), "notUpdated", templatesId.serialize());
        assertThat(exists(organisationFolder(domain, "Templates.Marketing.Sales"))).isFalse();
        assertThat(exists(MailboxPath.forUser(bob, "INBOX.Sales"))).isFalse();
        assertThat(exists(MailboxPath.forUser(bob, "INBOX.Templates"))).isFalse();
        assertOrganisationFoldersUnchanged(1, IMAP_TEMPLATES, IMAP_TEMPLATES + ".Sales", IMAP_TEMPLATES + ".Marketing");
    }

    @Test
    void jmapReaderShouldNotDestroyTheOrganisationFolder() throws Exception {
        // James never destroys a mailbox named after a role, such as Templates, whatever the rights: the sub-folder is not one
        MailboxId salesId = createSalesTemplates();

        assertRefused(mailboxSet(bob, "\"destroy\": [\"" + salesId.serialize() + "\"], \"onDestroyRemoveEmails\": true"), "notDestroyed", salesId.serialize());
        assertThat(exists(salesTemplates())).isTrue();
        server.getProbe(MailboxProbeImpl.class).deleteMailbox(salesTemplates().getNamespace(), salesTemplates().getUser().asString(), salesTemplates().getName());
        assertRefused(mailboxSet(bob, "\"destroy\": [\"" + templatesId.serialize() + "\"], \"onDestroyRemoveEmails\": true"), "notDestroyed", templatesId.serialize());
        assertOrganisationFoldersUnchanged();
    }

    // Not seen by the users of another domain

    @Test
    void imapUserOfAnotherDomainShouldNotListTheOrganisationFolder() throws Exception {
        TestIMAPClient client = imap(cedric);

        assertThat(client.sendCommand("LIST \"\" \"*\"")).doesNotContain("OrganisationFolders");
        assertThat(client.sendCommand("LIST \"\" \"#OrganisationFolders.*\"")).doesNotContain(IMAP_TEMPLATES);
        assertThat(client.sendCommand("LSUB \"\" \"*\"")).doesNotContain("OrganisationFolders");
        assertThat(client.sendCommand("LIST (SUBSCRIBED) \"\" \"*\"")).doesNotContain("OrganisationFolders");
    }

    @Test
    void imapUserOfAnotherDomainShouldNotReadTheOrganisationFolder() throws Exception {
        TestIMAPClient client = imap(cedric);

        for (String name : templatesNames()) {
            assertThat(client.sendCommand("SELECT \"" + name + "\"")).doesNotContain("OK [READ");
            assertThat(client.sendCommand("FETCH 1 (BODY.PEEK[])")).doesNotContain("Welcome template");
            assertThat(client.sendCommand("EXAMINE \"" + name + "\"")).doesNotContain("OK [READ");
            assertThat(client.sendCommand("STATUS \"" + name + "\" (MESSAGES)")).doesNotContain("MESSAGES 1");
            assertThat(client.sendCommand("MYRIGHTS \"" + name + "\"")).doesNotContain("* MYRIGHTS");
            assertThat(client.sendCommand("GETACL \"" + name + "\"")).doesNotContain("* ACL");
        }
    }

    @Test
    void imapFullDomainPathShouldNotGiveAccessToAUserOfAnotherDomain() throws Exception {
        withFullDomainPaths(() -> {
            TestIMAPClient client = imap(cedric);

            assertThat(client.sendCommand("LIST \"\" \"*\"")).doesNotContain("OrganisationFolders");
            assertThat(client.sendCommand("LSUB \"\" \"*\"")).doesNotContain("OrganisationFolders");
            assertThat(client.sendCommand("SELECT \"" + qualifiedTemplates() + "\"")).doesNotContain("OK [READ");
            assertThat(client.sendCommand("FETCH 1 (BODY.PEEK[])")).doesNotContain("Welcome template");
            assertThat(client.sendCommand("STATUS \"" + qualifiedTemplates() + "\" (MESSAGES)")).doesNotContain("MESSAGES 1");
        });
    }

    @Test
    @Tag(CategoryTags.BASIC_FEATURE)
    void jmapUserOfAnotherDomainShouldNotSeeTheOrganisationFolder() throws Exception {
        assertThat(jmapTemplatesMailbox(cedric)).isEmpty();

        JsonNode mailboxes = jmap(cedric, "[[\"Mailbox/get\", {\"accountId\": \"" + accountId(cedric) + "\", \"ids\": [\"" + templatesId.serialize() + "\"]}, \"c1\"]]");
        assertThat(mailboxes.get("list")).as(mailboxes.toString()).isEmpty();
        assertThat(ids(mailboxes, "notFound")).containsExactly(templatesId.serialize());

        JsonNode emails = jmap(cedric, "[[\"Email/get\", {\"accountId\": \"" + accountId(cedric) + "\", \"ids\": [\"" + templateMessageId + "\"], \"properties\": [\"subject\"]}, \"c1\"]]");
        assertThat(emails.get("list")).isEmpty();
        assertThat(ids(emails, "notFound")).containsExactly(templateMessageId);
    }

    @Test
    void jmapSearchOfAUserOfAnotherDomainShouldNotIncludeTheTemplates() throws Exception {
        // Indexed by now: the readers find them
        AWAIT.untilAsserted(() -> assertThat(ids(emailQuery(bob, ""), "ids")).contains(templateMessageId));
        AWAIT.untilAsserted(() -> assertThat(ids(emailQuery(cedric, ""), "ids")).contains(cedricMessageId));

        assertThat(ids(emailQuery(cedric, ""), "ids")).containsExactly(cedricMessageId);
        assertThat(ids(emailQuery(cedric, ", \"filter\": {\"inMailbox\": \"" + templatesId.serialize() + "\"}"), "ids")).isEmpty();
    }

    // Read-only for the users of another domain too, by the plain name (their own domain's) and by the qualified one

    @Test
    void imapUserOfAnotherDomainShouldNotAppend() throws Exception {
        TestIMAPClient client = imap(cedric);

        for (String name : templatesNames()) {
            assertThat(client.sendCommand("APPEND \"" + name + "\" {5+}\r\nhello")).doesNotContain("OK APPEND completed");
        }
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void imapUserOfAnotherDomainShouldNotCopyOrMoveIntoTheOrganisationFolder() throws Exception {
        TestIMAPClient client = imap(cedric);
        client.sendCommand("SELECT INBOX");

        for (String name : templatesNames()) {
            assertThat(client.sendCommand("COPY 1 \"" + name + "\"")).doesNotContain("OK COPY completed");
            assertThat(client.sendCommand("MOVE 1 \"" + name + "\"")).doesNotContain("OK MOVE completed");
        }
        assertOrganisationFoldersUnchanged();
        assertThat(messageCount(cedric, "INBOX")).isEqualTo(1);
    }

    @Test
    void imapUserOfAnotherDomainShouldNotStoreFlagsOrExpunge() throws Exception {
        // Marked deleted by the owner: only an expunge could remove it
        server.getProbe(MailboxProbeImpl.class).appendMessage(templates.getUser().asString(), templates,
            MessageManager.AppendCommand.builder()
                .withFlags(new Flags(Flags.Flag.DELETED))
                .build(Message.Builder.of()
                    .setSubject("Outdated template")
                    .setBody("Dear client", StandardCharsets.UTF_8)));
        TestIMAPClient client = imap(cedric);

        for (String name : templatesNames()) {
            client.sendCommand("SELECT \"" + name + "\"");
            assertThat(client.sendCommand("STORE 1 +FLAGS (\\Flagged)")).doesNotContain("OK STORE completed");
            assertThat(client.sendCommand("UID STORE 1:* +FLAGS (\\Flagged)")).doesNotContain("OK STORE completed");
            client.sendCommand("EXPUNGE");
            client.sendCommand("UID EXPUNGE 1:*");
        }

        TestIMAPClient checker = check(alice);
        checker.sendCommand("EXAMINE \"" + IMAP_TEMPLATES + "\"");
        assertThat(checker.sendCommand("FETCH 1:* (FLAGS)")).doesNotContain("\\Flagged");
        assertOrganisationFoldersUnchanged(2, IMAP_TEMPLATES);
    }

    @Test
    void imapUserOfAnotherDomainShouldNotCreateOrganisationFolders() throws Exception {
        TestIMAPClient client = imap(cedric);

        for (String name : templatesNames()) {
            assertThat(client.sendCommand("CREATE \"" + name + "\"")).doesNotContain("OK CREATE completed");
            assertThat(client.sendCommand("CREATE \"" + name + ".Mine\"")).doesNotContain("OK CREATE completed");
        }
        assertThat(exists(OrganisationFolders.templates(otherDomain))).isFalse();
        assertThat(exists(organisationFolder(otherDomain, "Templates.Mine"))).isFalse();
        assertThat(exists(organisationFolder(domain, "Templates.Mine"))).isFalse();
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void imapUserOfAnotherDomainShouldNotRenameOrDeleteTheOrganisationFolder() throws Exception {
        createSalesTemplates();
        TestIMAPClient client = imap(cedric);

        for (String name : templatesNames()) {
            assertThat(client.sendCommand("RENAME \"" + name + ".Sales\" \"" + name + ".Renamed\"")).doesNotContain("OK RENAME completed");
            assertThat(client.sendCommand("RENAME \"" + name + "\" \"Renamed\"")).doesNotContain("OK RENAME completed");
            assertThat(client.sendCommand("DELETE \"" + name + ".Sales\"")).doesNotContain("OK DELETE completed");
            assertThat(client.sendCommand("DELETE \"" + name + "\"")).doesNotContain("OK DELETE completed");
        }
        assertThat(exists(salesTemplates())).isTrue();
        assertThat(exists(organisationFolder(domain, "Templates.Renamed"))).isFalse();
        assertThat(exists(templates)).isTrue();
        assertThat(exists(MailboxPath.forUser(cedric, "Renamed"))).isFalse();
        assertOrganisationFoldersWithSalesUnchanged();
    }

    @Test
    void imapUserOfAnotherDomainShouldNotSetAcl() throws Exception {
        TestIMAPClient client = imap(cedric);

        for (String name : templatesNames()) {
            assertThat(client.sendCommand("SETACL \"" + name + "\" \"" + cedric.asString() + "\" \"lrswipkxtea\"")).doesNotContain("OK SETACL completed");
            assertThat(client.sendCommand("SETACL \"" + name + "\" \"" + alice.asString() + "\" \"lrswipkxtea\"")).doesNotContain("OK SETACL completed");
        }
        assertOrganisationFoldersUnchanged();
    }

    @Test
    void imapFullDomainPathShouldNotLetAUserOfAnotherDomainWrite() throws Exception {
        createSalesTemplates();
        withFullDomainPaths(() -> {
            TestIMAPClient client = imap(cedric);
            client.sendCommand("SELECT INBOX");

            for (String name : templatesNames()) {
                assertThat(client.sendCommand("APPEND \"" + name + "\" {5+}\r\nhello")).doesNotContain("OK APPEND completed");
                assertThat(client.sendCommand("COPY 1 \"" + name + "\"")).doesNotContain("OK COPY completed");
                assertThat(client.sendCommand("MOVE 1 \"" + name + "\"")).doesNotContain("OK MOVE completed");
                assertThat(client.sendCommand("CREATE \"" + name + ".Mine\"")).doesNotContain("OK CREATE completed");
                assertThat(client.sendCommand("RENAME \"" + name + ".Sales\" \"" + name + ".Renamed\"")).doesNotContain("OK RENAME completed");
                assertThat(client.sendCommand("RENAME \"" + name + "\" \"Renamed\"")).doesNotContain("OK RENAME completed");
                assertThat(client.sendCommand("DELETE \"" + name + ".Sales\"")).doesNotContain("OK DELETE completed");
                assertThat(client.sendCommand("DELETE \"" + name + "\"")).doesNotContain("OK DELETE completed");
                assertThat(client.sendCommand("SETACL \"" + name + "\" \"" + cedric.asString() + "\" \"lrswipkxtea\"")).doesNotContain("OK SETACL completed");
                assertThat(client.sendCommand("SETACL \"" + name + "\" \"" + alice.asString() + "\" \"lrswipkxtea\"")).doesNotContain("OK SETACL completed");
                assertThat(client.sendCommand("MYRIGHTS \"" + name + "\"")).doesNotContain("* MYRIGHTS");
                assertThat(client.sendCommand("GETACL \"" + name + "\"")).doesNotContain("* ACL");
            }
        });

        assertThat(exists(organisationFolder(domain, "Templates.Mine"))).isFalse();
        assertThat(exists(organisationFolder(domain, "Templates.Renamed"))).isFalse();
        assertThat(exists(MailboxPath.forUser(cedric, "Renamed"))).isFalse();
        assertOrganisationFoldersWithSalesUnchanged();
        assertThat(messageCount(cedric, "INBOX")).isEqualTo(1);
    }

    @Test
    void jmapUserOfAnotherDomainShouldNotChangeTheTemplates() throws Exception {
        assertRefused(emailSet(cedric, "\"update\": {\"" + templateMessageId + "\": {\"keywords/$flagged\": true}}"), "notUpdated", templateMessageId);
        assertRefused(emailSet(cedric, "\"destroy\": [\"" + templateMessageId + "\"]"), "notDestroyed", templateMessageId);
        assertRefused(emailSet(cedric, "\"create\": {\"k1\": {\"mailboxIds\": {\"" + templatesId.serialize() + "\": true}, \"subject\": \"forged\"}}"), "notCreated", "k1");
        assertRefused(emailSet(cedric, "\"update\": {\"" + cedricMessageId + "\": {\"mailboxIds/" + templatesId.serialize() + "\": true}}"), "notUpdated", cedricMessageId);
        assertRefused(emailSet(cedric, "\"update\": {\"" + cedricMessageId + "\": {\"mailboxIds\": {\"" + templatesId.serialize() + "\": true}}}"), "notUpdated", cedricMessageId);
        assertOrganisationFoldersUnchanged();
        assertThat(messageCount(cedric, "INBOX")).isEqualTo(1);
    }

    @Test
    void jmapUserOfAnotherDomainShouldNotChangeTheOrganisationFolder() throws Exception {
        MailboxId salesId = createSalesTemplates();
        assertRefused(mailboxSet(cedric, "\"destroy\": [\"" + salesId.serialize() + "\"], \"onDestroyRemoveEmails\": true"), "notDestroyed", salesId.serialize());
        assertRefused(mailboxSet(cedric, "\"update\": {\"" + salesId.serialize() + "\": {\"name\": \"Renamed\"}}"), "notUpdated", salesId.serialize());
        assertThat(exists(salesTemplates())).isTrue();
        assertRefused(mailboxSet(cedric, "\"create\": {\"k1\": {\"name\": \"Mine\", \"parentId\": \"" + templatesId.serialize() + "\"}}"), "notCreated", "k1");
        assertRefused(mailboxSet(cedric, "\"update\": {\"" + templatesId.serialize() + "\": {\"name\": \"Renamed\"}}"), "notUpdated", templatesId.serialize());
        assertRefused(mailboxSet(cedric, "\"update\": {\"" + templatesId.serialize() + "\": {\"isSubscribed\": true}}"), "notUpdated", templatesId.serialize());
        assertRefused(mailboxSet(cedric, "\"destroy\": [\"" + templatesId.serialize() + "\"], \"onDestroyRemoveEmails\": true"), "notDestroyed", templatesId.serialize());
        assertThat(exists(organisationFolder(domain, "Templates.Mine"))).isFalse();
        assertThat(jmapTemplatesMailbox(cedric)).isEmpty();
        assertOrganisationFoldersWithSalesUnchanged();
    }

    // Each user can hide an organisation folder, for themselves only

    @Test
    void imapUnsubscribeShouldHideTheOrganisationFolderForThatUserOnly() throws Exception {
        assertThat(imap(bob).sendCommand("UNSUBSCRIBE \"" + IMAP_TEMPLATES + "\"")).contains("OK UNSUBSCRIBE completed");

        assertThat(imap(bob).sendCommand("LSUB \"\" \"*\"")).doesNotContain(IMAP_TEMPLATES);
        assertThat(imap(bob).sendCommand("LIST \"\" \"*\"")).contains("\"" + IMAP_TEMPLATES + "\"");
        assertThat(imap(alice).sendCommand("LSUB \"\" \"*\"")).contains("\"" + IMAP_TEMPLATES + "\"");
    }

    @Test
    void imapSubscribeShouldShowAHiddenOrganisationFolderAgain() throws Exception {
        imap(bob).sendCommand("UNSUBSCRIBE \"" + IMAP_TEMPLATES + "\"");
        assertThat(imap(bob).sendCommand("LSUB \"\" \"*\"")).doesNotContain(IMAP_TEMPLATES);

        assertThat(imap(bob).sendCommand("SUBSCRIBE \"" + IMAP_TEMPLATES + "\"")).contains("OK SUBSCRIBE completed");

        assertThat(imap(bob).sendCommand("LSUB \"\" \"*\"")).contains("\"" + IMAP_TEMPLATES + "\"");
    }

    @Test
    void imapUnsubscribeShouldHideTheSubFoldersToo() throws Exception {
        createSalesTemplates();
        String sales = IMAP_TEMPLATES + ".Sales";

        imap(bob).sendCommand("UNSUBSCRIBE \"" + IMAP_TEMPLATES + "\"");

        AWAIT.untilAsserted(() -> assertThat(imap(bob).sendCommand("LSUB \"\" \"*\""))
            .doesNotContain("\"" + IMAP_TEMPLATES + "\"")
            .doesNotContain("\"" + sales + "\""));
        assertThat(imap(bob).sendCommand("LIST \"\" \"*\"")).contains("\"" + sales + "\"");
        assertThat(imap(alice).sendCommand("LSUB \"\" \"*\""))
            .contains("\"" + IMAP_TEMPLATES + "\"")
            .contains("\"" + sales + "\"");
    }

    @Test
    void jmapMailboxGetShouldShowTheUnsubscribedOrganisationFolderAsNotSubscribed() throws Exception {
        imap(bob).sendCommand("UNSUBSCRIBE \"" + IMAP_TEMPLATES + "\"");

        assertThat(jmapTemplatesMailbox(bob).orElseThrow().get("isSubscribed").asBoolean()).isFalse();
        assertThat(jmapTemplatesMailbox(alice).orElseThrow().get("isSubscribed").asBoolean()).isTrue();
    }

    @Test
    void jmapMailboxSetShouldHideTheOrganisationFolder() throws Exception {
        JsonNode response = mailboxSet(bob, "\"update\": {\"" + templatesId.serialize() + "\": {\"isSubscribed\": false}}");

        assertThat(response.get("updated").has(templatesId.serialize())).as(response.toString()).isTrue();
        assertThat(jmapTemplatesMailbox(bob).orElseThrow().get("isSubscribed").asBoolean()).isFalse();
        assertThat(imap(bob).sendCommand("LSUB \"\" \"*\"")).doesNotContain(IMAP_TEMPLATES);
        assertThat(jmapTemplatesMailbox(alice).orElseThrow().get("isSubscribed").asBoolean()).isTrue();
    }

    @Test
    void jmapMailboxSetShouldShowAHiddenOrganisationFolderAgain() throws Exception {
        mailboxSet(bob, "\"update\": {\"" + templatesId.serialize() + "\": {\"isSubscribed\": false}}");
        assertThat(jmapTemplatesMailbox(bob).orElseThrow().get("isSubscribed").asBoolean()).isFalse();

        JsonNode response = mailboxSet(bob, "\"update\": {\"" + templatesId.serialize() + "\": {\"isSubscribed\": true}}");

        assertThat(response.get("updated").has(templatesId.serialize())).as(response.toString()).isTrue();
        assertThat(jmapTemplatesMailbox(bob).orElseThrow().get("isSubscribed").asBoolean()).isTrue();
        assertThat(imap(bob).sendCommand("LSUB \"\" \"*\"")).contains("\"" + IMAP_TEMPLATES + "\"");
    }

    @Test
    void imapUnsubscribeShouldShowInTheMailboxChangesOfThatUser() throws Exception {
        String bobState = mailboxState(bob);
        String aliceState = mailboxState(alice);

        imap(bob).sendCommand("UNSUBSCRIBE \"" + IMAP_TEMPLATES + "\"");

        AWAIT.untilAsserted(() -> assertThat(ids(mailboxChanges(bob, bobState), "updated"))
            .contains(templatesId.serialize()));
        // Also once the listener had the time to record a change for alice
        AWAIT.during(Duration.ofSeconds(1)).untilAsserted(() -> {
            JsonNode aliceChanges = mailboxChanges(alice, aliceState);
            assertThat(aliceChanges.has("newState")).as(aliceChanges.toString()).isTrue();
            assertThat(ids(aliceChanges, "created")).doesNotContain(templatesId.serialize());
            assertThat(ids(aliceChanges, "updated")).doesNotContain(templatesId.serialize());
            assertThat(ids(aliceChanges, "destroyed")).doesNotContain(templatesId.serialize());
        });
    }

    @Test
    void jmapSubscribeShouldShowInTheMailboxChangesOfThatUser() throws Exception {
        String initialState = mailboxState(bob);
        mailboxSet(bob, "\"update\": {\"" + templatesId.serialize() + "\": {\"isSubscribed\": false}}");
        // The change of the unsubscription is recorded: the state taken next comes after it
        AWAIT.untilAsserted(() -> assertThat(ids(mailboxChanges(bob, initialState), "updated"))
            .contains(templatesId.serialize()));
        assertThat(jmapTemplatesMailbox(bob).orElseThrow().get("isSubscribed").asBoolean()).isFalse();
        String bobState = mailboxState(bob);

        mailboxSet(bob, "\"update\": {\"" + templatesId.serialize() + "\": {\"isSubscribed\": true}}");

        AWAIT.untilAsserted(() -> assertThat(ids(mailboxChanges(bob, bobState), "updated"))
            .contains(templatesId.serialize()));
    }

    // The owner is a system account

    @Test
    void anAccountShouldNotBeCreatedWithTheOrganisationFoldersName() throws Exception {
        given(WebAdminUtils.buildRequestSpecification(server.getProbe(WebAdminGuiceProbe.class).getWebAdminPort()).build())
            .body("{\"password\": \"secret\"}")
        .when()
            .put("/users/" + OrganisationFolders.owner(domain).asString())
        .then()
            .statusCode(409);

        assertThat(List.of(server.getProbe(DataProbeImpl.class).listUsers()))
            .doesNotContain(OrganisationFolders.owner(domain).asString());
    }
}
