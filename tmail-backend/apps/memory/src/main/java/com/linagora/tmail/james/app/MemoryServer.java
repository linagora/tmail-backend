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
import static com.linagora.tmail.OpenPaasModule.OPENPAAS_INJECTION_KEY;
import static org.apache.james.JamesServerMain.LOGGER;
import static org.apache.james.MemoryJamesServerMain.JMAP;
import static org.apache.james.MemoryJamesServerMain.WEBADMIN;

import java.util.List;

import jakarta.inject.Named;

import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.ExtraProperties;
import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerMain;
import org.apache.james.backends.rabbitmq.RabbitMQConfiguration;
import org.apache.james.data.UsersRepositoryModuleChooser;
import org.apache.james.jmap.JMAPListenerModule;
import org.apache.james.jmap.oidc.JMAPOidcModule;
import org.apache.james.modules.BlobExportMechanismModule;
import org.apache.james.modules.BlobMemoryModule;
import org.apache.james.modules.LegacyEncryptionModule;
import org.apache.james.modules.MailboxModule;
import org.apache.james.modules.MailetProcessingModule;
import org.apache.james.modules.TCNativeEncryptionModule;
import org.apache.james.modules.data.MemoryDataModule;
import org.apache.james.modules.data.MemoryDelegationStoreModule;
import org.apache.james.modules.data.MemoryDropListsModule;
import org.apache.james.modules.data.MemoryUsersRepositoryModule;
import org.apache.james.modules.eventstore.MemoryEventStoreModule;
import org.apache.james.modules.mailbox.MemoryMailboxModule;
import org.apache.james.modules.protocols.IMAPServerModule;
import org.apache.james.modules.protocols.ManageSieveServerModule;
import org.apache.james.modules.protocols.POP3ServerModule;
import org.apache.james.modules.protocols.ProtocolHandlerModule;
import org.apache.james.modules.protocols.SMTPServerModule;
import org.apache.james.modules.queue.memory.MemoryMailQueueModule;
import org.apache.james.modules.server.DKIMMailetModule;
import org.apache.james.modules.server.DropListsRoutesModule;
import org.apache.james.modules.server.JMXServerModule;
import org.apache.james.modules.server.TaskManagerModule;
import org.apache.james.modules.server.WebAdminServerModule;
import org.apache.james.oidc.memory.CaffeineOidcTokenCacheModule;
import org.apache.james.rate.limiter.memory.MemoryRateLimiterModule;
import org.apache.james.util.Host;
import org.apache.james.utils.GuiceLoader;

import com.google.common.collect.ImmutableList;
import com.google.inject.AbstractModule;
import com.google.inject.Module;
import com.google.inject.Provides;
import com.google.inject.Singleton;
import com.google.inject.util.Modules;
import com.linagora.tmail.AmqpUri;
import com.linagora.tmail.ExtensionModuleProvider;
import com.linagora.tmail.NoopGuiceLoader;
import com.linagora.tmail.OpenPaasContactsConsumerModule;
import com.linagora.tmail.OpenPaasModule;
import com.linagora.tmail.OpenPaasModuleChooserConfiguration;
import com.linagora.tmail.configuration.OpenPaasConfiguration;
import com.linagora.tmail.disconnector.EventBusDisconnectorModule;
import com.linagora.tmail.dkim.MemoryDomainDkimRepositoryModule;
import com.linagora.tmail.imap.TMailIMAPModule;
import com.linagora.tmail.james.app.modules.jmap.MemoryDomainSignatureTemplateRepositoryModule;
import com.linagora.tmail.james.app.modules.jmap.MemoryDownloadAllModule;
import com.linagora.tmail.james.app.modules.jmap.MemoryFirebaseSubscriptionRepositoryModule;
import com.linagora.tmail.james.app.modules.jmap.MemoryJmapSettingsRepositoryModule;
import com.linagora.tmail.james.app.modules.jmap.MemoryKeywordEmailQueryViewModule;
import com.linagora.tmail.james.app.modules.jmap.MemoryLabelRepositoryModule;
import com.linagora.tmail.james.app.modules.jmap.MemoryTmailEventBusModule;
import com.linagora.tmail.james.app.modules.jmap.MemoryUnauthenticatedDownloadTokenRepositoryModule;
import com.linagora.tmail.james.app.modules.jmap.PublicAssetsMemoryModule;
import com.linagora.tmail.james.jmap.ApplicativeAccountsCapabilitiesModule;
import com.linagora.tmail.james.jmap.ContactSupportCapabilitiesModule;
import com.linagora.tmail.james.jmap.TMailJMAPModule;
import com.linagora.tmail.james.jmap.blob.UnauthenticatedBlobAccessJmapModule;
import com.linagora.tmail.james.jmap.contact.InMemoryEmailAddressContactSearchEngineModule;
import com.linagora.tmail.james.jmap.firebase.FirebaseCommonModule;
import com.linagora.tmail.james.jmap.firebase.FirebaseModuleChooserConfiguration;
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
import com.linagora.tmail.james.jmap.oidc.OidcBackchannelLogoutRoutesModule;
import com.linagora.tmail.james.jmap.oidc.WebFingerModule;
import com.linagora.tmail.james.jmap.publicAsset.PublicAssetsModule;
import com.linagora.tmail.james.jmap.routes.DownloadAllRoutesModule;
import com.linagora.tmail.james.jmap.service.discovery.LinagoraServicesDiscoveryModule;
import com.linagora.tmail.james.jmap.service.discovery.LinagoraServicesDiscoveryModuleChooserConfiguration;
import com.linagora.tmail.james.jmap.team.mailboxes.TeamMailboxJmapModule;
import com.linagora.tmail.james.jmap.ticket.TicketRoutesModule;
import com.linagora.tmail.james.jmap.upload.UploadFromUrlJmapModule;
import com.linagora.tmail.listener.CollectTrustedContactsListenerModule;
import com.linagora.tmail.listener.FilteringRuleReferenceUpdaterListenerModule;
import com.linagora.tmail.mailbox.quota.memory.MemoryUserQuotaReporterModule;
import com.linagora.tmail.organisation.OrganisationFoldersModule;
import com.linagora.tmail.rate.limiter.api.memory.MemoryRateLimitingModule;
import com.linagora.tmail.rspamd.RspamdModule;
import com.linagora.tmail.smtp.TMailSMTPModule;
import com.linagora.tmail.team.TMailScanningQuotaSearcherModule;
import com.linagora.tmail.team.TeamMailboxModule;
import com.linagora.tmail.vault.TMailDeletedMessageVaultModule;
import com.linagora.tmail.webadmin.EmailAddressContactRoutesModule;
import com.linagora.tmail.webadmin.RateLimitsRoutesModule;
import com.linagora.tmail.webadmin.TeamMailboxRoutesModule;
import com.linagora.tmail.webadmin.TeamMailboxVaultRoutesModule;
import com.linagora.tmail.webadmin.archival.InboxArchivalTaskModule;
import com.linagora.tmail.webadmin.cleanup.MailboxesCleanupModule;
import com.linagora.tmail.webadmin.contact.aucomplete.ContactIndexingModule;
import com.linagora.tmail.webadmin.data.DomainTasksModule;
import com.linagora.tmail.webadmin.dkim.DomainDkimRoutesModule;
import com.linagora.tmail.webadmin.domainsignature.DomainSignatureTemplateRoutesModule;
import com.linagora.tmail.webadmin.jmap.JmapSettingsReportRoutesModule;
import com.linagora.tmail.webadmin.jmap.JmapSettingsRoutesModule;
import com.linagora.tmail.webadmin.label.LabelRoutesModule;
import com.linagora.tmail.webadmin.mailbox.MailboxResourcesLocationRoutesModule;
import com.linagora.tmail.webadmin.mailinglist.MailingListConfigurationModule;
import com.linagora.tmail.webadmin.mailinglist.MailingListRoutesModule;
import com.linagora.tmail.webadmin.organisationtemplates.OrganisationTemplatesRoutesModule;
import com.linagora.tmail.webadmin.quota.UserQuotaReporterRoutesModule;
import com.linagora.tmail.webadmin.templates.TemplatesProvisionModule;

public class MemoryServer {
    public static final Module IN_MEMORY_SERVER_MODULE = Modules.combine(
        new MailetProcessingModule(),
        new BlobMemoryModule(),
        new TMailDeletedMessageVaultModule(),
        new BlobExportMechanismModule(),
        new MailboxModule(),
        new MemoryDataModule(),
        new MemoryDelegationStoreModule(),
        new MemoryEventStoreModule(),
        new MemoryMailboxModule(),
        new MemoryMailQueueModule(),
        new TaskManagerModule());

    public static final Module PROTOCOLS = Modules.combine(
        new IMAPServerModule(),
        new LegacyEncryptionModule(),
        new ManageSieveServerModule(),
        new ProtocolHandlerModule(),
        new SMTPServerModule());

    public static final Module JMAP_LINAGORA = Modules.override(
        JMAP,
        new TMailJMAPModule(),
        new CalendarEventMethodModule(),
        new ContactAutocompleteMethodModule(),
        new ContactIndexingModule(),
        new CustomMethodModule(),
        new EmailSendMethodModule(),
        new FilterGetMethodModule(),
        new FilterSetMethodModule(),
        new ForwardGetMethodModule(),
        new ForwardSetMethodModule(),
        new TicketRoutesModule(),
        new WebFingerModule(),
        new EmailRecoveryActionMethodModule(),
        new LabelMethodModule(),
        new JmapSettingsMethodModule(),
        new PublicAssetsModule(),
        new PublicAssetsMemoryModule(),
        new MessageVaultCapabilitiesModule(),
        new MailboxesCleanupModule(),
        new OrganisationTemplatesRoutesModule(),
        new TemplatesProvisionModule(),
        new DomainTasksModule(),
        new MailboxResourcesLocationRoutesModule(),
        new InboxArchivalTaskModule(),
        new ContactSupportCapabilitiesModule(),
        new ApplicativeAccountsCapabilitiesModule(),
        new UnauthenticatedBlobAccessJmapModule(),
        new DownloadAllRoutesModule(),
        new MailboxClearMethodModule(),
        new FolderFilteringActionMethodModule())
        .with(new TeamMailboxJmapModule());

    public static final Module MODULES = Modules.override(
          IN_MEMORY_SERVER_MODULE,
          PROTOCOLS,
          JMAP_LINAGORA,
          WEBADMIN,
          new TeamMailboxModule(),
          new TeamMailboxRoutesModule(),
          new TeamMailboxVaultRoutesModule(),
          new LabelRoutesModule(),
          new JmapSettingsReportRoutesModule(),
          new JmapSettingsRoutesModule(),
          new DKIMMailetModule())
        .with(WebAdminServerModule.defaultPasswordGenerationModule(false),
            new TeamMailboxModule(),
            new OrganisationFoldersModule(),
            new TMailScanningQuotaSearcherModule(),
            new MemoryRateLimiterModule(),
            new MemoryRateLimitingModule(),
            new RateLimitsRoutesModule(),
            new DomainDkimRoutesModule(),
            new MemoryUserQuotaReporterModule(),
            new UserQuotaReporterRoutesModule(),
            new InMemoryEmailAddressContactSearchEngineModule(),
            new MemoryTmailEventBusModule(),
            new EmailAddressContactRoutesModule(),
            new MemoryDomainSignatureTemplateRepositoryModule(),
            new MemoryDomainDkimRepositoryModule(),
            new MemoryLabelRepositoryModule(),
            new MemoryKeywordEmailQueryViewModule(),
            new MemoryJmapSettingsRepositoryModule(),
            new MemoryUnauthenticatedDownloadTokenRepositoryModule(),
            new PublicAssetsMemoryModule(),
            new TMailMailboxSortOrderProviderModule(),
            new TMailIMAPModule(),
            new TMailSMTPModule(),
            new MemoryDownloadAllModule(),
            new EventBusDisconnectorModule(),
            new CollectTrustedContactsListenerModule(),
            new FilteringRuleReferenceUpdaterListenerModule());

    public static void main(String[] args) throws Exception {
        MemoryConfiguration configuration = MemoryConfiguration.builder()
            .useWorkingDirectoryEnvProperty()
            .build();

        LOGGER.info("Loading configuration {}", configuration.toString());
        GuiceJamesServer server = createServer(configuration)
            .combineWith(new JMXServerModule());

        JamesServerMain.main(server);
    }

    public static GuiceJamesServer createServer(MemoryConfiguration configuration) {
        ExtraProperties.initialize();

        return GuiceJamesServer.forConfiguration(configuration)
            .combineWith(MODULES)
            .overrideWith(chooseSslStrategyModule())
            .combineWith(new UsersRepositoryModuleChooser(new MemoryUsersRepositoryModule())
                .chooseModules(configuration.usersRepositoryImplementation()))
            .combineWith(chooseDomainSignatureModule(configuration.usersRepositoryImplementation()))
            .combineWith(chooseFirebase(configuration.firebaseModuleChooserConfiguration()))
            .combineWith(chooseLinagoraServiceDiscovery(configuration.linagoraServicesDiscoveryModuleChooserConfiguration()))
            .combineWith(choosePop3ServerModule(configuration))
            .combineWith(chooseDropListsModule(configuration))
            .combineWith(chooseRspamdModule(configuration))
            .overrideWith(ExtensionModuleProvider.extentionModules(configuration.extentionConfiguration()))
            .overrideWith(chooseOpenPaas(configuration.openPaasModuleChooserConfiguration()))
            .overrideWith(chooseJmapModule(configuration))
            .overrideWith(UploadFromUrlJmapModule.from(configuration))
            .overrideWith(chooseJmapOidc(configuration))
            .overrideWith(chooseJmapModule(configuration))
            .overrideWith(binder -> {
                binder.bind(GuiceLoader.class).to(NoopGuiceLoader.class);
                binder.bind(NoopGuiceLoader.class).in(Singleton.class);
            });
    }

    private static Module chooseSslStrategyModule() {
        if (Boolean.getBoolean("james.tcnative.enabled")) {
            return new TCNativeEncryptionModule();
        }
        return new LegacyEncryptionModule();
    }

    private static Module chooseJmapModule(MemoryConfiguration configuration) {
        if (configuration.jmapEnabled()) {
            return new JMAPListenerModule();
        }
        return binder -> {
        };
    }

    private static List<Module> chooseDomainSignatureModule(UsersRepositoryModuleChooser.Implementation implementation) {
        if (implementation == UsersRepositoryModuleChooser.Implementation.LDAP) {
            return List.of(new DomainSignatureTemplateRoutesModule(), new MailingListConfigurationModule(), new MailingListRoutesModule());
        }
        return List.of();
    }

    private static List<Module> chooseFirebase(FirebaseModuleChooserConfiguration moduleChooserConfiguration) {
        if (moduleChooserConfiguration.enable()) {
            return List.of(new MemoryFirebaseSubscriptionRepositoryModule(), new FirebaseCommonModule());
        }
        return List.of();
    }

    private static List<Module> chooseLinagoraServiceDiscovery(LinagoraServicesDiscoveryModuleChooserConfiguration moduleChooserConfiguration) {
        if (moduleChooserConfiguration.enable()) {
            return List.of(new LinagoraServicesDiscoveryModule());
        }
        return List.of();
    }

    private static List<Module> chooseOpenPaas(OpenPaasModuleChooserConfiguration moduleChooserConfiguration) {
        if (moduleChooserConfiguration.enabled()) {
            ImmutableList.Builder<Module> moduleBuilder = ImmutableList.<Module>builder().add(new OpenPaasModule());

            if (moduleChooserConfiguration.shouldEnableDavServerInteraction()) {
                moduleBuilder.add(new OpenPaasModule.DavModule());
            }
            moduleBuilder.add(CALDAV_SUPPORT_MODULE_PROVIDER.apply(moduleChooserConfiguration.shouldEnableDavServerInteraction()));
            if (moduleChooserConfiguration.contactsConsumerEnabled()) {
                moduleBuilder.add(Modules.override(new OpenPaasContactsConsumerModule())
                    .with(new AbstractModule() {
                        @Provides
                        @Named(OPENPAAS_INJECTION_KEY)
                        @Singleton
                        public RabbitMQConfiguration provideRabbitMQConfiguration(OpenPaasConfiguration openPaasConfiguration) {
                            List<AmqpUri> uris = openPaasConfiguration.contactConsumerConfiguration().get().amqpUri();
                            return uris.getFirst()
                                .toRabbitMqConfiguration()
                                .hosts(uris.stream().map(uri -> Host.from(uri.getUri().getHost(), uri.getPort())).collect(ImmutableList.toImmutableList()))
                                .build();
                        }
                    }));
            }
            return moduleBuilder.build();
        }
        return List.of(CALDAV_SUPPORT_MODULE_PROVIDER.apply(!CALDAV_SUPPORTED));
    }

    private static Module chooseDropListsModule(MemoryConfiguration configuration) {
        if (configuration.dropListEnabled()) {
            return Modules.combine(new MemoryDropListsModule(), new DropListsRoutesModule());
        }
        return binder -> {

        };
    }

    private static Module chooseRspamdModule(MemoryConfiguration configuration) {
        if (configuration.hasConfigurationProperties("rspamd")) {
            return new RspamdModule();
        }
        return Modules.EMPTY_MODULE;
    }

    private static Module choosePop3ServerModule(MemoryConfiguration configuration) {
        try {
            if (CollectionUtils.isNotEmpty(configuration.fileConfigurationProvider().getConfiguration("pop3server").configurationsAt("pop3server"))) {
                return new POP3ServerModule();
            }
            return Modules.EMPTY_MODULE;
        } catch (ConfigurationException exception) {
            return Modules.EMPTY_MODULE;
        }
    }

    private static Module chooseJmapOidc(MemoryConfiguration configuration) {
        if (configuration.oidcEnabled()) {
            return Modules.combine(new JMAPOidcModule(), new OidcBackchannelLogoutRoutesModule(),
                new CaffeineOidcTokenCacheModule());
        }
        return binder -> {

        };
    }
}
