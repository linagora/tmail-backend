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

import java.io.FileNotFoundException;
import java.util.Set;
import java.util.function.Predicate;

import jakarta.inject.Inject;

import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.ExtraProperties;
import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerMain;
import org.apache.james.NaiveDelegationStoreModule;
import org.apache.james.data.UsersRepositoryModuleChooser;
import org.apache.james.eventsourcing.eventstore.EventNestedTypes;
import org.apache.james.filesystem.api.FileSystem;
import org.apache.james.json.DTO;
import org.apache.james.json.DTOModule;
import org.apache.james.mailrepository.api.MailRepositoryStore;
import org.apache.james.modules.LegacyEncryptionModule;
import org.apache.james.modules.MailetProcessingModule;
import org.apache.james.modules.RunArgumentsModule;
import org.apache.james.modules.TCNativeEncryptionModule;
import org.apache.james.modules.blobstore.BlobStoreCacheModulesChooser;
import org.apache.james.modules.data.PostgresCommonModule;
import org.apache.james.modules.data.PostgresDataModule;
import org.apache.james.modules.data.PostgresEventStoreModule;
import org.apache.james.modules.data.PostgresUsersRepositoryModule;
import org.apache.james.modules.protocols.ProtocolHandlerModule;
import org.apache.james.modules.protocols.SMTPServerModule;
import org.apache.james.modules.queue.activemq.ActiveMQQueueModule;
import org.apache.james.modules.queue.rabbitmq.FakeMailQueueViewModule;
import org.apache.james.modules.queue.rabbitmq.RabbitMQMailQueueModule;
import org.apache.james.modules.server.DNSServiceModule;
import org.apache.james.modules.server.DataRoutesModules;
import org.apache.james.modules.server.DefaultProcessorsConfigurationProviderModule;
import org.apache.james.modules.server.MailQueueRoutesModule;
import org.apache.james.modules.server.MailRepositoriesRoutesModule;
import org.apache.james.modules.server.NoJwtModule;
import org.apache.james.modules.server.RabbitMailQueueRoutesModule;
import org.apache.james.modules.server.RawPostDequeueDecoratorModule;
import org.apache.james.modules.server.TaskManagerModule;
import org.apache.james.modules.server.WebAdminServerModule;
import org.apache.james.server.core.configuration.Configuration;
import org.apache.james.server.core.configuration.FileConfigurationProvider;
import org.apache.james.server.core.filesystem.FileSystemImpl;
import org.apache.james.utils.PropertiesProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.inject.Module;
import com.google.inject.TypeLiteral;
import com.google.inject.name.Names;
import com.google.inject.util.Modules;
import com.linagora.tmail.ScheduledReconnectionHandler;
import com.linagora.tmail.blob.guice.BlobStoreConfiguration;
import com.linagora.tmail.blob.guice.BlobStoreModulesChooser;
import com.linagora.tmail.migration.core.MigrationProxyConfiguration;
import com.linagora.tmail.migration.modules.MigratedUsersModule;
import com.linagora.tmail.migration.modules.MigrationProxyDisconnectorModule;
import com.linagora.tmail.migration.modules.MigrationProxyImapModule;
import com.linagora.tmail.migration.modules.MigrationProxyMemoryEventBusModule;
import com.linagora.tmail.migration.modules.MigrationProxyMigrationSwitchModule;
import com.linagora.tmail.migration.modules.MigrationProxyRabbitMQEventBusModule;
import com.linagora.tmail.migration.modules.SubmissionProxyModule;
import com.linagora.tmail.migration.submission.SubmissionProxyConfiguration;

/**
 * Migration proxy server: a mailbox-less Twake Mail MTA assembled from our own Guice module set.
 *
 * <p>SMTP behaves as a standard relaying MTA whose {@code mailetcontainer.xml} routes mail per
 * recipient to the old / new / external backends; IMAP is a byte-proxy ({@link MigrationProxyImapModule}),
 * on unless {@code imap.enabled=false}, relaying each authenticated connection to old/new. The optional SMTP submission proxy
 * ({@link SubmissionProxyModule}) does the same for authenticated submission. The migrated-users list
 * (Postgres + webadmin) drives the SMTP recipient routing as well as the IMAP and submission user routing.
 */
public class MigrationProxyServer {
    private static final Logger LOGGER = LoggerFactory.getLogger(MigrationProxyServer.class);

    /**
     * Backing implementation of the {@code TMAIL_EVENT_BUS} that carries the disconnection plumbing and of
     * the mail queue, mirroring the module chooser of the Postgres Twake Mail app. A single migration proxy
     * runs the in-VM event bus and the embedded, disk persisted, ActiveMQ mail queue; a clustered deployment
     * (several proxies behind a load balancer for HA) plugs in RabbitMQ for both, so that a disconnection
     * request reaches the node actually holding the user connection and so that queued mails are shared.
     *
     * <p>The choice is resolved from the configuration (which by default looks the {@code rabbitmq.properties}
     * up on the file system) rather than from the file system directly, so tests can inject RabbitMQ mode
     * without dropping a file in the conf directory (see {@link #createServer(Configuration, EventBusModuleChoice)}).
     */
    public enum EventBusModuleChoice {
        IN_MEMORY,
        RABBITMQ;

        public static EventBusModuleChoice parse(PropertiesProvider propertiesProvider) {
            try {
                propertiesProvider.getConfiguration("rabbitmq");
                LOGGER.info("Found rabbitmq.properties: backing the disconnection event bus with RabbitMQ (clustered migration proxy)");
                return RABBITMQ;
            } catch (FileNotFoundException e) {
                LOGGER.info("No rabbitmq.properties: backing the disconnection event bus with the in-VM event bus (single migration proxy)");
                return IN_MEMORY;
            } catch (ConfigurationException e) {
                throw new RuntimeException("rabbitmq.properties is present but could not be read: fix the configuration "
                    + "rather than silently degrading to the single-node in-VM event bus in a clustered deployment", e);
            }
        }

        Module module() {
            return switch (this) {
                case IN_MEMORY -> Modules.combine(new MigrationProxyMemoryEventBusModule(),
                    new ActiveMQQueueModule());
                // The migration:switch AMQP consumer (letting an external orchestrator drive the old→new
                // switch over AMQP) only makes sense once RabbitMQ is configured, so it rides this branch.
                case RABBITMQ -> Modules.combine(new MigrationProxyRabbitMQEventBusModule(),
                    new RabbitMQMailQueueModule(),
                    new FakeMailQueueViewModule(),
                    new RabbitMailQueueRoutesModule(),
                    binder -> binder.bind(MailRepositoryStoreFirst.class).asEagerSingleton(),
                    Modules.override(new ScheduledReconnectionHandler.Module())
                        .with(new MigrationProxyMigrationSwitchModule()));
            };
        }
    }

    /**
     * The RabbitMQ mail queue registers a connection pool reconnection handler holding the mail spooler: the
     * mailet container gets provisioned, hence initialised, before the mail repository store, and its
     * {@code ToRepository} mailets then fail to resolve their {@code postgres://} repositories. Provisioning
     * the store eagerly, at injector creation, initialises it first.
     */
    static class MailRepositoryStoreFirst {
        @Inject
        MailRepositoryStoreFirst(MailRepositoryStore mailRepositoryStore) {
        }
    }

    /**
     * The IMAP proxy is on unless turned off ({@code imap.enabled} in {@code migrationproxy.properties}):
     * disabled, no IMAP listener is started and neither the IMAP backends nor {@code imapserver.xml} are needed.
     */
    public enum ImapProxyChoice {
        DISABLED,
        ENABLED;

        public static ImapProxyChoice parse(PropertiesProvider propertiesProvider) {
            if (isEnabled(propertiesProvider, MigrationProxyConfiguration::isImapEnabled, MigrationProxyConfiguration.IMAP_ENABLED_DEFAULT)) {
                return ENABLED;
            }
            LOGGER.info("IMAP proxy disabled");
            return DISABLED;
        }

        Module module() {
            return switch (this) {
                case DISABLED -> Modules.EMPTY_MODULE;
                case ENABLED -> new MigrationProxyImapModule();
            };
        }
    }

    /**
     * The SMTP submission proxy is opt-in ({@code submission.enabled} in {@code migrationproxy.properties}):
     * disabled, no submission listener is started and {@code submissionproxy.xml} is not needed.
     */
    public enum SubmissionProxyChoice {
        DISABLED,
        ENABLED;

        public static SubmissionProxyChoice parse(PropertiesProvider propertiesProvider) {
            if (isEnabled(propertiesProvider, SubmissionProxyConfiguration::isEnabled, SubmissionProxyConfiguration.ENABLED_DEFAULT)) {
                LOGGER.info("SMTP submission proxy enabled");
                return ENABLED;
            }
            return DISABLED;
        }

        Module module() {
            return switch (this) {
                case DISABLED -> Modules.EMPTY_MODULE;
                case ENABLED -> new SubmissionProxyModule();
            };
        }
    }

    private static boolean isEnabled(PropertiesProvider propertiesProvider,
                                     Predicate<org.apache.commons.configuration2.Configuration> setting,
                                     boolean defaultWithoutFile) {
        try {
            return setting.test(propertiesProvider.getConfiguration("migrationproxy"));
        } catch (FileNotFoundException e) {
            return defaultWithoutFile;
        } catch (ConfigurationException e) {
            throw new RuntimeException("migrationproxy.properties could not be read", e);
        }
    }

    private static final Module PROTOCOLS = Modules.combine(
        new ProtocolHandlerModule(),
        new SMTPServerModule(),
        new WebAdminServerModule(),
        new DataRoutesModules(),
        new MailRepositoriesRoutesModule(),
        new MailQueueRoutesModule(),
        new NoJwtModule(),
        new DefaultProcessorsConfigurationProviderModule(),
        new TaskManagerModule());

    // The blob store storage strategy is event sourced (see BlobStoreModulesChooser): its events carry no nested type.
    private static final Module EVENT_STORE_JSON_SERIALIZATION_DEFAULT_MODULE = binder ->
        binder.bind(new TypeLiteral<Set<DTOModule<?, ? extends DTO>>>() {
            }).annotatedWith(Names.named(EventNestedTypes.EVENT_NESTED_TYPES_INJECTION_NAME))
            .toInstance(Set.of());

    private static final Module DATA = Modules.combine(
        new NaiveDelegationStoreModule(),
        new MailetProcessingModule(),
        new RawPostDequeueDecoratorModule(),
        new DNSServiceModule(),
        new PostgresCommonModule(),
        new PostgresDataModule(),
        new PostgresEventStoreModule(),
        EVENT_STORE_JSON_SERIALIZATION_DEFAULT_MODULE,
        PostgresUsersRepositoryModule.USER_CONFIGURATION_MODULE);

    private static final Module MIGRATION_PROXY = Modules.combine(
        new MigratedUsersModule(),
        new MigrationProxyDisconnectorModule());

    public static void main(String[] args) throws Exception {
        ExtraProperties.initialize();

        Configuration configuration = Configuration.builder()
            .useWorkingDirectoryEnvProperty()
            .build();

        LOGGER.info("Loading configuration {}", configuration.toString());
        GuiceJamesServer server = createServer(configuration)
            .overrideWith(new RunArgumentsModule(args));

        JamesServerMain.main(server);
    }

    public static GuiceJamesServer createServer(Configuration configuration) {
        FileSystem fileSystem = new FileSystemImpl(configuration.directories());
        return createServer(configuration,
            EventBusModuleChoice.parse(new PropertiesProvider(fileSystem, configuration.configurationPath())));
    }

    public static GuiceJamesServer createServer(Configuration configuration, EventBusModuleChoice eventBusModuleChoice) {
        FileSystem fileSystem = new FileSystemImpl(configuration.directories());
        UsersRepositoryModuleChooser.Implementation usersRepositoryImplementation =
            UsersRepositoryModuleChooser.Implementation.parse(new FileConfigurationProvider(fileSystem, configuration));

        PropertiesProvider propertiesProvider = new PropertiesProvider(fileSystem, configuration.configurationPath());
        ImapProxyChoice imapProxyChoice = ImapProxyChoice.parse(propertiesProvider);
        SubmissionProxyChoice submissionProxyChoice = SubmissionProxyChoice.parse(propertiesProvider);

        return GuiceJamesServer.forConfiguration(configuration)
            .combineWith(Modules.override(PROTOCOLS, DATA, chooseSslModule(), eventBusModuleChoice.module(),
                    chooseBlobStoreModules(configuration))
                .with(MIGRATION_PROXY, imapProxyChoice.module(), submissionProxyChoice.module(),
                    WebAdminServerModule.defaultPasswordGenerationModule(false)))
            .combineWith(new UsersRepositoryModuleChooser(new PostgresUsersRepositoryModule())
                .chooseModules(usersRepositoryImplementation));
    }

    /**
     * The mail queue (RabbitMQ) and the mail repositories (Postgres) keep the mail content in the blob store:
     * like the Postgres Twake Mail app it is chosen by {@code blob.properties} (postgres, s3 or file).
     */
    private static Module chooseBlobStoreModules(Configuration configuration) {
        try {
            return Modules.combine(Modules.combine(BlobStoreModulesChooser.chooseModules(BlobStoreConfiguration.parse(configuration),
                    BlobStoreModulesChooser.SingleSaveDeclarationModule.BackedStorage.POSTGRES)),
                new BlobStoreCacheModulesChooser.CacheDisabledModule());
        } catch (ConfigurationException e) {
            throw new RuntimeException("blob.properties could not be read", e);
        }
    }

    private static Module chooseSslModule() {
        if (Boolean.getBoolean("james.tcnative.enabled")) {
            return new TCNativeEncryptionModule();
        }
        return new LegacyEncryptionModule();
    }
}
