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

package com.linagora.tmail.common;

import static com.linagora.tmail.classifier.listener.LlmMailBackendClassifierListener.LLM_MAIL_CLASSIFIER_CONFIGURATION;
import static com.linagora.tmail.event.TmailEventModule.TMAIL_EVENT_BUS_INJECT_NAME;
import static org.apache.james.events.EventDeadLettersHealthCheck.DEAD_LETTERS_IGNORED_GROUPS;

import java.io.FileNotFoundException;
import java.util.Optional;

import org.apache.commons.configuration2.BaseHierarchicalConfiguration;
import org.apache.commons.configuration2.Configuration;
import org.apache.commons.configuration2.HierarchicalConfiguration;
import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.commons.configuration2.tree.ImmutableNode;
import org.apache.james.events.EventListener;
import org.apache.james.events.EventSerializer;
import org.apache.james.events.Group;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.modules.mailbox.ListenerConfiguration;
import org.apache.james.modules.mailbox.ListenersConfiguration;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;
import org.apache.james.utils.ClassName;
import org.apache.james.utils.GuiceLoader;
import org.apache.james.utils.NamingScheme;
import org.apache.james.utils.PropertiesProvider;

import com.google.inject.AbstractModule;
import com.google.inject.Injector;
import com.google.inject.Key;
import com.google.inject.Provides;
import com.google.inject.Singleton;
import com.google.inject.multibindings.Multibinder;
import com.google.inject.multibindings.ProvidesIntoSet;
import com.google.inject.name.Named;
import com.google.inject.name.Names;
import com.linagora.tmail.classifier.event.AIAnalysisNeededEventSerializer;
import com.linagora.tmail.classifier.listener.LlmMailBackendClassifierListener;
import com.linagora.tmail.classifier.listener.LlmMailClassifierListener;
import com.linagora.tmail.classifier.prompt.DefaultPromptRetrieverFactory;
import com.linagora.tmail.classifier.prompt.PromptRetriever;
import com.linagora.tmail.common.chatlanguagemodel.CachingChatModelProvider;
import com.linagora.tmail.common.chatlanguagemodel.ChatModelProvider;
import com.linagora.tmail.common.chatlanguagemodel.LlmConfig;
import com.linagora.tmail.common.chatlanguagemodel.StreamChatLanguageModelFactory;
import com.linagora.tmail.common.quota.AiAdmission;
import com.linagora.tmail.common.quota.QuotaServiceAdmission;
import com.linagora.tmail.common.quota.QuotaServiceConfiguration;
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter;
import com.linagora.tmail.rag.configuration.RagConfig;
import com.linagora.tmail.rag.httpclient.OpenRagClient;
import com.linagora.tmail.rag.listener.RagListener;
import com.linagora.tmail.rag.utils.LdapWorkspaceResolver;
import com.linagora.tmail.rag.utils.Partition;
import com.linagora.tmail.redactionalhelper.AIRedactionalHelper;
import com.linagora.tmail.redactionalhelper.LangchainAIRedactionalHelper;
import com.linagora.tmail.scribe.ScribeClient;
import com.linagora.tmail.scribe.ScribeConfiguration;
import com.unboundid.ldap.sdk.LDAPConnectionPool;

public class AIBaseModule extends AbstractModule {
    private static final String AI_JMAP_CAPABILITY_APPLY_WHEN = "ai.jmap.capability.applyWhen";

    @Override
    protected void configure() {
        bind(AIRedactionalHelper.class).to(LangchainAIRedactionalHelper.class);
        bind(PromptRetriever.Factory.class).toInstance(
            new DefaultPromptRetrieverFactory());
        Multibinder<Group> deadLetterIgnoredGroups = Multibinder.newSetBinder(binder(), Group.class, Names.named(DEAD_LETTERS_IGNORED_GROUPS));
        deadLetterIgnoredGroups.addBinding().toInstance(RagListener.GROUP);
        deadLetterIgnoredGroups.addBinding().toInstance(LlmMailClassifierListener.GROUP);
        deadLetterIgnoredGroups.addBinding().toInstance(LlmMailBackendClassifierListener.GROUP);
        // Backward-compatible old group names (see deprecated wrappers in com.linagora.tmail.mailet.rag / com.linagora.tmail.listener.rag)
        deadLetterIgnoredGroups.addBinding().toInstance(new Group() {
            @Override
            public String asString() {
                return "com.linagora.tmail.mailet.rag.RagListener$RagListenerGroup";
            }
        });
        deadLetterIgnoredGroups.addBinding().toInstance(new Group() {
            @Override
            public String asString() {
                return "com.linagora.tmail.listener.rag.LlmMailClassifierListener$LlmMailPrioritizationClassifierGroup";
            }
        });
        deadLetterIgnoredGroups.addBinding().toInstance(new Group() {
            @Override
            public String asString() {
                return "com.linagora.tmail.listener.rag.LlmMailBackendClassifierListener$LlmMailPrioritizationBackendClassifierGroup";
            }
        });

        Multibinder.newSetBinder(binder(), EventListener.ReactiveGroupEventListener.class, Names.named(TMAIL_EVENT_BUS_INJECT_NAME))
            .addBinding()
            .to(LlmMailBackendClassifierListener.class);
    }

    @Provides
    @Singleton
    @Named("ai")
    public Configuration getAIBotConfigurations(PropertiesProvider propertiesProvider) throws ConfigurationException, FileNotFoundException {
        return propertiesProvider.getConfiguration("ai");
    }

    @Provides
    @Singleton
    @Named(LLM_MAIL_CLASSIFIER_CONFIGURATION)
    public HierarchicalConfiguration<ImmutableNode> provideLlmMailPrioritizationListenerConfiguration(ListenersConfiguration listenersConfiguration) {
        return listenersConfiguration.getListenersConfiguration()
            .stream()
            .filter(listener -> {
                String clazz = listener.getClazz();
                // Accept both new and legacy (deprecated) class names for backward compatibility
                return clazz.equals(LlmMailClassifierListener.class.getCanonicalName())
                    || clazz.equals("com.linagora.tmail.listener.rag.LlmMailClassifierListener");
            })
            .map(ListenerConfiguration::getConfiguration)
            .flatMap(Optional::stream)
            .findFirst()
            .orElseGet(BaseHierarchicalConfiguration::new);
    }

    @ProvidesIntoSet
    public EventSerializer provideAIAnalysisNeededEventSerializer(AIAnalysisNeededEventSerializer aiAnalysisNeededEventSerializer) {
        return aiAnalysisNeededEventSerializer;
    }

    @Provides
    public static LlmConfig provideAiBotExtensionConfiguration(@Named("ai") Configuration configuration) {
        return LlmConfig.from(configuration);
    }

    @Provides
    @Singleton
    public ApplyWhenFilter provideApplyWhenFilter(@Named("ai") Configuration configuration, GuiceLoader guiceLoader) {
        return Optional.ofNullable(configuration.getString(AI_JMAP_CAPABILITY_APPLY_WHEN))
            .filter(name -> !name.isBlank())
            .map(name -> loadApplyWhenFilter(name, guiceLoader))
            .orElse(new ApplyWhenFilter.Always());
    }

    private ApplyWhenFilter loadApplyWhenFilter(String className, GuiceLoader guiceLoader) {
        try {
            return guiceLoader.<ApplyWhenFilter>withNamingSheme(NamingScheme.IDENTITY)
                .instantiate(new ClassName(className));
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to load ApplyWhenFilter `" + className + "`", e);
        }
    }

    @Provides
    public static RagConfig provideRagConfiguration(@Named("ai") Configuration configuration) {
        return RagConfig.from(configuration);
    }

    @Provides
    @Singleton
    public ChatModelProvider provideChatModelProvider(LlmConfig config, StreamChatLanguageModelFactory chatLanguageModelFactory) {
        return new CachingChatModelProvider(config, chatLanguageModelFactory);
    }

    @Provides
    @Singleton
    public AiAdmission provideAiAdmission(@Named("ai") Configuration configuration, MetricFactory metricFactory) {
        return QuotaServiceConfiguration.from(configuration)
            .<AiAdmission>map(quotaServiceConfiguration -> new QuotaServiceAdmission(quotaServiceConfiguration, metricFactory))
            .orElse(AiAdmission.ADMIT_ALL);
    }

    @Provides
    @Singleton
    public OpenRagClient provideOpenRagClient(RagConfig ragConfig) {
        return new OpenRagClient(ragConfig);
    }

    @Provides
    public static ScribeConfiguration provideScribeConfiguration(@Named("ai") Configuration configuration) {
        return ScribeConfiguration.from(configuration);
    }

    @Provides
    @Singleton
    public ScribeClient provideScribeClient(ScribeConfiguration scribeConfig) {
        return new ScribeClient(scribeConfig);
    }

    @Provides
    @Singleton
    public Partition.Factory provideRagPartitionFactory(RagConfig ragConfig, Injector injector) {
        if (ragConfig.usesWorkspacePartition()) {
            // LDAP beans are only bound on LDAP deployments: only look them up when the {workspace} placeholder needs them
            LdapWorkspaceResolver workspaceResolver = new LdapWorkspaceResolver(requireLdapBinding(injector, LDAPConnectionPool.class),
                requireLdapBinding(injector, LdapRepositoryConfiguration.class), ragConfig.getPartitionWorkspaceAttribute());
            return Partition.Factory.fromWorkspacePattern(ragConfig.getPartitionPattern(), ragConfig.getPartitionFallbackPattern(), workspaceResolver);
        }
        return Partition.Factory.fromPattern(ragConfig.getPartitionPattern());
    }

    private static <T> T requireLdapBinding(Injector injector, Class<T> clazz) {
        return Optional.ofNullable(injector.getExistingBinding(Key.get(clazz)))
            .map(binding -> binding.getProvider().get())
            .orElseThrow(() -> new IllegalStateException("The " + Partition.WORKSPACE_PLACEHOLDER + " RAG partition placeholder requires " +
                "an LDAP users repository, but no " + clazz.getSimpleName() + " is bound"));
    }
}
