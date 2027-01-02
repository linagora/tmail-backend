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

import static org.apache.james.backends.rabbitmq.RabbitMQFixture.DEFAULT_MANAGEMENT_CREDENTIAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import org.apache.commons.configuration2.BaseHierarchicalConfiguration;
import org.apache.james.GuiceJamesServer;
import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.backends.rabbitmq.DockerRabbitMQ;
import org.apache.james.backends.rabbitmq.SimpleConnectionPool;
import org.apache.james.core.Username;
import org.apache.james.modules.queue.rabbitmq.RabbitMQModule;
import org.apache.james.server.core.configuration.Configuration;
import org.apache.james.utils.GuiceProbe;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Singleton;
import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.ScheduledReconnectionHandler;
import com.linagora.tmail.migration.MigrationProxyServer.EventBusModuleChoice;
import com.linagora.tmail.migration.core.MigrationSwitchConsumer;
import com.linagora.tmail.migration.postgres.PostgresMigratedUsersDAO;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;

/**
 * Boots the migration proxy against a real RabbitMQ with the distributed (HA) event bus injected, to
 * prove that the clustered disconnection wiring ({@code MigrationProxyRabbitMQEventBusModule}) assembles
 * and the server actually starts. The RabbitMQ mode is injected through
 * {@link MigrationProxyServer#createServer(Configuration, EventBusModuleChoice)} rather than dropped as a
 * {@code rabbitmq.properties} file, which is the point of resolving the choice from the configuration.
 */
class MigrationProxyRabbitMQWiringTest {
    static class ReconnectionHandlersProbe implements GuiceProbe {
        private final Set<SimpleConnectionPool.ReconnectionHandler> reconnectionHandlers;
        private final MigrationSwitchConsumer migrationSwitchConsumer;
        private final ScheduledReconnectionHandler scheduledReconnectionHandler;

        @Inject
        ReconnectionHandlersProbe(Set<SimpleConnectionPool.ReconnectionHandler> reconnectionHandlers,
                                  MigrationSwitchConsumer migrationSwitchConsumer,
                                  ScheduledReconnectionHandler scheduledReconnectionHandler) {
            this.reconnectionHandlers = reconnectionHandlers;
            this.migrationSwitchConsumer = migrationSwitchConsumer;
            this.scheduledReconnectionHandler = scheduledReconnectionHandler;
        }

        boolean containsMigrationSwitchConsumer() {
            return reconnectionHandlers.contains(migrationSwitchConsumer);
        }

        List<String> queuesToMonitor() {
            return scheduledReconnectionHandler.getQueuesToMonitor();
        }
    }

    private static final Username BOB = Username.of("bob@managed.tld");

    @RegisterExtension
    static PostgresExtension postgresExtension = PostgresExtension.empty();

    static DockerRabbitMQ rabbitMQ = DockerRabbitMQ.withoutCookie();

    @TempDir
    static File workingDirectory;

    private GuiceJamesServer proxy;

    @BeforeAll
    static void setUpAll() {
        rabbitMQ.start();
    }

    @AfterAll
    static void tearDownAll() {
        rabbitMQ.stop();
    }

    @AfterEach
    void tearDown() {
        if (proxy != null) {
            proxy.stop();
        }
    }

    @Test
    void serverShouldStartWithRabbitMQEventBus() throws Exception {
        Configuration configuration = Configuration.builder()
            .workingDirectory(workingDirectory)
            .configurationFromClasspath()
            .build();

        proxy = MigrationProxyServer.createServer(configuration, EventBusModuleChoice.RABBITMQ)
            .overrideWith(postgresExtension.getModule())
            .overrideWith(new RabbitMQConfigurationModule())
            .overrideWith(MigrationProxyImapProbe.MODULE)
            .overrideWith(binder -> Multibinder.newSetBinder(binder, GuiceProbe.class)
                .addBinding().to(ReconnectionHandlersProbe.class));
        proxy.start();

        assertThat(proxy.isStarted()).isTrue();

        // reconnection on migration switch queue's consumer
        assertThat(proxy.getProbe(ReconnectionHandlersProbe.class).containsMigrationSwitchConsumer()).isTrue();
        assertThat(proxy.getProbe(ReconnectionHandlersProbe.class).queuesToMonitor())
            .containsExactly(MigrationSwitchConsumer.QUEUE);
    }

    @Test
    void userShouldBeSwitchedThroughRabbitMQWhenImapIsOff(@TempDir File relayOnlyDirectory) throws Exception {
        proxy = MigrationProxyServer.createServer(new SmtpRelayOnlyConfiguration(relayOnlyDirectory).build(), EventBusModuleChoice.RABBITMQ)
            .overrideWith(postgresExtension.getModule())
            .overrideWith(new RabbitMQConfigurationModule());
        proxy.start();

        publishMigrationSwitch("{\"migratedUser\":{\"mailAddress\": \"" + BOB.asString() + "\"}}");

        PostgresMigratedUsersDAO migratedUsers = new PostgresMigratedUsersDAO(postgresExtension.getDefaultPostgresExecutor());
        await().atMost(Duration.ofSeconds(30))
            .untilAsserted(() -> assertThat(migratedUsers.exists(BOB).block()).isTrue());
    }

    private static void publishMigrationSwitch(String payload) throws Exception {
        ConnectionFactory connectionFactory = new ConnectionFactory();
        connectionFactory.setUri(rabbitMQ.amqpUri());
        try (Connection connection = connectionFactory.newConnection();
             Channel channel = connection.createChannel()) {
            channel.basicPublish(MigrationSwitchConsumer.EXCHANGE, MigrationSwitchConsumer.ROUTING_KEY,
                new AMQP.BasicProperties(), payload.getBytes(StandardCharsets.UTF_8));
        }
    }

    // The RabbitMQ mail queue reads its settings from the raw rabbitmq.properties, so we provide that one
    // rather than the RabbitMQConfiguration alone.
    private static class RabbitMQConfigurationModule extends AbstractModule {
        @Provides
        @Singleton
        @Named(RabbitMQModule.RABBITMQ_CONFIGURATION_NAME)
        org.apache.commons.configuration2.Configuration provideRabbitMQConfiguration() throws Exception {
            BaseHierarchicalConfiguration configuration = new BaseHierarchicalConfiguration();
            configuration.addProperty("uri", rabbitMQ.amqpUri().toString());
            configuration.addProperty("management.uri", rabbitMQ.managementUri().toString());
            configuration.addProperty("management.user", DEFAULT_MANAGEMENT_CREDENTIAL.getUser());
            configuration.addProperty("management.password", String.valueOf(DEFAULT_MANAGEMENT_CREDENTIAL.getPassword()));
            return configuration;
        }
    }
}
