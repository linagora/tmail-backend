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

package com.linagora.tmail.classifier.listener;

import static com.linagora.tmail.classifier.listener.MockLlmMailClassifierListenerTest.setUpIdentityRepository;
import static com.linagora.tmail.common.chatlanguagemodel.LlmConfig.DEFAULT_TIMEOUT;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import jakarta.mail.Flags;

import org.apache.commons.configuration2.BaseHierarchicalConfiguration;
import org.apache.commons.configuration2.HierarchicalConfiguration;
import org.apache.commons.configuration2.tree.ImmutableNode;
import org.apache.james.events.EventBus;
import org.apache.james.events.InVMEventBus;
import org.apache.james.events.MemoryEventDeadLetters;
import org.apache.james.events.RetryBackoffConfiguration;
import org.apache.james.events.delivery.InVmEventDelivery;
import org.apache.james.jmap.api.identity.IdentityRepository;
import org.apache.james.jmap.utils.JsoupHtmlTextExtractor;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageIdManager;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.FetchGroup;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.mailbox.model.MessageResult;
import org.apache.james.mailbox.store.StoreMailboxManager;
import org.apache.james.mailbox.store.SystemMailboxesProviderImpl;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.apache.james.util.html.HtmlTextExtractor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;

import com.google.common.collect.ImmutableMap;
import com.linagora.tmail.classifier.prompt.DefaultPromptRetrieverFactory;
import com.linagora.tmail.classifier.prompt.PromptRetriever;
import com.linagora.tmail.classifier.prompt.PromptRetrieverConfiguration;
import com.linagora.tmail.common.chatlanguagemodel.ChatModelProvider;
import com.linagora.tmail.common.chatlanguagemodel.LlmConfig;
import com.linagora.tmail.common.chatlanguagemodel.LlmModel;
import com.linagora.tmail.common.chatlanguagemodel.StreamChatLanguageModelFactory;
import com.linagora.tmail.common.quota.AiAdmission;
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter;
import com.linagora.tmail.james.jmap.label.LabelRepository;
import com.linagora.tmail.james.jmap.label.MemoryLabelRepository;
import com.linagora.tmail.james.jmap.model.Color;
import com.linagora.tmail.james.jmap.model.DisplayName;
import com.linagora.tmail.james.jmap.model.Label;
import com.linagora.tmail.james.jmap.model.LabelCreationRequest;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepositoryJavaUtils;
import com.linagora.tmail.james.jmap.settings.MemoryJmapSettingsRepository;

import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import reactor.core.publisher.Mono;

@Disabled("Manual run. Requires a valid Linagora AI's API key to be run, and depends on the labelIds assigned in the MemoryLabelRepository setup.")
public class LinagoraLlmMailClassifierListenerTest implements LlmMailClassifierListenerContract {

    private MessageIdManager messageIdManager;
    private MailboxSession aliceSession;
    private MessageManager aliceInbox;
    private MessageManager aliceSpam;
    private MessageManager aliceCustomMailbox;
    private HierarchicalConfiguration<ImmutableNode> listenerConfig;
    private StoreMailboxManager mailboxManager;
    private StreamingChatLanguageModel chatLanguageModel;
    private IdentityRepository identityRepository;
    private JmapSettingsRepository jmapSettingsRepository;
    private JmapSettingsRepositoryJavaUtils jmapSettingsRepositoryUtils;
    private LlmMailClassifierListener listener;
    private LlmMailBackendClassifierListener backendListener;
    private PromptRetriever.Factory promptRetrieverFactory;
    private LabelRepository labelRepository;
    private EventBus tmailEventBus;
    private ApplyWhenFilter applyWhenFilter;
    private String label1Id;
    private String label2Id;
    private String label3Id;

    @BeforeEach
    void setup() throws Exception {
        RetryBackoffConfiguration backoffConfiguration = RetryBackoffConfiguration.builder()
            .maxRetries(2)
            .firstBackoff(Duration.ofMillis(1))
            .jitterFactor(0.5)
            .build();

        MemoryEventDeadLetters eventDeadLetters = new MemoryEventDeadLetters();

        InMemoryIntegrationResources resources = InMemoryIntegrationResources.builder()
            .preProvisionnedFakeAuthenticator()
            .fakeAuthorizator()
            .eventBus(new InVMEventBus(new InVmEventDelivery(new RecordingMetricFactory()), backoffConfiguration, eventDeadLetters))
            .defaultAnnotationLimits()
            .defaultMessageParser()
            .scanningSearchIndex()
            .noPreDeletionHooks()
            .storeQuotaManager()
            .build();
        mailboxManager = resources.getMailboxManager();
        messageIdManager = resources.getMessageIdManager();
        MetricFactory metricFactory = new RecordingMetricFactory();
        HtmlTextExtractor htmlTextExtractor = new JsoupHtmlTextExtractor();
        tmailEventBus = new InVMEventBus(new InVmEventDelivery(metricFactory), backoffConfiguration, eventDeadLetters);
        applyWhenFilter = new ApplyWhenFilter.Always();

        aliceSession = mailboxManager.createSystemSession(ALICE);
        MailboxPath aliceInboxPath = MailboxPath.inbox(ALICE);
        MailboxPath spamMailboxPath = MailboxPath.forUser(ALICE, "Spam");
        mailboxManager.createMailbox(aliceInboxPath, aliceSession);
        mailboxManager.createMailbox(spamMailboxPath, aliceSession);
        aliceInbox = mailboxManager.getMailbox(aliceInboxPath, aliceSession);
        aliceSpam = mailboxManager.getMailbox(spamMailboxPath, aliceSession);
        mailboxManager.createMailbox(MailboxPath.forUser(ALICE, "customMailbox"), aliceSession);
        aliceCustomMailbox = mailboxManager.getMailbox(MailboxPath.forUser(ALICE, "customMailbox"), aliceSession);

        listenerConfig = new BaseHierarchicalConfiguration();
        listenerConfig.addProperty("systemPrompt", PromptRetrieverConfiguration.DEFAULT_SYSTEM_PROMPT);
        promptRetrieverFactory = new DefaultPromptRetrieverFactory();
        LlmConfig llmConfig = new LlmConfig(
            Optional.ofNullable(System.getenv("LLM_API_KEY")).orElse("change-me"),
            new LlmModel("openai/gpt-oss-120b"),
            URI.create("https://ai.linagora.com/api/v1/").toURL(),
            DEFAULT_TIMEOUT);
        StreamChatLanguageModelFactory streamChatLanguageModelFactory = new StreamChatLanguageModelFactory();
        chatLanguageModel = streamChatLanguageModelFactory.createChatLanguageModel(llmConfig);
        identityRepository = setUpIdentityRepository(tmailEventBus);
        jmapSettingsRepository = new MemoryJmapSettingsRepository();
        labelRepository = new MemoryLabelRepository(tmailEventBus);
        Label label1 = Mono.from(labelRepository.addLabel(ALICE, new LabelCreationRequest(new DisplayName("Production-Incident"), scala.Option.apply(new Color("#0000")), scala.Option.apply("work or production incident"), false))).block();
        Label label2 =Mono.from(labelRepository.addLabel(ALICE, new LabelCreationRequest(new DisplayName("Payment-Alert"), scala.Option.apply(new Color("#0000")), scala.Option.apply("This is a payment reminder alert"), false))).block();
        Label label3 =Mono.from(labelRepository.addLabel(ALICE, new LabelCreationRequest(new DisplayName("Hiring"), scala.Option.apply(new Color("#0000")), scala.Option.apply("This is a recruitment process related email"), false))).block();
        label1Id = label1.keyword();
        label2Id = label2.keyword();
        label3Id = label3.keyword();

        jmapSettingsRepositoryUtils = new JmapSettingsRepositoryJavaUtils(jmapSettingsRepository);

        listener = new LlmMailClassifierListener(
            mailboxManager,
            messageIdManager,
            new SystemMailboxesProviderImpl(mailboxManager),
            jmapSettingsRepository,
            tmailEventBus,
            listenerConfig,
            applyWhenFilter);
        backendListener = new LlmMailBackendClassifierListener(
            mailboxManager,
            messageIdManager,
            ChatModelProvider.of(chatLanguageModel),
            htmlTextExtractor,
            identityRepository,
            metricFactory,
            labelRepository,
            listenerConfig,
            promptRetrieverFactory,
            AiAdmission.ADMIT_ALL);

        jmapSettingsRepositoryUtils().reset(ALICE, ImmutableMap.of("ai.label-categorization.enabled", "true"));
        System.setProperty("tmail.ai.label.relevance.audit.track", "true");
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("tmail.ai.label.relevance.audit.track");
    }

    @Override
    public MessageManager aliceInbox() {
        return aliceInbox;
    }

    @Override
    public MessageManager aliceSpam() {
        return aliceSpam;
    }

    @Override
    public MessageManager aliceCustomMailbox() {
        return aliceCustomMailbox;
    }

    @Override
    public MailboxSession aliceSession() {
        return aliceSession;
    }

    @Override
    public HierarchicalConfiguration<ImmutableNode> listenerConfig() {
        return listenerConfig;
    }

    @Override
    public void resetListenerWithConfig(HierarchicalConfiguration<ImmutableNode> overrideConfig) {
        listener = new LlmMailClassifierListener(
            mailboxManager,
            messageIdManager,
            new SystemMailboxesProviderImpl(mailboxManager),
            jmapSettingsRepository,
            tmailEventBus,
            overrideConfig,
            new ApplyWhenFilter.Always());
        backendListener = new LlmMailBackendClassifierListener(
            mailboxManager,
            messageIdManager,
            ChatModelProvider.of(chatLanguageModel),
            new JsoupHtmlTextExtractor(),
            identityRepository,
            new RecordingMetricFactory(),
            labelRepository,
            overrideConfig,
            new DefaultPromptRetrieverFactory(),
            AiAdmission.ADMIT_ALL);
    }

    @Override
    public void registerListenerToEventBus() {
        mailboxManager.getEventBus().register(listener);
        tmailEventBus.register(backendListener);
    }

    @Override
    public JmapSettingsRepositoryJavaUtils jmapSettingsRepositoryUtils() {
        return jmapSettingsRepositoryUtils;
    }

    @Override
    public Mono<Flags> readFlags(MessageId messageId, MailboxSession userSession) {
        return Mono.from(messageIdManager.getMessagesReactive(List.of(messageId), FetchGroup.MINIMAL, userSession))
            .map(MessageResult::getFlags);
    }

    @Override
    public String getLabel1Id() {
        return label1Id;
    }

    @Override
    public String getLabel2Id() {
        return label2Id;
    }

    @Override
    public String getLabel3Id() {
        return label3Id;
    }

    @Override
    public String markLabelAsSave(String labelKeyword){
        return labelKeyword + "-save";
    }
}
