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

package com.linagora.tmail.james.app;

import static com.linagora.tmail.OpenPaasModule.DavModule.CALDAV_SUPPORTED;
import static com.linagora.tmail.OpenPaasModule.DavModule.CALDAV_SUPPORT_MODULE_PROVIDER;
import static org.apache.james.JamesServerMain.LOGGER;

import java.io.FileNotFoundException;
import java.util.List;
import java.util.Set;

import jakarta.inject.Named;

import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.commons.lang3.NotImplementedException;
import org.apache.james.ExtraProperties;
import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerMain;
import org.apache.james.OpenSearchHighlightModule;
import org.apache.james.SearchConfiguration;
import org.apache.james.backends.redis.RedisHealthCheck;
import org.apache.james.core.healthcheck.HealthCheck;
import org.apache.james.events.EventBus;
import org.apache.james.eventsourcing.eventstore.EventNestedTypes;
import org.apache.james.jmap.InjectionKeys;
import org.apache.james.jmap.JMAPListenerModule;
import org.apache.james.jmap.JMAPModule;
import org.apache.james.jmap.oidc.JMAPOidcModule;
import org.apache.james.jmap.rfc8621.RFC8621MethodsModule;
import org.apache.james.json.DTO;
import org.apache.james.json.DTOModule;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.mailbox.model.MultimailboxesSearchQuery;
import org.apache.james.mailbox.quota.QuotaRootDeserializer;
import org.apache.james.mailbox.searchhighligt.SearchHighlighter;
import org.apache.james.mailbox.searchhighligt.SearchSnippet;
import org.apache.james.mailbox.store.mail.AttachmentIdAssignationStrategy;
import org.apache.james.mailbox.store.mail.model.impl.MessageParser;
import org.apache.james.mailbox.store.quota.DefaultQuotaChangeNotifier;
import org.apache.james.mailbox.store.quota.DefaultUserQuotaRootResolver;
import org.apache.james.mailbox.store.search.ListeningMessageSearchIndex;
import org.apache.james.mailbox.store.search.MessageSearchIndex;
import org.apache.james.mailbox.store.search.SimpleMessageSearchIndex;
import org.apache.james.modules.BlobExportMechanismModule;
import org.apache.james.modules.CassandraConsistencyTaskSerializationModule;
import org.apache.james.modules.DistributedTaskManagerModule;
import org.apache.james.modules.DistributedTaskSerializationModule;
import org.apache.james.modules.LegacyEncryptionModule;
import org.apache.james.modules.MailboxModule;
import org.apache.james.modules.MailetProcessingModule;
import org.apache.james.modules.TCNativeEncryptionModule;
import org.apache.james.modules.TasksCleanupTaskSerializationModule;
import org.apache.james.modules.data.CassandraDLPConfigurationStoreModule;
import org.apache.james.modules.data.CassandraDropListsModule;
import org.apache.james.modules.data.CassandraJmapModule;
import org.apache.james.modules.data.CassandraRecipientRewriteTableModule;
import org.apache.james.modules.data.CassandraSieveQuotaLegacyModule;
import org.apache.james.modules.data.CassandraSieveQuotaModule;
import org.apache.james.modules.data.CassandraSieveRepositoryModule;
import org.apache.james.modules.data.CassandraUsersRepositoryModule;
import org.apache.james.modules.data.CassandraVacationModule;
import org.apache.james.modules.event.ContentDeletionEventBusModule;
import org.apache.james.modules.event.JMAPEventBusModule;
import org.apache.james.modules.event.MailboxEventBusModule;
import org.apache.james.modules.eventstore.CassandraEventStoreModule;
import org.apache.james.modules.mailbox.CassandraMailboxModule;
import org.apache.james.modules.mailbox.CassandraMailboxQuotaLegacyModule;
import org.apache.james.modules.mailbox.CassandraMailboxQuotaModule;
import org.apache.james.modules.mailbox.CassandraQuotaMailingModule;
import org.apache.james.modules.mailbox.CassandraSessionModule;
import org.apache.james.modules.mailbox.OpenSearchClientModule;
import org.apache.james.modules.mailbox.OpenSearchDisabledModule;
import org.apache.james.modules.mailbox.OpenSearchMailboxModule;
import org.apache.james.modules.mailbox.TikaMailboxModule;
import org.apache.james.modules.mailrepository.CassandraMailRepositoryModule;
import org.apache.james.modules.metrics.CassandraMetricsModule;
import org.apache.james.modules.protocols.IMAPServerModule;
import org.apache.james.modules.protocols.JMAPServerModule;
import org.apache.james.modules.protocols.JmapEventBusModule;
import org.apache.james.modules.protocols.ManageSieveServerModule;
import org.apache.james.modules.protocols.POP3ServerModule;
import org.apache.james.modules.protocols.ProtocolHandlerModule;
import org.apache.james.modules.protocols.SMTPServerModule;
import org.apache.james.modules.queue.rabbitmq.MailQueueViewChoice;
import org.apache.james.modules.queue.rabbitmq.RabbitMQMailQueueModule;
import org.apache.james.modules.queue.rabbitmq.RabbitMQModule;
import org.apache.james.modules.server.DKIMMailetModule;
import org.apache.james.modules.server.DLPRoutesModule;
import org.apache.james.modules.server.DataRoutesModules;
import org.apache.james.modules.server.DropListsRoutesModule;
import org.apache.james.modules.server.InconsistencyQuotasSolvingRoutesModule;
import org.apache.james.modules.server.JMXServerModule;
import org.apache.james.modules.server.JmapTasksModule;
import org.apache.james.modules.server.JmapUploadCleanupModule;
import org.apache.james.modules.server.MailQueueRoutesModule;
import org.apache.james.modules.server.MailRepositoriesRoutesModule;
import org.apache.james.modules.server.MailboxRoutesModule;
import org.apache.james.modules.server.MailboxesBackupRoutesModule;
import org.apache.james.modules.server.MessagesRoutesModule;
import org.apache.james.modules.server.RabbitMailQueueRoutesModule;
import org.apache.james.modules.server.ReIndexingModule;
import org.apache.james.modules.server.SieveRoutesModule;
import org.apache.james.modules.server.UserIdentityModule;
import org.apache.james.modules.server.VacationRoutesModule;
import org.apache.james.modules.server.WebAdminMailOverWebModule;
import org.apache.james.modules.server.WebAdminReIndexingTaskSerializationModule;
import org.apache.james.modules.server.WebAdminServerModule;
import org.apache.james.modules.vault.DeletedMessageVaultRoutesModule;
import org.apache.james.modules.webadmin.CassandraRoutesModule;
import org.apache.james.modules.webadmin.InconsistencySolvingRoutesModule;
import org.apache.james.modules.webadmin.TasksCleanupRoutesModule;
import org.apache.james.oidc.redis.OidcTokenCacheModuleChooser;
import org.apache.james.quota.search.QuotaSearcher;
import org.apache.james.quota.search.scanning.ScanningQuotaSearcher;
import org.apache.james.rate.limiter.redis.RedisRateLimiterModule;
import org.apache.james.user.cassandra.CassandraUsersDAO;
import org.apache.james.utils.GuiceLoader;
import org.apache.james.utils.InitializationOperation;
import org.apache.james.utils.InitilizationOperationBuilder;
import org.apache.james.vault.VaultConfiguration;
import org.reactivestreams.Publisher;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.inject.AbstractModule;
import com.google.inject.Module;
import com.google.inject.Scopes;
import com.google.inject.Singleton;
import com.google.inject.TypeLiteral;
import com.google.inject.multibindings.Multibinder;
import com.google.inject.multibindings.ProvidesIntoSet;
import com.google.inject.name.Names;
import com.google.inject.util.Modules;
import com.linagora.tmail.DatabaseCombinedUserRequireModule;
import com.linagora.tmail.ExtensionModuleProvider;
import com.linagora.tmail.NoopGuiceLoader;
import com.linagora.tmail.OpenPaasContactsConsumerModule;
import com.linagora.tmail.OpenPaasModule;
import com.linagora.tmail.OpenPaasModuleChooserConfiguration;
import com.linagora.tmail.ScheduledReconnectionHandler;
import com.linagora.tmail.UsersRepositoryModuleChooser;
import com.linagora.tmail.blob.guice.BlobStoreCacheModulesChooser;
import com.linagora.tmail.blob.guice.BlobStoreConfiguration;
import com.linagora.tmail.blob.guice.BlobStoreModulesChooser;
import com.linagora.tmail.disconnector.EventBusDisconnectorModule;
import com.linagora.tmail.event.KeywordEmailQueryViewListenerModule;
import com.linagora.tmail.event.RabbitMQAndRedisEventBusModule;
import com.linagora.tmail.event.TMailJMAPListenerModule;
import com.linagora.tmail.event.TmailEventModule;
import com.linagora.tmail.healthcheck.TasksHeathCheckModule;
import com.linagora.tmail.imap.TMailIMAPModule;
import com.linagora.tmail.james.app.module.UnauthenticatedBlobAccessModuleChooser;
import com.linagora.tmail.james.jmap.ApplicativeAccountsCapabilitiesModule;
import com.linagora.tmail.james.jmap.ContactSupportCapabilitiesModule;
import com.linagora.tmail.james.jmap.TMailJMAPModule;
import com.linagora.tmail.james.jmap.contact.RabbitMQEmailAddressContactModule;
import com.linagora.tmail.james.jmap.event.CassandraDomainSignatureTemplateRepositoryModule;
import com.linagora.tmail.james.jmap.firebase.CassandraFirebaseSubscriptionRepositoryModule;
import com.linagora.tmail.james.jmap.firebase.FirebaseCommonModule;
import com.linagora.tmail.james.jmap.firebase.FirebaseModuleChooserConfiguration;
import com.linagora.tmail.james.jmap.firebase.FirebasePushListener;
import com.linagora.tmail.james.jmap.firebase.FirebasePushListenerRegister;
import com.linagora.tmail.james.jmap.label.CassandraLabelRepositoryModule;
import com.linagora.tmail.james.jmap.mail.TMailMailboxSortOrderProviderModule;
import com.linagora.tmail.james.jmap.method.CalendarEventMethodModule;
import com.linagora.tmail.james.jmap.method.ContactAutocompleteMethodModule;
import com.linagora.tmail.james.jmap.method.CustomMethodModule;
import com.linagora.tmail.james.jmap.method.EmailRecoveryActionMethodModule;
import com.linagora.tmail.james.jmap.method.EmailSendMethodModule;
import com.linagora.tmail.james.jmap.method.FilterGetMethodModule;
import com.linagora.tmail.james.jmap.method.FilterSetMethodModule;
import com.linagora.tmail.james.jmap.method.FolderFilteringActionMethodModule;
import com.linagora.tmail.james.jmap.method.ForwardGetMethodModule;
import com.linagora.tmail.james.jmap.method.ForwardSetMethodModule;
import com.linagora.tmail.james.jmap.method.JmapSettingsMethodModule;
import com.linagora.tmail.james.jmap.method.LabelMethodModule;
import com.linagora.tmail.james.jmap.method.MailboxClearMethodModule;
import com.linagora.tmail.james.jmap.method.MessageVaultCapabilitiesModule;
import com.linagora.tmail.james.jmap.module.OSContactAutoCompleteModule;
import com.linagora.tmail.james.jmap.oidc.OidcBackchannelLogoutRoutesModule;
import com.linagora.tmail.james.jmap.oidc.TMailOidcRedisKeyPrefixModule;
import com.linagora.tmail.james.jmap.oidc.WebFingerModule;
import com.linagora.tmail.james.jmap.perfs.TMailCleverAttachmentIdAssignationStrategy;
import com.linagora.tmail.james.jmap.perfs.TMailCleverBlobResolverModule;
import com.linagora.tmail.james.jmap.perfs.TMailCleverMessageParser;
import com.linagora.tmail.james.jmap.publicAsset.CassandraPublicAssetRepositoryModule;
import com.linagora.tmail.james.jmap.publicAsset.PublicAssetsModule;
import com.linagora.tmail.james.jmap.routes.DownloadAllRoutesModule;
import com.linagora.tmail.james.jmap.service.discovery.LinagoraServicesDiscoveryModule;
import com.linagora.tmail.james.jmap.service.discovery.LinagoraServicesDiscoveryModuleChooserConfiguration;
import com.linagora.tmail.james.jmap.settings.CassandraJmapSettingsRepositoryModule;
import com.linagora.tmail.james.jmap.settings.TWPSettingsModule;
import com.linagora.tmail.james.jmap.settings.TWPSettingsModuleChooserConfiguration;
import com.linagora.tmail.james.jmap.team.mailboxes.TeamMailboxJmapModule;
import com.linagora.tmail.james.jmap.ticket.CassandraTicketStoreModule;
import com.linagora.tmail.james.jmap.ticket.TicketRoutesModule;
import com.linagora.tmail.james.jmap.upload.UploadFromUrlJmapModule;
import com.linagora.tmail.listener.CollectTrustedContactsListenerModule;
import com.linagora.tmail.listener.FilteringRuleReferenceUpdaterListenerModule;
import com.linagora.tmail.mailbox.opensearch.TmailOpenSearchMailboxMappingModule;
import com.linagora.tmail.mailbox.quota.cassandra.CassandraQuotaSumDaoModule;
import com.linagora.tmail.mailbox.quota.cassandra.CassandraUserQuotaReporterModule;
import com.linagora.tmail.modules.data.CassandraKeywordEmailQueryViewModule;
import com.linagora.tmail.modules.data.CassandraUserDataTieringModule;
import com.linagora.tmail.modules.data.TMailCassandraDelegationStoreModule;
import com.linagora.tmail.modules.data.TMailCassandraDeletedMessageVaultModule;
import com.linagora.tmail.modules.data.TMailCassandraDomainListModule;
import com.linagora.tmail.organisation.OrganisationFoldersModule;
import com.linagora.tmail.rate.limiter.api.cassandra.module.CassandraRateLimitingModule;
import com.linagora.tmail.rspamd.RspamdModule;
import com.linagora.tmail.saas.rabbitmq.TWPRabbitMQModule;
import com.linagora.tmail.smtp.TMailSMTPModule;
import com.linagora.tmail.space.SpaceModule;
import com.linagora.tmail.space.SpaceModuleChooserConfiguration;
import com.linagora.tmail.team.TMailQuotaUsernameSupplier;
import com.linagora.tmail.team.TeamMailboxModule;
import com.linagora.tmail.webadmin.EmailAddressContactRoutesModule;
import com.linagora.tmail.webadmin.RateLimitsRoutesModule;
import com.linagora.tmail.webadmin.TeamMailboxRoutesModule;
import com.linagora.tmail.webadmin.TeamMailboxVaultRoutesModule;
import com.linagora.tmail.webadmin.archival.InboxArchivalTaskModule;
import com.linagora.tmail.webadmin.cleanup.MailboxesCleanupModule;
import com.linagora.tmail.webadmin.contact.aucomplete.ContactIndexingModule;
import com.linagora.tmail.webadmin.data.DomainTasksModule;
import com.linagora.tmail.webadmin.data.UserDataTieringRoutesModule;
import com.linagora.tmail.webadmin.data.UserDataTieringTaskModule;
import com.linagora.tmail.webadmin.dkim.DomainDkimRoutesModule;
import com.linagora.tmail.webadmin.domainsignature.DomainSignatureTemplateRoutesModule;
import com.linagora.tmail.webadmin.jmap.JmapSettingsReportRoutesModule;
import com.linagora.tmail.webadmin.jmap.JmapSettingsRoutesModule;
import com.linagora.tmail.webadmin.jmap.PopulateKeywordEmailQueryViewTaskModule;
import com.linagora.tmail.webadmin.label.LabelRoutesModule;
import com.linagora.tmail.webadmin.mailbox.AllUsersReindexingRoutesModule;
import com.linagora.tmail.webadmin.mailbox.MailboxResourcesLocationRoutesModule;
import com.linagora.tmail.webadmin.mailinglist.MailingListConfigurationModule;
import com.linagora.tmail.webadmin.mailinglist.MailingListRoutesModule;
import com.linagora.tmail.webadmin.organisationtemplates.OrganisationTemplatesRoutesModule;
import com.linagora.tmail.webadmin.quota.QuotaSumRoutesModule;
import com.linagora.tmail.webadmin.quota.UserQuotaReporterRoutesModule;
import com.linagora.tmail.webadmin.templates.TemplatesProvisionModule;

import reactor.core.publisher.Mono;

public class DistributedServer {
    private static class ScanningQuotaSearchModule extends AbstractModule {
        @Override
        protected void configure() {
            bind(ScanningQuotaSearcher.class).in(Scopes.SINGLETON);
            bind(QuotaSearcher.class).to(ScanningQuotaSearcher.class);
        }
    }

    private static class ScanningSearchModule extends AbstractModule {
        @Override
        protected void configure() {
            bind(MessageSearchIndex.class).to(SimpleMessageSearchIndex.class);
            bind(FakeMessageSearchIndex.class).in(Scopes.SINGLETON);
            bind(ListeningMessageSearchIndex.class).to(FakeMessageSearchIndex.class);
        }
    }

    private static final Module QUOTA_USERNAME_SUPPLIER_MODULE = new AbstractModule() {
        @Override
        protected void configure() {
            bind(TMailQuotaUsernameSupplier.class).in(Scopes.SINGLETON);
            bind(DefaultQuotaChangeNotifier.UsernameSupplier.class).to(TMailQuotaUsernameSupplier.class);
        }
    };

    public static final Module WEBADMIN = Modules.combine(
        new CassandraRoutesModule(),
        new DataRoutesModules(),
        new DLPRoutesModule(),
        new InconsistencyQuotasSolvingRoutesModule(),
        new InconsistencySolvingRoutesModule(),
        new JmapTasksModule(),
        new JmapUploadCleanupModule(),
        new MailboxesBackupRoutesModule(),
        new MailboxRoutesModule(),
        new MailQueueRoutesModule(),
        new MailRepositoriesRoutesModule(),
        new RateLimitsRoutesModule(),
        new DomainDkimRoutesModule(),
        new UserQuotaReporterRoutesModule(),
        new QuotaSumRoutesModule(),
        new TeamMailboxModule(),
        new TeamMailboxRoutesModule(),
        new LabelRoutesModule(),
        new JmapSettingsReportRoutesModule(),
        new JmapSettingsRoutesModule(),
        new SieveRoutesModule(),
        new WebAdminServerModule(),
        new WebAdminReIndexingTaskSerializationModule(),
        new MessagesRoutesModule(),
        new WebAdminMailOverWebModule(),
        new EmailAddressContactRoutesModule(),
        new UserIdentityModule(),
        new MailboxesCleanupModule(),
        new OrganisationTemplatesRoutesModule(),
        new TemplatesProvisionModule(),
        new DomainTasksModule(),
        new MailboxResourcesLocationRoutesModule(),
        new InboxArchivalTaskModule(),
        new VacationRoutesModule(),
        new ContactIndexingModule(),
        new PopulateKeywordEmailQueryViewTaskModule(),
        new UserDataTieringRoutesModule(),
        new UserDataTieringTaskModule(),
        new AllUsersReindexingRoutesModule(),
        new TasksCleanupRoutesModule(),
        new TasksCleanupTaskSerializationModule());

    public static final Module JMAP = Modules.override(
        new TMailJMAPModule(),
        new CalendarEventMethodModule(),
        new ContactAutocompleteMethodModule(),
        new CassandraJmapModule(),
        new CassandraKeywordEmailQueryViewModule(),
        new CustomMethodModule(),
        new EmailSendMethodModule(),
        new FilterGetMethodModule(),
        new FilterSetMethodModule(),
        new ForwardGetMethodModule(),
        new ForwardSetMethodModule(),
        new JMAPServerModule(),
        new JMAPModule(),
        new RFC8621MethodsModule(),
        new TMailCleverBlobResolverModule(),
        new JmapEventBusModule(),
        new PublicAssetsModule(),
        new TicketRoutesModule(),
        new MessageVaultCapabilitiesModule(),
        new WebFingerModule(),
        new LabelMethodModule(),
        new JmapSettingsMethodModule(),
        new ContactSupportCapabilitiesModule(),
        new ApplicativeAccountsCapabilitiesModule(),
        new DownloadAllRoutesModule(),
        new MailboxClearMethodModule(),
        new FolderFilteringActionMethodModule())
        .with(new CassandraTicketStoreModule(), new TeamMailboxJmapModule());

    public static final Module PROTOCOLS = Modules.combine(
        new CassandraVacationModule(),
        new IMAPServerModule(),
        JMAP,
        new LegacyEncryptionModule(),
        new ManageSieveServerModule(),
        new ProtocolHandlerModule(),
        new SMTPServerModule(),
        WEBADMIN);

    private static final Module BLOB_MODULE = Modules.combine(
        new BlobExportMechanismModule());

    private static final Module CASSANDRA_EVENT_STORE_JSON_SERIALIZATION_DEFAULT_MODULE = binder ->
        binder.bind(new TypeLiteral<Set<DTOModule<?, ? extends DTO>>>() {}).annotatedWith(Names.named(EventNestedTypes.EVENT_NESTED_TYPES_INJECTION_NAME))
            .toInstance(ImmutableSet.of());

    public static final Module CASSANDRA_SERVER_CORE_MODULE = Modules.combine(
        new TMailCassandraDomainListModule(),
        new CassandraDLPConfigurationStoreModule(),
        new CassandraEventStoreModule(),
        new CassandraMailRepositoryModule(),
        new CassandraMetricsModule(),
        new CassandraRecipientRewriteTableModule(),
        new CassandraSessionModule(),
        new CassandraSieveRepositoryModule(),
        BLOB_MODULE,
        CASSANDRA_EVENT_STORE_JSON_SERIALIZATION_DEFAULT_MODULE,
        new TMailCassandraDelegationStoreModule());

    public static final Module CASSANDRA_MAILBOX_MODULE = Modules.combine(
        new CassandraConsistencyTaskSerializationModule(),
        Modules.override(new CassandraMailboxModule())
            .with(binder -> {
                binder.bind(AttachmentIdAssignationStrategy.class).to(TMailCleverAttachmentIdAssignationStrategy.class);
                binder.bind(MessageParser.class).to(TMailCleverMessageParser.class);
                binder.bind(QuotaRootDeserializer.class).toInstance(new DefaultUserQuotaRootResolver.DefaultQuotaRootDeserializer());
            }),
        new MailboxModule(),
        new TikaMailboxModule());

    public static final Module PLUGINS = Modules.combine(
        new CassandraQuotaMailingModule());

    public static Module REQUIRE_TASK_MANAGER_MODULE = Modules.combine(
        CASSANDRA_SERVER_CORE_MODULE,
        CASSANDRA_MAILBOX_MODULE,
        PROTOCOLS,
        PLUGINS,
        new DKIMMailetModule());

    public static final Module MODULES = Modules
        .override(Modules.combine(
            new MailetProcessingModule(),
            REQUIRE_TASK_MANAGER_MODULE,
            new DistributedTaskManagerModule()))
        .with(WebAdminServerModule.defaultPasswordGenerationModule(false),
            new CassandraLabelRepositoryModule(),
            new CassandraDomainSignatureTemplateRepositoryModule(),
            new CassandraRateLimitingModule(),
            new CassandraUserQuotaReporterModule(),
            new CassandraQuotaSumDaoModule(),
            new CassandraJmapSettingsRepositoryModule(),
            new CassandraPublicAssetRepositoryModule(),
            new DistributedTaskSerializationModule(),
            new EventBusDisconnectorModule(),
            new RabbitMQEmailAddressContactModule(),
            new RabbitMQModule(),
            new TWPRabbitMQModule(),
            new RabbitMQMailQueueModule(),
            new RabbitMailQueueRoutesModule(),
            new ScheduledReconnectionHandler.Module(),
            new TasksHeathCheckModule(),
            new TeamMailboxModule(),
            new OrganisationFoldersModule(),
            new TMailMailboxSortOrderProviderModule(),
            new TMailIMAPModule(),
            new TMailSMTPModule(),
            new CollectTrustedContactsListenerModule(),
            new FilteringRuleReferenceUpdaterListenerModule(),
            new CassandraUserDataTieringModule());

    public static void main(String[] args) throws Exception {
        DistributedJamesConfiguration configuration = DistributedJamesConfiguration.builder()
            .useWorkingDirectoryEnvProperty()
            .build();

        LOGGER.info("Loading configuration {}", configuration.toString());
        GuiceJamesServer server = createServer(configuration)
            .combineWith(new JMXServerModule());

        JamesServerMain.main(server);
    }

    public static GuiceJamesServer createServer(DistributedJamesConfiguration configuration) {
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            if (throwable instanceof OutOfMemoryError) {
                // Avoid using logger as it asynchronously writes to the disk and might not complete before VM exit
                System.err.println("OutOfMemoryError detected: " + throwable.getMessage());
                throwable.printStackTrace();
            }
        });

        ExtraProperties.initialize();

        BlobStoreConfiguration blobStoreConfiguration = configuration.blobStoreConfiguration();
        SearchConfiguration searchConfiguration = configuration.searchConfiguration();

        return GuiceJamesServer.forConfiguration(configuration)
            .combineWith(MODULES)
            .overrideWith(chooseSslStrategyModule())
            .combineWith(MailQueueViewChoice.ModuleChooser.choose(configuration.mailQueueViewChoice()))
            .combineWith(BlobStoreModulesChooser.chooseModules(blobStoreConfiguration,
                BlobStoreModulesChooser.SingleSaveDeclarationModule.BackedStorage.CASSANDRA))
            .combineWith(BlobStoreCacheModulesChooser.chooseModules(blobStoreConfiguration))
            .combineWith(new UsersRepositoryModuleChooser(
                DatabaseCombinedUserRequireModule.of(CassandraUsersDAO.class),
                new CassandraUsersRepositoryModule(),
                List.of(new DomainSignatureTemplateRoutesModule(), new MailingListConfigurationModule(), new MailingListRoutesModule())).chooseModule(configuration.usersRepositoryImplementation()))
            .combineWith(chooseFirebase(configuration.firebaseModuleChooserConfiguration()))
            .combineWith(chooseLinagoraServicesDiscovery(configuration.linagoraServicesDiscoveryModuleChooserConfiguration()))
            .combineWith(chooseRedisRateLimiterModule(configuration))
            .combineWith(chooseRspamdModule(configuration))
            .combineWith(chooseQuotaModule(configuration))
            .combineWith(chooseDeletedMessageVault(configuration.vaultConfiguration()))
            .combineWith(choosePop3ServerModule(configuration))
            .overrideWith(ExtensionModuleProvider.extentionModules(configuration.extentionConfiguration()))
            .overrideWith(binder -> {
                binder.bind(GuiceLoader.class).to(NoopGuiceLoader.class);
                binder.bind(NoopGuiceLoader.class).in(Singleton.class);
            })
            .overrideWith(chooseOpenPaasModule(configuration.openPaasModuleChooserConfiguration()))
            .overrideWith(chooseTWPSettingsModule(configuration.twpSettingsModuleChooserConfiguration()))
            .overrideWith(chooseSpaceModule(configuration))
            .overrideWith(chooseModules(searchConfiguration))
            .overrideWith(chooseJmapModule(configuration))
            .overrideWith(UploadFromUrlJmapModule.from(configuration))
            .overrideWith(overrideEventBusModule(configuration))
            .overrideWith(chooseDropListsModule(configuration))
            .overrideWith(chooseJmapOidc(configuration))
            .overrideWith(chooseUnauthenticatedBlobAccessModules(configuration))
            .overrideWith(chooseKeywordEmailQueryListener(configuration))
            .overrideWith(QUOTA_USERNAME_SUPPLIER_MODULE);
    }

    public static List<Module> chooseModules(SearchConfiguration searchConfiguration) {
        switch (searchConfiguration.getImplementation()) {
            case OpenSearch:
                return ImmutableList.of(
                    new OSContactAutoCompleteModule(),
                    new OpenSearchClientModule(),
                    new TmailOpenSearchMailboxMappingModule(),
                    new OpenSearchMailboxModule(),
                    new ReIndexingModule(),
                    new OpenSearchHighlightModule());
            case Scanning:
                return ImmutableList.of(
                    new DisabledEmailAddressContactSearchEngineModule(),
                    new ScanningQuotaSearchModule(),
                    new ScanningSearchModule(),
                    new FakeSearchHighlightModule());
            case OpenSearchDisabled:
                return ImmutableList.of(
                    new DisabledEmailAddressContactSearchEngineModule(),
                    new OpenSearchDisabledModule(),
                    new ScanningQuotaSearchModule(),
                    new FakeSearchHighlightModule());
            default:
                throw new RuntimeException("Unsupported search implementation " + searchConfiguration.getImplementation());
        }
    }

    private static class FakeSearchHighlighter implements SearchHighlighter {

        @Override
        public Publisher<SearchSnippet> highlightSearch(List<MessageId> messageIds, MultimailboxesSearchQuery expression, MailboxSession session) {
            return Mono.error(new NotImplementedException("not implemented"));
        }
    }

    private static class FakeSearchHighlightModule extends AbstractModule {
        @Override
        protected void configure() {
            bind(SearchHighlighter.class).toInstance(new FakeSearchHighlighter());
        }
    }

    private static Module chooseJmapModule(DistributedJamesConfiguration configuration) {
        if (configuration.jmapEnabled()) {
            if (configuration.searchConfiguration().getImplementation().equals(SearchConfiguration.Implementation.OpenSearch)) {
                return new TMailJMAPListenerModule();
            }
            return new JMAPListenerModule();
        }
        return binder -> {
        };
    }

    private static class FirebaseListenerDistributedModule extends AbstractModule {
        @ProvidesIntoSet
        InitializationOperation registerFirebaseListener(@Named(InjectionKeys.JMAP) EventBus instance, FirebasePushListener firebasePushListener) {
            return InitilizationOperationBuilder
                .forClass(FirebasePushListenerRegister.class)
                .init(() -> instance.register(firebasePushListener));
        }
    }

    private static List<Module> chooseFirebase(FirebaseModuleChooserConfiguration moduleChooserConfiguration) {
        if (moduleChooserConfiguration.enable()) {
            return List.of(new CassandraFirebaseSubscriptionRepositoryModule(), new FirebaseCommonModule(), new FirebaseListenerDistributedModule());
        }
        return List.of();
    }

    private static List<Module> chooseLinagoraServicesDiscovery(LinagoraServicesDiscoveryModuleChooserConfiguration moduleChooserConfiguration) {
        if (moduleChooserConfiguration.enable()) {
            return List.of(new LinagoraServicesDiscoveryModule());
        }
        return List.of();
    }

    private static List<Module> chooseOpenPaasModule(OpenPaasModuleChooserConfiguration openPaasModuleChooserConfiguration) {
        if (openPaasModuleChooserConfiguration.enabled()) {
            ImmutableList.Builder<Module> moduleBuilder = ImmutableList.<Module>builder().add(new OpenPaasModule());
            if (openPaasModuleChooserConfiguration.shouldEnableDavServerInteraction()) {
                moduleBuilder.add(new OpenPaasModule.DavModule());
            }
            moduleBuilder.add(CALDAV_SUPPORT_MODULE_PROVIDER.apply(openPaasModuleChooserConfiguration.shouldEnableDavServerInteraction()));
            if (openPaasModuleChooserConfiguration.contactsConsumerEnabled()) {
                moduleBuilder.add(new OpenPaasContactsConsumerModule());
            }
            return moduleBuilder.build();
        }
        return List.of(CALDAV_SUPPORT_MODULE_PROVIDER.apply(!CALDAV_SUPPORTED));
    }

    private static List<Module> chooseSpaceModule(DistributedJamesConfiguration configuration) {
        try {
            if (SpaceModuleChooserConfiguration.parse(configuration.propertiesProvider()).enabled()) {
                return List.of(new SpaceModule());
            }
            return List.of();
        } catch (ConfigurationException e) {
            throw new RuntimeException(e);
        }
    }

    private static List<Module> chooseTWPSettingsModule(TWPSettingsModuleChooserConfiguration twpSettingsModuleChooserConfiguration) {
        if (twpSettingsModuleChooserConfiguration.enabled()) {
            return List.of(new TWPSettingsModule());
        }
        return List.of();
    }

    private static List<Module> chooseRedisRateLimiterModule(DistributedJamesConfiguration configuration) {
        try {
            configuration.propertiesProvider().getConfiguration("redis");

            return List.of(Modules.override(new RedisRateLimiterModule())
                .with(new AbstractModule() {
                    @Override
                    protected void configure() {
                        Multibinder.newSetBinder(binder(), HealthCheck.class)
                            .addBinding()
                            .to(RedisHealthCheck.class);
                    }
                }));
        } catch (FileNotFoundException notFoundException) {
            LOGGER.info("Redis configuration not found, disabling Redis rate limiter module");
            return List.of();
        } catch (ConfigurationException e) {
            throw new RuntimeException(e);
        }
    }

    private static List<Module> chooseRspamdModule(DistributedJamesConfiguration configuration) {
        try {
            configuration.propertiesProvider().getConfiguration("rspamd");
            return List.of(new RspamdModule());
        } catch (FileNotFoundException notFoundException) {
            LOGGER.info("Rspamd configuration not found, disabling Rspamd module");
            return List.of();
        } catch (ConfigurationException e) {
            throw new RuntimeException(e);
        }
    }

    private static Module chooseQuotaModule(DistributedJamesConfiguration configuration) {
        if (configuration.quotaCompatibilityMode()) {
            return Modules.combine(new CassandraMailboxQuotaLegacyModule(), new CassandraSieveQuotaLegacyModule());
        } else {
            return Modules.combine(new CassandraMailboxQuotaModule(), new CassandraSieveQuotaModule());
        }
    }

    private static Module overrideEventBusModule(DistributedJamesConfiguration configuration) {
        switch (configuration.eventBusKeysChoice()) {
            case REDIS -> {
                LOGGER.info("Using Redis for Event Bus user notifications");
                return new RabbitMQAndRedisEventBusModule();
            }
            case RABBITMQ -> {
                LOGGER.info("Using RabbitMQ for Event Bus user notifications");
                return Modules.combine(new MailboxEventBusModule(),
                    new TmailEventModule(),
                    new JMAPEventBusModule(),
                    new ContentDeletionEventBusModule());
            }
            default -> throw new NotImplementedException();
        }
    }

    private static Module chooseDropListsModule(DistributedJamesConfiguration configuration) {
        if (configuration.dropListEnabled()) {
            return Modules.combine(new CassandraDropListsModule(), new DropListsRoutesModule());
        }
        return binder -> {

        };
    }

    private static Module chooseDeletedMessageVault(VaultConfiguration vaultConfiguration) {
        if (vaultConfiguration.isEnabled()) {
            return Modules.combine(
                new TMailCassandraDeletedMessageVaultModule(),
                new DeletedMessageVaultRoutesModule(),
                new EmailRecoveryActionMethodModule(),
                new TeamMailboxVaultRoutesModule());
        }
        return binder -> {

        };
    }

    private static Module choosePop3ServerModule(DistributedJamesConfiguration configuration) {
        try {
            if (CollectionUtils.isNotEmpty(configuration.fileConfigurationProvider().getConfiguration("pop3server").configurationsAt("pop3server"))) {
                return new POP3ServerModule();
            }
            return Modules.EMPTY_MODULE;
        } catch (ConfigurationException exception) {
            return Modules.EMPTY_MODULE;
        }
    }

    private static Module chooseJmapOidc(DistributedJamesConfiguration configuration) {
        if (configuration.oidcEnabled()) {
            return Modules.combine(new JMAPOidcModule(), new OidcBackchannelLogoutRoutesModule(),
                OidcTokenCacheModuleChooser.chooseModules(configuration.oidcTokenCacheImplementation(),
                    new TMailOidcRedisKeyPrefixModule()));
        }
        return binder -> {

        };
    }

    private static Module chooseUnauthenticatedBlobAccessModules(DistributedJamesConfiguration configuration) {
        if (configuration.jmapEnabled()) {
            return UnauthenticatedBlobAccessModuleChooser.chooseModule(configuration.unauthenticatedBlobAccessChoice());
        }
        return Modules.EMPTY_MODULE;
    }

    private static Module chooseKeywordEmailQueryListener(DistributedJamesConfiguration configuration) {
        if (configuration.keywordEmailQueryViewEnabled()) {
            return new KeywordEmailQueryViewListenerModule();
        }
        return binder -> {

        };
    }

    private static Module chooseSslStrategyModule() {
        if (Boolean.getBoolean("james.tcnative.enabled")) {
            return new TCNativeEncryptionModule();
        }
        return new LegacyEncryptionModule();
    }
}
