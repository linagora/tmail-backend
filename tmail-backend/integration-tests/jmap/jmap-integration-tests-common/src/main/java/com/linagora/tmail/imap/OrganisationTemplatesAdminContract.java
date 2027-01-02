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
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
import org.apache.james.mailbox.model.MailboxConstants;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mime4j.dom.Message;
import org.apache.james.modules.MailboxProbeImpl;
import org.apache.james.modules.protocols.ImapGuiceProbe;
import org.apache.james.util.Port;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.TestIMAPClient;
import org.apache.james.utils.WebAdminGuiceProbe;
import org.apache.james.webadmin.WebAdminUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableSet;
import com.google.common.hash.Hashing;
import com.linagora.tmail.organisation.OrganisationFolders;

import io.restassured.http.ContentType;

/// What an admin of the organisation templates, chosen through webadmin, can do over IMAP and JMAP.
/// What the other users of the domain can do is covered by [OrganisationFoldersContract].
///
/// The server may be shared by the tests of a class: each test uses a domain of its own.
public abstract class OrganisationTemplatesAdminContract {
    private record Template(String subject, Set<String> flags) {
        static Template of(String subject, String... flags) {
            return new Template(subject, ImmutableSet.copyOf(flags));
        }
    }

    private static final String PASSWORD = "secret";
    private static final String IMAP_HOST = "127.0.0.1";
    private static final String IMAP_TEMPLATES = "#OrganisationFolders.Templates";
    private static final String SEEN = "\\Seen";
    private static final Template WELCOME = Template.of("Welcome", SEEN);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Pattern FETCHED_TEMPLATE = Pattern.compile("FLAGS \\(([^)]*)\\).*?Subject: ([^\\r\\n]*)", Pattern.DOTALL);
    private static final Pattern LISTED_NAME = Pattern.compile("\\* LIST \\([^)]*\\) \"[^\"]*\" \"([^\"]*)\"");

    @RegisterExtension
    TestIMAPClient imapClient = new TestIMAPClient();

    @RegisterExtension
    TestIMAPClient readerClient = new TestIMAPClient();

    private GuiceJamesServer server;
    private Domain domain;
    private Username admin;
    private Username reader;
    private String adminAccountId;
    private String templatesId;
    private String welcomeId;

    @BeforeEach
    void setUp(GuiceJamesServer server) throws Exception {
        this.server = server;
        domain = Domain.of("domain" + UUID.randomUUID().toString().substring(0, 8) + ".tld");
        admin = Username.fromLocalPartWithDomain("bob", domain);
        reader = Username.fromLocalPartWithDomain("alice", domain);
        adminAccountId = Hashing.sha256().hashString(admin.asString(), StandardCharsets.UTF_8).toString();
        server.getProbe(DataProbeImpl.class).fluent()
            .addDomain(domain.asString())
            .addUser(admin.asString(), PASSWORD)
            .addUser(reader.asString(), PASSWORD);

        createTemplatesMailbox();
        grantAdmin();
        welcomeId = addWelcomeTemplate();
    }

    @Test
    @Tag(CategoryTags.BASIC_FEATURE)
    void imapAdminShouldEditATemplate() throws Exception {
        TestIMAPClient client = imap(admin);
        client.sendCommand("SELECT \"" + IMAP_TEMPLATES + "\"");

        // Mail clients edit a message by adding its new version, then removing the old one
        assertThat(appendTemplate(client, "Welcome v2", SEEN)).contains("OK [APPENDUID");
        assertThat(client.sendCommand("STORE 1 +FLAGS (\\Deleted)")).contains("OK STORE completed");
        assertThat(client.sendCommand("EXPUNGE")).contains("OK EXPUNGE completed");

        assertThat(templatesSeenByAReader()).containsExactly(Template.of("Welcome v2", SEEN));
    }

    @Test
    void imapAdminShouldChangeFlagsAndKeywords() throws Exception {
        TestIMAPClient client = imap(admin);
        client.sendCommand("SELECT \"" + IMAP_TEMPLATES + "\"");

        assertThat(client.sendCommand("STORE 1 FLAGS (\\Flagged sales)")).contains("OK STORE completed");

        assertThat(templatesSeenByAReader()).containsExactly(Template.of("Welcome", "\\Flagged", "sales"));
    }

    @Test
    void imapRevokedAdminShouldOnlyRead() throws Exception {
        revokeAdmin();
        TestIMAPClient client = imap(admin);

        assertThat(client.sendCommand("SELECT \"" + IMAP_TEMPLATES + "\"")).contains("[READ-ONLY]");
        assertThat(client.sendCommand("FETCH 1 (BODY.PEEK[HEADER.FIELDS (SUBJECT)])")).contains("Subject: Welcome");
        assertThat(appendTemplate(client, "Goodbye", SEEN)).doesNotContain("OK [APPENDUID");
        assertThat(client.sendCommand("STORE 1 +FLAGS (\\Deleted)")).doesNotContain("OK STORE completed");
        assertThat(client.sendCommand("STORE 1 -FLAGS (\\Seen)")).doesNotContain("OK STORE completed");
        assertThat(templatesSeenByAReader()).containsExactly(WELCOME);
    }

    @Test
    void imapAdminShouldNotCreateFolders() throws Exception {
        TestIMAPClient client = imap(admin);

        assertThat(client.sendCommand("CREATE \"" + IMAP_TEMPLATES + ".Sales\"")).doesNotContain("OK CREATE completed");
        assertThat(client.sendCommand("CREATE \"#OrganisationFolders.Other\"")).doesNotContain("OK CREATE completed");

        assertThat(foldersSeenByAReader()).containsExactly(IMAP_TEMPLATES);
    }

    @Test
    void imapAdminShouldNotRenameFolders() throws Exception {
        createSalesSubFolder();
        TestIMAPClient client = imap(admin);

        assertThat(client.sendCommand("RENAME \"" + IMAP_TEMPLATES + "\" \"#OrganisationFolders.Renamed\"")).doesNotContain("OK RENAME completed");
        assertThat(client.sendCommand("RENAME \"" + IMAP_TEMPLATES + ".Sales\" \"" + IMAP_TEMPLATES + ".Renamed\"")).doesNotContain("OK RENAME completed");

        assertThat(foldersSeenByAReader()).containsExactlyInAnyOrder(IMAP_TEMPLATES, IMAP_TEMPLATES + ".Sales");
    }

    @Test
    void imapAdminShouldNotDeleteFolders() throws Exception {
        createSalesSubFolder();
        TestIMAPClient client = imap(admin);

        assertThat(client.sendCommand("DELETE \"" + IMAP_TEMPLATES + ".Sales\"")).doesNotContain("OK DELETE completed");
        assertThat(client.sendCommand("DELETE \"" + IMAP_TEMPLATES + "\"")).doesNotContain("OK DELETE completed");

        assertThat(foldersSeenByAReader()).containsExactlyInAnyOrder(IMAP_TEMPLATES, IMAP_TEMPLATES + ".Sales");
    }

    @Test
    void imapAdminShouldNotGrantRights() throws Exception {
        assertThat(imap(admin).sendCommand("SETACL \"" + IMAP_TEMPLATES + "\" \"" + reader.asString() + "\" \"lrswite\""))
            .doesNotContain("OK SETACL completed");

        assertThat(imap(reader).sendCommand("MYRIGHTS \"" + IMAP_TEMPLATES + "\"")).contains("\"lr\"");
    }

    @Test
    @Tag(CategoryTags.BASIC_FEATURE)
    void jmapAdminShouldEditATemplate() throws Exception {
        JsonNode response = jmapAsAdmin("""
            ["Email/set", {
              "accountId": "%s",
              "create": {
                "v2": {
                  "mailboxIds": {"%s": true},
                  "keywords": {"$seen": true},
                  "subject": "Welcome v2"
                }
              },
              "destroy": ["%s"]
            }, "c1"]""".formatted(adminAccountId, templatesId, welcomeId));

        assertThat(response.at("/created/v2/id").isTextual()).as(response.toString()).isTrue();
        assertThat(response.at("/destroyed/0").asText()).as(response.toString()).isEqualTo(welcomeId);
        assertThat(templatesSeenByAReader()).containsExactly(Template.of("Welcome v2", SEEN));
    }

    @Test
    void jmapAdminShouldChangeKeywords() throws Exception {
        JsonNode response = jmapAsAdmin("""
            ["Email/set", {
              "accountId": "%s",
              "update": {"%s": {"keywords": {"$flagged": true, "sales": true}}}
            }, "c1"]""".formatted(adminAccountId, welcomeId));

        assertThat(response.path("updated").has(welcomeId)).as(response.toString()).isTrue();
        assertThat(templatesSeenByAReader()).containsExactly(Template.of("Welcome", "\\Flagged", "sales"));
    }

    @Test
    void jmapRevokedAdminShouldOnlyRead() throws Exception {
        revokeAdmin();

        JsonNode readResponse = jmapAsAdmin("""
            ["Email/get", {
              "accountId": "%s",
              "ids": ["%s"],
              "properties": ["subject"]
            }, "c1"]""".formatted(adminAccountId, welcomeId));
        JsonNode createResponse = jmapAsAdmin("""
            ["Email/set", {
              "accountId": "%s",
              "create": {"goodbye": {"mailboxIds": {"%s": true}, "subject": "Goodbye"}}
            }, "c1"]""".formatted(adminAccountId, templatesId));
        JsonNode updateResponse = jmapAsAdmin("""
            ["Email/set", {
              "accountId": "%s",
              "update": {"%s": {"keywords/$seen": null}}
            }, "c1"]""".formatted(adminAccountId, welcomeId));
        JsonNode destroyResponse = jmapAsAdmin("""
            ["Email/set", {
              "accountId": "%s",
              "destroy": ["%s"]
            }, "c1"]""".formatted(adminAccountId, welcomeId));

        assertThat(readResponse.at("/list/0/subject").asText()).as(readResponse.toString()).isEqualTo("Welcome");
        assertThat(createResponse.path("notCreated").has("goodbye")).as(createResponse.toString()).isTrue();
        assertThat(updateResponse.path("notUpdated").has(welcomeId)).as(updateResponse.toString()).isTrue();
        assertThat(destroyResponse.path("notDestroyed").has(welcomeId)).as(destroyResponse.toString()).isTrue();
        assertThat(templatesSeenByAReader()).containsExactly(WELCOME);
    }

    @Test
    void jmapAdminShouldNotCreateFolders() throws Exception {
        JsonNode response = jmapAsAdmin("""
            ["Mailbox/set", {
              "accountId": "%s",
              "create": {"sales": {"name": "Sales", "parentId": "%s"}}
            }, "c1"]""".formatted(adminAccountId, templatesId));

        assertThat(response.path("notCreated").has("sales")).as(response.toString()).isTrue();
        assertThat(foldersSeenByAReader()).containsExactly(IMAP_TEMPLATES);
    }

    @Test
    void jmapAdminShouldNotRenameFolders() throws Exception {
        String salesId = createSalesSubFolder();

        JsonNode response = jmapAsAdmin("""
            ["Mailbox/set", {
              "accountId": "%s",
              "update": {
                "%s": {"name": "Renamed"},
                "%s": {"name": "Renamed"}
              }
            }, "c1"]""".formatted(adminAccountId, templatesId, salesId));

        assertThat(fieldNames(response.path("notUpdated"))).as(response.toString()).containsExactlyInAnyOrder(templatesId, salesId);
        assertThat(foldersSeenByAReader()).containsExactlyInAnyOrder(IMAP_TEMPLATES, IMAP_TEMPLATES + ".Sales");
    }

    @Test
    void jmapAdminShouldNotDeleteFolders() throws Exception {
        String salesId = createSalesSubFolder();

        JsonNode response = jmapAsAdmin("""
            ["Mailbox/set", {
              "accountId": "%s",
              "destroy": ["%s", "%s"],
              "onDestroyRemoveEmails": true
            }, "c1"]""".formatted(adminAccountId, salesId, templatesId));

        assertThat(fieldNames(response.path("notDestroyed"))).as(response.toString()).containsExactlyInAnyOrder(templatesId, salesId);
        assertThat(foldersSeenByAReader()).containsExactlyInAnyOrder(IMAP_TEMPLATES, IMAP_TEMPLATES + ".Sales");
    }

    private void createTemplatesMailbox() {
        webadminPut("/domains/" + domain.asString() + "/organisation-templates");
        MailboxPath templates = OrganisationFolders.templates(domain);
        templatesId = server.getProbe(MailboxProbeImpl.class)
            .getMailboxId(templates.getNamespace(), templates.getUser().asString(), templates.getName())
            .serialize();
    }

    private void grantAdmin() {
        webadminPut(adminPath());
    }

    private void revokeAdmin() {
        given(WebAdminUtils.buildRequestSpecification(webadminPort()).build())
        .when()
            .delete(adminPath())
        .then()
            .statusCode(204);
    }

    private void webadminPut(String path) {
        given(WebAdminUtils.buildRequestSpecification(webadminPort()).build())
        .when()
            .put(path)
        .then()
            .statusCode(204);
    }

    private String adminPath() {
        return "/domains/" + domain.asString() + "/organisation-templates/admins/" + admin.asString();
    }

    private Port webadminPort() {
        return server.getProbe(WebAdminGuiceProbe.class).getWebAdminPort();
    }

    private String addWelcomeTemplate() throws Exception {
        MailboxPath templates = OrganisationFolders.templates(domain);
        return server.getProbe(MailboxProbeImpl.class).appendMessage(templates.getUser().asString(), templates,
                MessageManager.AppendCommand.builder()
                    .withFlags(new Flags(Flags.Flag.SEEN))
                    .build(Message.Builder.of()
                        .setSubject("Welcome")
                        .setBody("Dear customer", StandardCharsets.UTF_8)))
            .getMessageId()
            .serialize();
    }

    // No webadmin route creates sub-folders yet: created as the owner
    private String createSalesSubFolder() {
        return server.getProbe(MailboxProbeImpl.class)
            .createMailbox(new MailboxPath(OrganisationFolders.NAMESPACE(), OrganisationFolders.owner(domain),
                OrganisationFolders.TEMPLATES() + MailboxConstants.FOLDER_DELIMITER + "Sales"))
            .serialize();
    }

    private TestIMAPClient imap(Username user) throws Exception {
        return connect(imapClient, user);
    }

    private TestIMAPClient connect(TestIMAPClient client, Username user) throws Exception {
        client.close();
        return client.connect(IMAP_HOST, server.getProbe(ImapGuiceProbe.class).getImapPort())
            .login(user, PASSWORD);
    }

    private String appendTemplate(TestIMAPClient client, String subject, String flags) throws Exception {
        String message = "Subject: " + subject + "\r\n\r\nDear customer";
        return client.sendCommand("APPEND \"" + IMAP_TEMPLATES + "\" (" + flags + ") {" + message.length() + "+}\r\n" + message);
    }

    private List<Template> templatesSeenByAReader() throws Exception {
        TestIMAPClient client = connect(readerClient, reader);
        client.sendCommand("EXAMINE \"" + IMAP_TEMPLATES + "\"");
        return FETCHED_TEMPLATE.matcher(client.sendCommand("FETCH 1:* (FLAGS BODY.PEEK[HEADER.FIELDS (SUBJECT)])"))
            .results()
            .map(match -> new Template(match.group(2), withoutRecent(match.group(1))))
            .toList();
    }

    // \Recent depends on the session that reads, not on the template
    private static Set<String> withoutRecent(String flags) {
        return Splitter.on(' ').omitEmptyStrings().splitToStream(flags)
            .filter(flag -> !flag.equals("\\Recent"))
            .collect(ImmutableSet.toImmutableSet());
    }

    private List<String> foldersSeenByAReader() throws Exception {
        return LISTED_NAME.matcher(connect(readerClient, reader).sendCommand("LIST \"\" \"#OrganisationFolders.*\""))
            .results()
            .map(match -> match.group(1))
            .toList();
    }

    private JsonNode jmapAsAdmin(String methodCall) throws Exception {
        String response = given(Fixture.baseRequestSpecBuilder(server)
                .setAuth(Fixture.authScheme(new UserCredential(admin, PASSWORD)))
                .build())
            .header("Accept", Fixture.ACCEPT_RFC8621_VERSION_HEADER())
            .body("""
                {
                  "using": ["urn:ietf:params:jmap:core", "urn:ietf:params:jmap:mail", "urn:apache:james:params:jmap:mail:shares"],
                  "methodCalls": [%s]
                }""".formatted(methodCall))
        .when()
            .post()
        .then()
            .statusCode(200)
            .contentType(ContentType.JSON)
            .extract()
            .body()
            .asString();
        return OBJECT_MAPPER.readTree(response).at("/methodResponses/0/1");
    }

    private static List<String> fieldNames(JsonNode node) {
        Iterable<String> names = node::fieldNames;
        return StreamSupport.stream(names.spliterator(), false).toList();
    }
}
