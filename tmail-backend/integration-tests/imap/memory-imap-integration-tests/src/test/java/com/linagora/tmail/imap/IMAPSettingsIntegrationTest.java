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
import static org.awaitility.Durations.ONE_HUNDRED_MILLISECONDS;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.james.common.probe.JmapSettingsProbe;
import com.linagora.tmail.james.jmap.settings.FixedLanguageReadOnlyPropertyProvider;
import com.linagora.tmail.james.jmap.settings.ReadOnlyPropertyProviderAggregator;

import scala.jdk.javaapi.CollectionConverters;

class IMAPSettingsIntegrationTest {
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
                probes.addBinding().to(JmapSettingsProbe.class);
                probes.addBinding().to(JmapEventBusProbe.class);
            })
            // "language" is a read-only setting, its value being "en"
            .overrideWith(binder -> binder.bind(ReadOnlyPropertyProviderAggregator.class)
                .toInstance(new ReadOnlyPropertyProviderAggregator(ImmutableSet.of(new FixedLanguageReadOnlyPropertyProvider())))))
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

    private TestIMAPClient aliceClient() throws Exception {
        return enabledClient(ALICE);
    }

    private Map<String, String> storedSettings(GuiceJamesServer server, Username username) {
        return Optional.ofNullable(server.getProbe(JmapSettingsProbe.class).get(username))
            .map(settings -> CollectionConverters.asJava(settings.settings()))
            .orElse(ImmutableMap.of())
            .entrySet()
            .stream()
            .collect(ImmutableMap.toImmutableMap(entry -> entry.getKey().asString(), entry -> entry.getValue().value()));
    }

    private TestIMAPClient enabledClient(Username username) throws Exception {
        TestIMAPClient client = imapClient.connect(IMAP_HOST, imapPort)
            .login(username, PASSWORD);
        client.sendCommand("ENABLE X-TMAIL");
        return client;
    }

    @Test
    void capabilityShouldAdvertiseSettings() throws Exception {
        assertThat(imapClient.connect(IMAP_HOST, imapPort).capability())
            .contains("X-TMAIL-SETTINGS");
    }

    @Test
    void getShouldReturnReadOnlySettingsByDefault() throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-GET"))
            .contains("* X-TMAIL-SETTINGS \"language\" \"en\" READ-ONLY")
            .contains("OK X-TMAIL-SETTINGS-GET completed.");
    }

    @Test
    void getShouldReturnUserSettings(GuiceJamesServer server) throws Exception {
        server.getProbe(JmapSettingsProbe.class).reset(ALICE, ImmutableMap.of(
            "read.receipts.always", "true",
            "trash.cleanup.enabled", "false"));

        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-GET"))
            .contains("* X-TMAIL-SETTINGS \"read.receipts.always\" \"true\" READ-WRITE")
            .contains("* X-TMAIL-SETTINGS \"trash.cleanup.enabled\" \"false\" READ-WRITE")
            .contains("OK X-TMAIL-SETTINGS-GET completed.");
    }

    @Test
    void getShouldPreferReadOnlyValues(GuiceJamesServer server) throws Exception {
        server.getProbe(JmapSettingsProbe.class).reset(ALICE, ImmutableMap.of("language", "fr"));

        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-GET"))
            .contains("* X-TMAIL-SETTINGS \"language\" \"en\" READ-ONLY")
            .doesNotContain("\"fr\"");
    }

    @Test
    void getShouldNotReturnSettingsOfOtherUsers(GuiceJamesServer server) throws Exception {
        server.getProbe(JmapSettingsProbe.class).reset(BOB, ImmutableMap.of("read.receipts.always", "true"));

        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-GET"))
            .doesNotContain("read.receipts.always");
    }

    @Test
    void getShouldUseLiteralsForMultilineValues(GuiceJamesServer server) throws Exception {
        server.getProbe(JmapSettingsProbe.class).reset(ALICE, ImmutableMap.of("signature", "line1\r\nline2"));

        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-GET"))
            .contains("* X-TMAIL-SETTINGS \"signature\" {12}\r\nline1\r\nline2 READ-WRITE");
    }

    @Test
    void setShouldStoreTheSettings(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\" \"true\" \"anonymous.sent\" \"false\""))
            .contains("* X-TMAIL-SETTINGS \"read.receipts.always\" \"true\" READ-WRITE")
            .contains("* X-TMAIL-SETTINGS \"anonymous.sent\" \"false\" READ-WRITE")
            .contains("OK X-TMAIL-SETTINGS-SET completed.");

        assertThat(storedSettings(server, ALICE))
            .containsExactlyInAnyOrderEntriesOf(ImmutableMap.of(
                "read.receipts.always", "true",
                "anonymous.sent", "false"));
    }

    @Test
    void setShouldBePartial(GuiceJamesServer server) throws Exception {
        server.getProbe(JmapSettingsProbe.class).reset(ALICE, ImmutableMap.of(
            "read.receipts.always", "true",
            "trash.cleanup.enabled", "false"));

        aliceClient().sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\" \"false\"");

        assertThat(storedSettings(server, ALICE))
            .containsExactlyInAnyOrderEntriesOf(ImmutableMap.of(
                "read.receipts.always", "false",
                "trash.cleanup.enabled", "false"));
    }

    @Test
    void setShouldRemoveSettingsSetToNil(GuiceJamesServer server) throws Exception {
        server.getProbe(JmapSettingsProbe.class).reset(ALICE, ImmutableMap.of(
            "read.receipts.always", "true",
            "trash.cleanup.enabled", "false"));

        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\" NIL"))
            .contains("* X-TMAIL-SETTINGS \"read.receipts.always\" NIL READ-WRITE")
            .contains("OK X-TMAIL-SETTINGS-SET completed.");

        assertThat(storedSettings(server, ALICE))
            .containsExactlyInAnyOrderEntriesOf(ImmutableMap.of("trash.cleanup.enabled", "false"));
    }

    @Test
    void setShouldBeReadByGet() throws Exception {
        TestIMAPClient client = aliceClient();
        client.sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\" \"true\"");

        assertThat(client.sendCommand("X-TMAIL-SETTINGS-GET"))
            .contains("* X-TMAIL-SETTINGS \"read.receipts.always\" \"true\" READ-WRITE");
    }

    @Test
    void setShouldAcceptLiterals(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET signature {12+}\r\nline1\r\nline2"))
            .contains("OK X-TMAIL-SETTINGS-SET completed.");

        assertThat(storedSettings(server, ALICE))
            .containsEntry("signature", "line1\r\nline2");
    }

    @Test
    void setShouldNotifyJmapClients(GuiceJamesServer server) throws Exception {
        List<Event> events = server.getProbe(JmapEventBusProbe.class).listen(ALICE);

        aliceClient().sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\" \"true\"");

        Awaitility.await().atMost(10, TimeUnit.SECONDS).pollInterval(ONE_HUNDRED_MILLISECONDS)
            .untilAsserted(() -> assertThat(events)
                .singleElement()
                .isInstanceOfSatisfying(StateChangeEvent.class, event -> assertThat(event.map().keys().toString()).contains("Settings")));
    }

    @Test
    void setShouldRejectReadOnlySettings(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\" \"true\" \"language\" \"fr\""))
            .contains("NO X-TMAIL-SETTINGS-SET Cannot modify read-only settings: language");

        assertThat(storedSettings(server, ALICE)).isEmpty();
    }

    @Test
    void setShouldRejectInvalidKeys(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET \"invalid key!\" \"true\""))
            .contains("BAD X-TMAIL-SETTINGS-SET");

        assertThat(storedSettings(server, ALICE)).isEmpty();
    }

    @Test
    void setShouldRejectDuplicatedKeys(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\" \"true\" \"read.receipts.always\" \"false\""))
            .contains("BAD X-TMAIL-SETTINGS-SET");

        assertThat(storedSettings(server, ALICE)).isEmpty();
    }

    @Test
    void setShouldRejectMissingValues(GuiceJamesServer server) throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\""))
            .contains("BAD X-TMAIL-SETTINGS-SET");

        assertThat(storedSettings(server, ALICE)).isEmpty();
    }

    @Test
    void setShouldRejectTooManySettings(GuiceJamesServer server) throws Exception {
        String pairs = IntStream.rangeClosed(0, 1000)
            .mapToObj(i -> "key" + i + " v")
            .collect(Collectors.joining(" "));

        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET " + pairs))
            .contains("BAD X-TMAIL-SETTINGS-SET");

        assertThat(storedSettings(server, ALICE)).isEmpty();
    }

    @Test
    void setShouldRejectNoArguments() throws Exception {
        assertThat(aliceClient().sendCommand("X-TMAIL-SETTINGS-SET"))
            .contains("BAD X-TMAIL-SETTINGS-SET");
    }

    @Test
    void setShouldBeRejectedForDelegatedSessions(GuiceJamesServer server) throws Exception {
        server.getProbe(DataProbeImpl.class).addAuthorizedUser(ALICE, BOB);

        assertThat(enabledClient(Username.fromLocalPartWithDomain("bob+alice", DOMAIN))
            .sendCommand("X-TMAIL-SETTINGS-SET \"read.receipts.always\" \"true\""))
            .contains("NO X-TMAIL-SETTINGS-SET Only the owner of the account can change its settings.");

        assertThat(storedSettings(server, ALICE)).isEmpty();
    }

    @Test
    void getShouldReturnTheSettingsOfTheDelegatorForDelegatedSessions(GuiceJamesServer server) throws Exception {
        server.getProbe(DataProbeImpl.class).addAuthorizedUser(ALICE, BOB);
        server.getProbe(JmapSettingsProbe.class).reset(ALICE, ImmutableMap.of("read.receipts.always", "true"));

        assertThat(enabledClient(Username.fromLocalPartWithDomain("bob+alice", DOMAIN))
            .sendCommand("X-TMAIL-SETTINGS-GET"))
            .contains("* X-TMAIL-SETTINGS \"read.receipts.always\" \"true\" READ-WRITE");
    }

    @Test
    void settingsCommandsShouldBeRejectedWhenNotAuthenticated() throws Exception {
        TestIMAPClient client = imapClient.connect(IMAP_HOST, imapPort);

        assertThat(client.sendCommand("X-TMAIL-SETTINGS-GET")).contains("NO X-TMAIL-SETTINGS-GET");
        assertThat(client.sendCommand("X-TMAIL-SETTINGS-SET a b")).contains("NO X-TMAIL-SETTINGS-SET");
    }
}
