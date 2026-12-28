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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import org.apache.james.GuiceJamesServer;
import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.protocols.sasl.kerberos.GssapiTestClient;
import org.apache.james.protocols.sasl.kerberos.KerberosTestExtension;
import org.apache.james.protocols.sasl.kerberos.KerberosTestFixture;
import org.apache.james.server.core.configuration.Configuration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

import com.linagora.tmail.migration.core.BackendSslContextFactory;
import com.linagora.tmail.migration.imap.ImapBackendDialog;
import com.linagora.tmail.migration.postgres.MigratedUsersDataDefinition;

/**
 * End to end coverage of the optional Kerberos support: a real KDC issues the client its ticket, the
 * proxy authenticates it with GSSAPI and opens the backend session by SASL PLAIN delegation - it never
 * sees a user password.
 */
// The embedded KDC temporarily replaces the JVM-wide Kerberos configuration.
@ResourceLock(KerberosTestFixture.KRB5_CONFIGURATION_RESOURCE)
class MigrationGssapiTest {
    private static final String SERVICE = "imap";
    // alice@JAMES.TEST is the principal the KDC fixture issues tickets for. The proxy maps it to a James
    // username as James itself does: no realm stripping, the realm is the domain.
    private static final String USER = "alice@james.test";
    private static final String ADMIN = "admin@james.test";
    private static final String ADMIN_PASSWORD = "admin-password";
    private static final int MAX_SASL_ROUNDS = 10;

    @Order(1)
    @RegisterExtension
    static KerberosTestExtension kerberos = new KerberosTestExtension(SERVICE);

    @Order(2)
    @RegisterExtension
    static PostgresExtension postgresExtension =
        // The proxy outlives the per test schema reset, so the extension has to recreate its table
        // rather than leave it dropped behind it.
        PostgresExtension.withoutRowLevelSecurity(MigratedUsersDataDefinition.MODULE);

    @TempDir
    static File workingDirectory;

    private static final Map<String, String> PREVIOUS_PROPERTIES = new HashMap<>();

    private static BackendTlsTestFixture backendTls;
    private static StubBackendServer oldBackend;
    private static GuiceJamesServer proxy;
    private static int proxyImapPort;

    @BeforeAll
    static void setUpAll() throws Exception {
        // The old backend authorizes the configured administrator as the user, then serves the session.
        backendTls = new BackendTlsTestFixture();
        oldBackend = backendTls.server("* OK backend ready")
            .reply(ImapBackendDialog.PROXY_TAG + " AUTHENTICATE PLAIN", "+ ")
            .reply(expectedDelegation(), ImapBackendDialog.PROXY_TAG + " OK AUTHENTICATE completed");
        int backendPort = oldBackend.start();

        setProperty("migration.imap.old.host", BackendTlsTestFixture.HOSTNAME);
        setProperty("migration.imap.old.port", String.valueOf(backendPort));
        setProperty("migration.imap.old.ssl", "true");
        setProperty("migration.imap.old.admin.username", ADMIN);
        setProperty("migration.imap.old.admin.password", ADMIN_PASSWORD);
        setProperty("migration.imap.new.ssl", "true");
        setProperty("migration.imap.new.admin.username", ADMIN);
        setProperty("migration.imap.new.admin.password", ADMIN_PASSWORD);
        setProperty("migration.kerberos.enabled", "true");
        setProperty("migration.kerberos.serviceName", SERVICE);
        setProperty("migration.kerberos.serverName", KerberosTestExtension.SERVER_NAME);
        setProperty("migration.kerberos.principal", kerberos.service(SERVICE).principal());
        setProperty("migration.kerberos.keyTab", kerberos.service(SERVICE).keyTab().toString());
        // This test speaks plain text IMAP: a deployment keeps the default and serves GSSAPI over TLS only.
        setProperty("migration.kerberos.requireSSL", "false");

        Configuration configuration = Configuration.builder()
            .workingDirectory(workingDirectory)
            .configurationFromClasspath()
            .build();
        proxy = MigrationProxyServer.createServer(configuration)
            .overrideWith(postgresExtension.getModule(),
                binder -> binder.bind(BackendSslContextFactory.class).toInstance(backendTls.sslContextFactory()),
                MigrationProxyImapProbe.MODULE);
        proxy.start();
        proxyImapPort = proxy.getProbe(MigrationProxyImapProbe.class).getImapPort();
    }

    @AfterAll
    static void tearDownAll() {
        if (proxy != null) {
            proxy.stop();
        }
        if (oldBackend != null) {
            oldBackend.close();
        }
        if (backendTls != null) {
            backendTls.close();
        }
        PREVIOUS_PROPERTIES.forEach((property, previousValue) -> {
            if (previousValue == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previousValue);
            }
        });
        PREVIOUS_PROPERTIES.clear();
    }

    @Test
    void capabilityShouldDisableLoginAndAdvertiseGssapi() throws Exception {
        try (ProxyImapClient client = new ProxyImapClient(proxyImapPort)) {
            client.send("a1 CAPABILITY");

            assertThat(client.untilTagged("a1"))
                .anySatisfy(line -> assertThat(line)
                    .startsWith("* CAPABILITY")
                    .contains("LOGINDISABLED")
                    .contains("AUTH=GSSAPI")
                    .doesNotContain("AUTH=PLAIN"));
        }
    }

    @Test
    void loginShouldBeRejected() throws Exception {
        try (ProxyImapClient client = new ProxyImapClient(proxyImapPort)) {
            client.send("a1 LOGIN " + USER + " whatever");

            assertThat(client.tagged("a1")).isEqualTo("a1 NO LOGIN is disabled, use AUTHENTICATE GSSAPI.");
        }
    }

    @Test
    void unsupportedMechanismShouldBeRejected() throws Exception {
        try (ProxyImapClient client = new ProxyImapClient(proxyImapPort)) {
            client.send("a1 AUTHENTICATE PLAIN");

            assertThat(client.tagged("a1")).isEqualTo("a1 NO Unsupported authentication mechanism.");
        }
    }

    @Test
    void gssapiShouldAuthenticateThenDelegateTheBackendSessionToTheAdmin() throws Exception {
        try (ProxyImapClient client = new ProxyImapClient(proxyImapPort);
             GssapiTestClient gssapiClient = kerberos.client(SERVICE)) {
            client.send("a1 AUTHENTICATE GSSAPI " + encode(gssapiClient.initialResponse()));
            String response = completeGssapiExchange(client, gssapiClient);

            // The proxy never replays a user password: it authenticates as the admin, authorized as the user.
            assertThat(oldBackend.receivedLines())
                .contains(ImapBackendDialog.PROXY_TAG + " AUTHENTICATE PLAIN", expectedDelegation());
            assertThat(response).startsWith("a1 OK");
            assertThat(response).contains("old backend");
        }
    }

    @Test
    void backendFailuresShouldNotCloseTheConnectionOfAnAuthenticatedClient() throws Exception {
        oldBackend.reply(expectedDelegation(), ImapBackendDialog.PROXY_TAG + " NO backend unavailable");
        try (ProxyImapClient client = new ProxyImapClient(proxyImapPort)) {
            for (int i = 1; i <= 4; i++) {
                assertThat(authenticateGssapi(client, "a" + i))
                    .isEqualTo("a" + i + " NO AUTHENTICATE failed against backend.");
            }
            oldBackend.reply(expectedDelegation(), ImapBackendDialog.PROXY_TAG + " OK AUTHENTICATE completed");

            assertThat(authenticateGssapi(client, "a5")).startsWith("a5 OK");
        } finally {
            oldBackend.reply(expectedDelegation(), ImapBackendDialog.PROXY_TAG + " OK AUTHENTICATE completed");
        }
    }

    private static String authenticateGssapi(ProxyImapClient client, String tag) throws Exception {
        try (GssapiTestClient gssapiClient = kerberos.client(SERVICE)) {
            client.send(tag + " AUTHENTICATE GSSAPI " + encode(gssapiClient.initialResponse()));
            return completeGssapiExchange(client, gssapiClient);
        }
    }

    private static String encode(byte[] token) {
        return Base64.getEncoder().encodeToString(token);
    }

    private static String expectedDelegation() {
        return encode((USER + '\0' + ADMIN + '\0' + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8));
    }

    private static void setProperty(String property, String value) {
        PREVIOUS_PROPERTIES.put(property, System.getProperty(property));
        System.setProperty(property, value);
    }

    /**
     * Relays each server challenge through the JDK GSSAPI client until the proxy answers a tagged line.
     */
    private static String completeGssapiExchange(ProxyImapClient client, GssapiTestClient gssapiClient) throws Exception {
        for (int round = 0; round < MAX_SASL_ROUNDS; round++) {
            String line = client.readLine();
            if (!line.startsWith("+")) {
                return line;
            }
            client.send(encode(gssapiClient.evaluate(challenge(line))));
        }
        throw new AssertionError("The GSSAPI exchange did not complete in " + MAX_SASL_ROUNDS + " rounds");
    }

    private static byte[] challenge(String continuation) {
        String payload = continuation.substring(1).trim();
        return payload.isEmpty() ? new byte[0] : Base64.getDecoder().decode(payload);
    }
}
