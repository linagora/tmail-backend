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

import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerBuilder;
import org.apache.james.JamesServerExtension;
import org.apache.james.core.Username;
import org.apache.james.modules.protocols.ImapGuiceProbe;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.TestIMAPClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;

class IMAPTMailEnableIntegrationTest {
    static final String DOMAIN = "domain.tld";
    static final Username ALICE = Username.of("alice@" + DOMAIN);
    static final String PASSWORD = "secret";
    static final String IMAP_HOST = "127.0.0.1";

    @RegisterExtension
    static JamesServerExtension jamesServerExtension = new JamesServerBuilder<MemoryConfiguration>(tmpDir ->
        MemoryConfiguration.builder()
            .workingDirectory(tmpDir)
            .configurationFromClasspath()
            .usersRepository(DEFAULT)
            .build())
        .server(MemoryServer::createServer)
        .build();

    @RegisterExtension
    TestIMAPClient imapClient = new TestIMAPClient();

    int imapPort;

    @BeforeEach
    void setUp(GuiceJamesServer server) throws Exception {
        server.getProbe(DataProbeImpl.class).fluent()
            .addDomain(DOMAIN)
            .addUser(ALICE.asString(), PASSWORD);

        imapPort = server.getProbe(ImapGuiceProbe.class).getImapPort();
    }

    @Test
    void capabilityShouldAdvertiseXTMailAndTheExtensions() throws Exception {
        assertThat(imapClient.connect(IMAP_HOST, imapPort).capability())
            .contains(" X-TMAIL ")
            .contains("X-TMAIL-AUTOCOMPLETE")
            .contains("X-TMAIL-LABEL")
            .contains("X-TMAIL-SETTINGS");
    }

    @Test
    void enableShouldEnableXTMail() throws Exception {
        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD)
            .sendCommand("ENABLE X-TMAIL"))
            .contains("* ENABLED X-TMAIL")
            .contains("OK ENABLE completed.");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "X-TMAIL-AUTOCOMPLETE bte",
        "X-TMAIL-LABEL-LIST",
        "X-TMAIL-LABEL-CREATE Work",
        "X-TMAIL-LABEL-DELETE work",
        "X-TMAIL-SETTINGS-GET",
        "X-TMAIL-SETTINGS-SET key value"})
    void commandsShouldBeRejectedBeforeEnable(String command) throws Exception {
        String commandName = command.split(" ")[0];

        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD)
            .sendCommand(command))
            .contains("BAD " + commandName + " X-TMAIL must be enabled first: ENABLE X-TMAIL");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "X-TMAIL-AUTOCOMPLETE bte",
        "X-TMAIL-LABEL-LIST",
        "X-TMAIL-SETTINGS-GET"})
    void commandsShouldBeAcceptedAfterEnable(String command) throws Exception {
        String commandName = command.split(" ")[0];
        TestIMAPClient client = imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD);
        client.sendCommand("ENABLE X-TMAIL");

        assertThat(client.sendCommand(command))
            .contains("OK " + commandName + " completed.");
    }

    @Test
    void createShouldNotCreateTheLabelBeforeEnable() throws Exception {
        TestIMAPClient client = imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD);
        client.sendCommand("X-TMAIL-LABEL-CREATE Work");
        client.sendCommand("ENABLE X-TMAIL");

        assertThat(client.sendCommand("X-TMAIL-LABEL-LIST"))
            .doesNotContain("* X-TMAIL-LABEL");
    }
}
