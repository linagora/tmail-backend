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

package com.linagora.tmail.migration;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.File;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;

import org.apache.james.GuiceJamesServer;
import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.SMTPMessageSender;
import org.apache.james.utils.WebAdminGuiceProbe;
import org.apache.james.webadmin.WebAdminUtils;
import org.eclipse.jetty.http.HttpStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

import com.google.inject.Module;

import io.restassured.RestAssured;

/**
 * The proxy with {@code imap.enabled=false}: it boots without any IMAP configuration and still routes mails and
 * switches users.
 */
class SmtpRelayOnlyTest {
    private static final String DOMAIN = "managed.tld";
    private static final String BOB = "bob@" + DOMAIN;
    private static final String SENDER = "sender@external.tld";
    private static final String MIGRATED_BUT_NOT_MANAGED = "carol@unmanaged.tld";
    private static final String RELAYING_DENIED = "550 5.7.1";
    private static final String PASSWORD = "secret";
    private static final int PUBLIC_SMTP_PORT = 10025;

    @RegisterExtension
    static PostgresExtension postgresExtension = PostgresExtension.empty();

    @TempDir
    File workingDirectory;

    private StubBackendServer oldBackend;
    private StubBackendServer newBackend;
    private int oldBackendPort;
    private int newBackendPort;
    private GuiceJamesServer proxy;

    @BeforeEach
    void setUp() throws Exception {
        oldBackend = smtpBackend();
        newBackend = smtpBackend();
        oldBackendPort = oldBackend.start();
        newBackendPort = newBackend.start();
        System.setProperty("migration.smtp.old.host", "127.0.0.1");
        System.setProperty("migration.smtp.old.port", String.valueOf(oldBackendPort));
        System.setProperty("migration.smtp.new.host", "127.0.0.1");
        System.setProperty("migration.smtp.new.port", String.valueOf(newBackendPort));
    }

    @AfterEach
    void tearDown() {
        if (proxy != null) {
            proxy.stop();
        }
        oldBackend.close();
        newBackend.close();
        List.of("old.host", "old.port", "new.host", "new.port")
            .forEach(key -> System.clearProperty("migration.smtp." + key));
        RestAssured.reset();
    }

    @Test
    void shouldRouteMailsWithoutAnyImapConfiguration() throws Exception {
        start(new SmtpRelayOnlyConfiguration(workingDirectory));

        sendMailToBob();

        awaitBobMailOn(oldBackend);
        assertThat(newBackend.receivedLines()).isEmpty();
    }

    @Test
    void shouldRouteToTheNewBackendOnceTheUserIsSwitchedThroughWebadmin() throws Exception {
        start(new SmtpRelayOnlyConfiguration(workingDirectory));

        given()
            .put("/migratedUsers/" + BOB)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);
        sendMailToBob();

        awaitBobMailOn(newBackend);
        assertThat(oldBackend.receivedLines()).isEmpty();
    }

    @Test
    void shouldNotOpenTheImapPortOfALeftoverImapServerFile() throws Exception {
        int imapPort = unusedPort();
        start(new SmtpRelayOnlyConfiguration(workingDirectory)
            .write("imapserver.xml", """
                <imapservers>
                    <imapserver enabled="true">
                        <jmxName>leftover</jmxName>
                        <bind>127.0.0.1:%d</bind>
                        <tls socketTLS="false" startTLS="false"/>
                    </imapserver>
                </imapservers>
                """.formatted(imapPort)));

        assertThatThrownBy(() -> new Socket("127.0.0.1", imapPort).close())
            .isInstanceOf(ConnectException.class);
    }

    @Test
    void shouldStillProxySubmissionsWhenEnabled() throws Exception {
        oldBackend.reply("AUTH PLAIN " + ProxySmtpClient.plainResponse(BOB, PASSWORD), "235 2.7.0 Authentication successful");
        start(new SmtpRelayOnlyConfiguration(workingDirectory)
                .copy("submissionproxy.xml")
                .properties("imap.enabled=false",
                    "submission.enabled=true",
                    "submission.auth.requireSSL=false",
                    "submission.old.host=127.0.0.1",
                    "submission.old.port=" + oldBackendPort,
                    "submission.new.host=127.0.0.1",
                    "submission.new.port=" + newBackendPort),
            SubmissionProxyProbe.MODULE);

        try (ProxySmtpClient client = ProxySmtpClient.plain(proxy.getProbe(SubmissionProxyProbe.class).startTlsPort())) {
            client.greeting();
            client.command("EHLO client.tld");

            assertThat(client.reply("AUTH PLAIN " + ProxySmtpClient.plainResponse(BOB, PASSWORD))).startsWith("235 ");
        }
    }

    @Test
    void publicPortShouldOnlyAcceptRecipientsOfManagedDomainsWhoeverTheSenderIs() throws Exception {
        start(new SmtpRelayOnlyConfiguration(workingDirectory));
        given()
            .put("/migratedUsers/" + MIGRATED_BUT_NOT_MANAGED)
        .then()
            .statusCode(HttpStatus.NO_CONTENT_204);

        for (String sender : List.of(SENDER, "alice@" + DOMAIN, BOB, "")) {
            try (ProxySmtpClient client = ProxySmtpClient.plain(PUBLIC_SMTP_PORT)) {
                client.greeting();
                client.command("EHLO mx.external.tld");

                assertThat(client.reply("MAIL FROM:<" + sender + ">")).startsWith("250 ");
                assertThat(client.reply("RCPT TO:<someone@external.tld>")).as(sender).startsWith(RELAYING_DENIED);
                assertThat(client.reply("RCPT TO:<@" + DOMAIN + ":someone@external.tld>")).as(sender).startsWith(RELAYING_DENIED);
                assertThat(client.reply("RCPT TO:<" + MIGRATED_BUT_NOT_MANAGED + ">")).as(sender).startsWith(RELAYING_DENIED);
                assertThat(client.reply("RCPT TO:<" + BOB + ">")).as(sender).startsWith("250 ");
            }
        }
    }

    private void start(SmtpRelayOnlyConfiguration configuration, Module... probes) throws Exception {
        proxy = MigrationProxyServer.createServer(configuration.build())
            .overrideWith(postgresExtension.getModule())
            .overrideWith(probes);
        proxy.start();
        proxy.getProbe(DataProbeImpl.class).fluent().addDomain(DOMAIN);
        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(
            proxy.getProbe(WebAdminGuiceProbe.class).getWebAdminPort()).build();
    }

    private static void sendMailToBob() throws Exception {
        try (SMTPMessageSender sender = SMTPMessageSender.noAuthentication("127.0.0.1", PUBLIC_SMTP_PORT, "external.tld")) {
            sender.sendMessage(SENDER, BOB);
        }
    }

    private static void awaitBobMailOn(StubBackendServer backend) {
        await().atMost(Duration.ofSeconds(30))
            .untilAsserted(() -> assertThat(backend.receivedLines())
                .contains("RCPT TO:<" + BOB + ">", "."));
    }

    private static StubBackendServer smtpBackend() {
        return new StubBackendServer("220 backend.tld ESMTP ready")
            .reply("EHLO", "250 backend.tld")
            .reply("MAIL FROM", "250 2.1.0 Sender OK")
            .reply("RCPT TO", "250 2.1.5 Recipient OK")
            .reply("DATA", "354 Start mail input")
            .reply(".", "250 2.0.0 Queued")
            .replyThenClose("QUIT", "221 2.0.0 Bye");
    }

    private static int unusedPort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
