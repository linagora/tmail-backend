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
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.jmap.api.model.AccountId;
import org.apache.james.modules.protocols.ImapGuiceProbe;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.GuiceProbe;
import org.apache.james.utils.TestIMAPClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.james.common.probe.JmapGuiceContactAutocompleteProbe;
import com.linagora.tmail.james.jmap.contact.ContactFields;

class IMAPAutocompleteIntegrationTest {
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
            .overrideWith(binder -> Multibinder.newSetBinder(binder, GuiceProbe.class)
                .addBinding().to(JmapGuiceContactAutocompleteProbe.class)))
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

        imapPort = server.getProbe(ImapGuiceProbe.class).getImapPort();
    }

    private void index(GuiceJamesServer server, Username owner, ContactFields fields) {
        server.getProbe(JmapGuiceContactAutocompleteProbe.class)
            .index(AccountId.fromUsername(owner), fields);
    }

    @Test
    void capabilityShouldAdvertiseAutocomplete() throws Exception {
        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .capability())
            .contains("X-TMAIL-AUTOCOMPLETE");
    }

    @Test
    void autocompleteShouldReturnMatchingContacts(GuiceJamesServer server) throws Exception {
        index(server, ALICE, ContactFields.of(new MailAddress("btellier@linagora.com"), "Benoit", "TELLIER"));
        index(server, ALICE, ContactFields.of(new MailAddress("bterrier@customer.com"), "", ""));

        String response = imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD)
            .sendCommand("X-TMAIL-AUTOCOMPLETE \"bte\"");

        assertThat(response)
            .contains("* X-TMAIL-AUTOCOMPLETE \"Benoit TELLIER\" \"btellier@linagora.com\"")
            .contains("* X-TMAIL-AUTOCOMPLETE NIL \"bterrier@customer.com\"")
            .contains("OK X-TMAIL-AUTOCOMPLETE completed.");
    }

    @Test
    void autocompleteShouldAcceptAtoms(GuiceJamesServer server) throws Exception {
        index(server, ALICE, ContactFields.of(new MailAddress("btellier@linagora.com"), "Benoit", "TELLIER"));

        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD)
            .sendCommand("X-TMAIL-AUTOCOMPLETE bte"))
            .contains("* X-TMAIL-AUTOCOMPLETE \"Benoit TELLIER\" \"btellier@linagora.com\"");
    }

    @Test
    void autocompleteShouldNotReturnNonMatchingContacts(GuiceJamesServer server) throws Exception {
        index(server, ALICE, ContactFields.of(new MailAddress("carol@linagora.com"), "Carol", "DOE"));

        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD)
            .sendCommand("X-TMAIL-AUTOCOMPLETE \"bte\""))
            .doesNotContain("* X-TMAIL-AUTOCOMPLETE")
            .contains("OK X-TMAIL-AUTOCOMPLETE completed.");
    }

    @Test
    void autocompleteShouldNotReturnContactsOfOtherUsers(GuiceJamesServer server) throws Exception {
        index(server, BOB, ContactFields.of(new MailAddress("btellier@linagora.com"), "Benoit", "TELLIER"));

        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD)
            .sendCommand("X-TMAIL-AUTOCOMPLETE \"bte\""))
            .doesNotContain("btellier@linagora.com");
    }

    @Test
    void autocompleteShouldEscapeQuotes(GuiceJamesServer server) throws Exception {
        index(server, ALICE, ContactFields.of(new MailAddress("btellier@linagora.com"), "Benoit \"Ben\"", "TELLIER"));

        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD)
            .sendCommand("X-TMAIL-AUTOCOMPLETE \"bte\""))
            .contains("* X-TMAIL-AUTOCOMPLETE \"Benoit \\\"Ben\\\" TELLIER\" \"btellier@linagora.com\"");
    }

    @Test
    void autocompleteShouldBeRejectedWhenNotAuthenticated() throws Exception {
        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .sendCommand("X-TMAIL-AUTOCOMPLETE \"bte\""))
            .contains("NO X-TMAIL-AUTOCOMPLETE");
    }

    @Test
    void autocompleteShouldBeRejectedWhenNoArgument() throws Exception {
        assertThat(imapClient.connect(IMAP_HOST, imapPort)
            .login(ALICE, PASSWORD)
            .sendCommand("X-TMAIL-AUTOCOMPLETE"))
            .contains("BAD X-TMAIL-AUTOCOMPLETE");
    }
}
