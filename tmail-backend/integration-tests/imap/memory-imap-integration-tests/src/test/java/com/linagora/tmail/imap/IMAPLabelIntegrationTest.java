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

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.concurrent.TimeUnit;

import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerBuilder;
import org.apache.james.JamesServerExtension;
import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.jmap.change.StateChangeEvent;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.modules.MailboxProbeImpl;
import org.apache.james.modules.protocols.ImapGuiceProbe;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.GuiceProbe;
import org.apache.james.utils.TestIMAPClient;
import org.awaitility.Awaitility;
import org.awaitility.Durations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.james.common.probe.JmapGuiceLabelProbe;
import com.linagora.tmail.james.jmap.label.LabelLimit;
import com.linagora.tmail.james.jmap.model.Color;
import com.linagora.tmail.james.jmap.model.DisplayName;
import com.linagora.tmail.james.jmap.model.Label;
import com.linagora.tmail.james.jmap.model.LabelCreationRequest;

import scala.Option;
import scala.jdk.javaapi.OptionConverters;

class IMAPLabelIntegrationTest {
    static final String DOMAIN = "domain.tld";
    static final Username ALICE = Username.of("alice@" + DOMAIN);
    static final Username BOB = Username.of("bob@" + DOMAIN);
    static final String PASSWORD = "secret";
    static final String IMAP_HOST = "127.0.0.1";

    @RegisterExtension
    static JamesServerExtension jamesServerExtension = new JamesServerBuilder<MemoryConfiguration>(tmpDir ->
        MemoryConfiguration.builder()
            .workingDirectory(tmpDir)
            .configurationFromClasspath()
            .usersRepository(DEFAULT)
            .build())
        .server(configuration -> MemoryServer.createServer(configuration)
            .overrideWith(binder -> {
                Multibinder<GuiceProbe> probes = Multibinder.newSetBinder(binder, GuiceProbe.class);
                probes.addBinding().to(JmapGuiceLabelProbe.class);
                probes.addBinding().to(JmapEventBusProbe.class);
            }))
        .build();

    @RegisterExtension
    TestIMAPClient imapClient = new TestIMAPClient();

    int imapPort;

    @BeforeEach
    void setUp(GuiceJamesServer server) throws Exception {
        server.getProbe(DataProbeImpl.class).fluent()
            .addDomain(DOMAIN)
            .addUser(ALICE.asString(), PASSWORD)
            .addUser(BOB.asString(), PASSWORD);
        server.getProbe(MailboxProbeImpl.class).createMailbox(MailboxPath.inbox(ALICE));

        imapPort = server.getProbe(ImapGuiceProbe.class).getImapPort();
    }

    private Label createLabel(GuiceJamesServer server, Username username, String displayName, String color, boolean readOnly) {
        return server.getProbe(JmapGuiceLabelProbe.class)
            .addLabel(username, new LabelCreationRequest(
                new DisplayName(displayName),
                Option.apply(color == null ? null : new Color(color)),
                OptionConverters.toScala(Optional.of("A description")),
                readOnly));
    }

    private TestIMAPClient aliceClient() throws Exception {
        return enabledClient(ALICE);
    }

    private TestIMAPClient enabledClient(Username username) throws Exception {
        TestIMAPClient client = imapClient.connect(IMAP_HOST, imapPort)
            .login(username, PASSWORD);
        client.sendCommand("ENABLE X-TMAIL");
        return client;
    }

    @Test
    void capabilityShouldAdvertiseLabel() throws Exception {
        assertThat(imapClient.connect(IMAP_HOST, imapPort).capability())
            .contains("X-TMAIL-LABEL");
    }

    @Test
    void listShouldReturnNoLabelByDefault() throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-LIST"))
            .doesNotContain("* X-TMAIL-LABEL")
            .contains("OK X-TMAIL-LABEL-LIST completed.");
    }

    @Test
    void listShouldReturnLabels(GuiceJamesServer server) throws Exception {
        Label work = createLabel(server, ALICE, "Work", "#FF0000", false);
        Label personal = createLabel(server, ALICE, "Personal", null, true);

        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-LIST"))
            .contains("* X-TMAIL-LABEL \"" + work.id().serialize() + "\" \"Work\" \"#FF0000\" \"" + work.keyword() + "\" \"A description\" READ-WRITE")
            .contains("* X-TMAIL-LABEL \"" + personal.id().serialize() + "\" \"Personal\" NIL \"" + personal.keyword() + "\" \"A description\" READ-ONLY")
            .contains("OK X-TMAIL-LABEL-LIST completed.");
    }

    @Test
    void listShouldNotReturnLabelsOfOtherUsers(GuiceJamesServer server) throws Exception {
        createLabel(server, BOB, "Bob's", "#FF0000", false);

        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-LIST"))
            .doesNotContain("* X-TMAIL-LABEL");
    }

    @Test
    void createShouldCreateTheLabel(GuiceJamesServer server) throws Exception {
        String response = aliceClient().sendCommand("X-TMAIL-LABEL-CREATE \"Work\" \"#FF00AA\" NIL \"Work stuff\"");

        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE))
            .singleElement()
            .satisfies(label -> {
                assertThat(label.displayName().value()).isEqualTo("Work");
                assertThat(label.color()).isEqualTo(Option.apply(new Color("#FF00AA")));
                assertThat(label.description()).isEqualTo(Option.apply("Work stuff"));
                assertThat(response)
                    .contains("* X-TMAIL-LABEL \"" + label.id().serialize() + "\" \"Work\" \"#FF00AA\" \"" + label.keyword() + "\" \"Work stuff\" READ-WRITE")
                    .contains("OK X-TMAIL-LABEL-CREATE completed.");
            });
    }

    @Test
    void createShouldAcceptOnlyADisplayName(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-CREATE Work"))
            .contains("OK X-TMAIL-LABEL-CREATE completed.");

        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE))
            .singleElement()
            .satisfies(label -> {
                assertThat(label.displayName().value()).isEqualTo("Work");
                assertThat(label.color().isEmpty()).isTrue();
                assertThat(label.description().isEmpty()).isTrue();
            });
    }

    @Test
    void createShouldUseTheGivenKeyword(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-CREATE \"Work\" \"#FF00AA\" \"work\" NIL"))
            .contains("* X-TMAIL-LABEL \"work\" \"Work\" \"#FF00AA\" \"work\" NIL READ-WRITE")
            .contains("OK X-TMAIL-LABEL-CREATE completed.");

        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE))
            .singleElement()
            .satisfies(label -> assertThat(label.keyword()).isEqualTo("work"));
    }

    @Test
    void createShouldFailWhenTheUserHasTheMaximumCountOfLabels(GuiceJamesServer server) throws Exception {
        IntStream.range(0, LabelLimit.MAX_LABELS_PER_USER())
            .forEach(i -> createLabel(server, ALICE, "Label " + i, null, false));

        TestIMAPClient client = aliceClient();
        assertThat(client.sendCommand("X-TMAIL-LABEL-CREATE \"Work\""))
            .contains("NO X-TMAIL-LABEL-CREATE A user can not have more than 1000 labels");
        assertThat(client.sendCommand("X-TMAIL-LABEL-CREATE \"Work\" NIL \"work\""))
            .contains("NO X-TMAIL-LABEL-CREATE A user can not have more than 1000 labels");
    }

    @Test
    void createShouldFailWhenTheKeywordIsAlreadyALabel(GuiceJamesServer server) throws Exception {
        TestIMAPClient client = aliceClient();
        client.sendCommand("X-TMAIL-LABEL-CREATE \"Work\" NIL \"work\"");

        assertThat(client.sendCommand("X-TMAIL-LABEL-CREATE \"Other\" NIL \"work\""))
            .contains("NO X-TMAIL-LABEL-CREATE A label already exists for this keyword.");
        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE))
            .singleElement()
            .satisfies(label -> assertThat(label.displayName().value()).isEqualTo("Work"));
    }

    @Test
    void createShouldRejectInvalidColors(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-CREATE \"Work\" \"red\""))
            .contains("BAD X-TMAIL-LABEL-CREATE");
        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE)).isEmpty();
    }

    @Test
    void createShouldRejectEmptyDisplayNames(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-CREATE \"\""))
            .contains("BAD X-TMAIL-LABEL-CREATE");
        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE)).isEmpty();
    }

    @Test
    void createShouldRejectKeywordsThatAreNotValidIds(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-CREATE \"Important\" NIL \"$label1\""))
            .contains("BAD X-TMAIL-LABEL-CREATE");
        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE)).isEmpty();
    }

    @Test
    void createShouldRejectExtraArguments(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-CREATE \"Work\" NIL NIL NIL extra"))
            .contains("BAD X-TMAIL-LABEL-CREATE");
        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE)).isEmpty();
    }

    @Test
    void createdLabelsShouldBeExposedAsMetadata() throws Exception {
        TestIMAPClient client = aliceClient();
        client.sendCommand("X-TMAIL-LABEL-CREATE \"Work\" NIL \"work\"");

        assertThat(client.sendCommand("GETMETADATA \"INBOX\" (DEPTH infinity) /private/vendor/tmail/labels"))
            .contains("\"Work\"");
    }

    private void assertLabelStateChangeDispatched(List<Event> events) {
        Awaitility.await().atMost(10, TimeUnit.SECONDS).pollInterval(Durations.ONE_HUNDRED_MILLISECONDS)
            .untilAsserted(() -> assertThat(events)
                .singleElement()
                .isInstanceOfSatisfying(StateChangeEvent.class, event -> assertThat(event.map().keys().toString()).contains("LabelTypeName")));
    }

    @Test
    void createShouldNotifyJmapClients(GuiceJamesServer server) throws Exception {
        List<Event> events = server.getProbe(JmapEventBusProbe.class).listen(ALICE);

        aliceClient().sendCommand("X-TMAIL-LABEL-CREATE \"Work\"");

        assertLabelStateChangeDispatched(events);
    }

    @Test
    void createWithKeywordShouldNotifyJmapClients(GuiceJamesServer server) throws Exception {
        List<Event> events = server.getProbe(JmapEventBusProbe.class).listen(ALICE);

        aliceClient().sendCommand("X-TMAIL-LABEL-CREATE \"Work\" NIL \"work\"");

        assertLabelStateChangeDispatched(events);
    }

    @Test
    void deleteShouldNotifyJmapClients(GuiceJamesServer server) throws Exception {
        Label work = createLabel(server, ALICE, "Work", "#FF0000", false);
        List<Event> events = server.getProbe(JmapEventBusProbe.class).listen(ALICE);

        aliceClient().sendCommand("X-TMAIL-LABEL-DELETE \"" + work.id().serialize() + "\"");

        assertLabelStateChangeDispatched(events);
    }

    @Test
    void deleteShouldDeleteTheLabel(GuiceJamesServer server) throws Exception {
        Label work = createLabel(server, ALICE, "Work", "#FF0000", false);

        TestIMAPClient client = aliceClient();
        assertThat(client.sendCommand("X-TMAIL-LABEL-DELETE \"" + work.id().serialize() + "\""))
            .contains("OK X-TMAIL-LABEL-DELETE completed.");
        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE)).isEmpty();
        assertNoOtherResponseTo(client, "X-TMAIL-LABEL-DELETE");
    }

    @Test
    void deleteShouldFailWhenTheLabelDoesNotExist() throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-DELETE \"notfound\""))
            .contains("NO X-TMAIL-LABEL-DELETE No such label.");
    }

    @Test
    void deleteShouldNotDeleteLabelsOfOtherUsers(GuiceJamesServer server) throws Exception {
        Label bobs = createLabel(server, BOB, "Bob's", "#FF0000", false);

        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-DELETE \"" + bobs.id().serialize() + "\""))
            .contains("NO X-TMAIL-LABEL-DELETE No such label.");
        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(BOB)).hasSize(1);
    }

    @Test
    void deleteShouldFailWhenTheLabelIsReadOnly(GuiceJamesServer server) throws Exception {
        Label readOnly = createLabel(server, ALICE, "Locked", null, true);

        TestIMAPClient client = aliceClient();
        assertThat(client.sendCommand("X-TMAIL-LABEL-DELETE \"" + readOnly.id().serialize() + "\""))
            .contains("NO X-TMAIL-LABEL-DELETE The label is read-only.");
        assertThat(server.getProbe(JmapGuiceLabelProbe.class).listLabels(ALICE)).hasSize(1);
        assertNoOtherResponseTo(client, "X-TMAIL-LABEL-DELETE");
    }

    @Test
    void deleteShouldRejectInvalidIds() throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-LABEL-DELETE \"$label1\""))
            .contains("BAD X-TMAIL-LABEL-DELETE");
    }

    // A command answers once: a second tagged response would come before the answer to the next command.
    private void assertNoOtherResponseTo(TestIMAPClient client, String command) throws Exception {
        assertThat(client.sendCommand("NOOP"))
            .doesNotContain(command)
            .contains("OK NOOP completed.");
    }

    @Test
    void labelCommandsShouldBeRejectedWhenNotAuthenticated() throws Exception {
        TestIMAPClient client = imapClient.connect(IMAP_HOST, imapPort);

        assertThat(client.sendCommand("X-TMAIL-LABEL-LIST")).contains("NO X-TMAIL-LABEL-LIST");
        assertThat(client.sendCommand("X-TMAIL-LABEL-CREATE Work")).contains("NO X-TMAIL-LABEL-CREATE");
        assertThat(client.sendCommand("X-TMAIL-LABEL-DELETE work")).contains("NO X-TMAIL-LABEL-DELETE");
    }
}
