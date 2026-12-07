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

import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.mail.Flags;
import jakarta.mail.internet.AddressException;

import org.apache.commons.configuration2.BaseHierarchicalConfiguration;
import org.apache.commons.configuration2.HierarchicalConfiguration;
import org.apache.commons.configuration2.tree.ImmutableNode;
import org.apache.james.core.MailAddress;
import org.apache.james.events.Event;
import org.apache.james.events.EventBus;
import org.apache.james.events.InVMEventBus;
import org.apache.james.events.MemoryEventDeadLetters;
import org.apache.james.events.RetryBackoffConfiguration;
import org.apache.james.events.delivery.InVmEventDelivery;
import org.apache.james.jmap.api.identity.DefaultIdentitySupplier;
import org.apache.james.jmap.api.identity.IdentityCreationRequest;
import org.apache.james.jmap.api.identity.IdentityRepository;
import org.apache.james.jmap.api.model.EmailAddress;
import org.apache.james.jmap.memory.identity.MemoryCustomIdentityDAO;
import org.apache.james.jmap.utils.JsoupHtmlTextExtractor;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageIdManager;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.ComposedMessageId;
import org.apache.james.mailbox.model.FetchGroup;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.mailbox.model.MessageResult;
import org.apache.james.mailbox.store.StoreMailboxManager;
import org.apache.james.mailbox.store.SystemMailboxesProviderImpl;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.apache.james.mime4j.dom.Message;
import org.apache.james.util.html.HtmlTextExtractor;
import org.awaitility.Durations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.Mockito;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.ImmutableMap;
import com.linagora.tmail.classifier.event.AIAnalysisNeeded;
import com.linagora.tmail.classifier.prompt.DefaultPromptRetrieverFactory;
import com.linagora.tmail.classifier.prompt.PromptRetriever;
import com.linagora.tmail.common.chatlanguagemodel.AttributedStreamingChatModel;
import com.linagora.tmail.common.chatlanguagemodel.GatewayAttribution;
import com.linagora.tmail.common.quota.HttpQuotaAdmission;
import com.linagora.tmail.common.quota.QuotaAdmission;
import com.linagora.tmail.common.quota.QuotaServiceConfiguration;
import com.linagora.tmail.extension.WireMockQuotaServiceExtension;
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter;
import com.linagora.tmail.james.jmap.event.IdentityCreationRequestBuilder;
import com.linagora.tmail.james.jmap.label.LabelRepository;
import com.linagora.tmail.james.jmap.label.MemoryLabelRepository;
import com.linagora.tmail.james.jmap.model.Color;
import com.linagora.tmail.james.jmap.model.DisplayName;
import com.linagora.tmail.james.jmap.model.Label;
import com.linagora.tmail.james.jmap.model.LabelCreationRequest;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepositoryJavaUtils;
import com.linagora.tmail.james.jmap.settings.MemoryJmapSettingsRepository;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.output.Response;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scala.publisher.SMono;

public class MockLlmMailClassifierListenerTest implements LlmMailClassifierListenerContract {

    static class StubModel implements AttributedStreamingChatModel {
        volatile String llOutput;
        final List<GatewayAttribution> attributions = new CopyOnWriteArrayList<>();

        @Override
        public void generate(GatewayAttribution attribution, List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler) {
            attributions.add(attribution);
            handler.onNext(llOutput);
            handler.onComplete(Response.from(AiMessage.from(llOutput)));
        }
    }

    @RegisterExtension
    static WireMockQuotaServiceExtension quotaService = new WireMockQuotaServiceExtension();

    private MessageIdManager messageIdManager;
    private StubModel model;
    private MailboxSession aliceSession;
    private MessageManager aliceInbox;
    private MessageManager aliceSpam;
    private MessageManager aliceCustomMailbox;
    private HierarchicalConfiguration<ImmutableNode> listenerConfig;
    private StoreMailboxManager mailboxManager;
    private IdentityRepository identityRepository;
    private JmapSettingsRepository jmapSettingsRepository;
    private JmapSettingsRepositoryJavaUtils jmapSettingsRepositoryUtils;
    private LlmMailClassifierListener listener;
    private LlmMailBackendClassifierListener backendListener;
    private LabelRepository labelRepository;
    private PromptRetriever.Factory promptRetrieverFactory;
    private EventBus tmailEventBus;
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
        ApplyWhenFilter applyWhenFilter = new ApplyWhenFilter.Always();
        model = new StubModel();
        tmailEventBus = new InVMEventBus(new InVmEventDelivery(metricFactory), backoffConfiguration, eventDeadLetters);

        aliceSession = mailboxManager.createSystemSession(ALICE);
        MailboxPath aliceInboxPath = MailboxPath.inbox(ALICE);
        mailboxManager.createMailbox(aliceInboxPath, aliceSession);
        aliceInbox = mailboxManager.getMailbox(aliceInboxPath, aliceSession);
        MailboxPath spamMailboxPath = MailboxPath.forUser(ALICE, "Spam");
        mailboxManager.createMailbox(spamMailboxPath, aliceSession);
        aliceSpam = mailboxManager.getMailbox(spamMailboxPath, aliceSession);
        aliceCustomMailbox = mailboxManager.getMailbox(spamMailboxPath, aliceSession);

        listenerConfig = new BaseHierarchicalConfiguration();
        identityRepository = setUpIdentityRepository(tmailEventBus);
        jmapSettingsRepository = new MemoryJmapSettingsRepository();
        jmapSettingsRepositoryUtils = new JmapSettingsRepositoryJavaUtils(jmapSettingsRepository);
        labelRepository = new MemoryLabelRepository(tmailEventBus);
        promptRetrieverFactory = new DefaultPromptRetrieverFactory();
        Label label1 = Mono.from(labelRepository.addLabel(ALICE, new LabelCreationRequest(new DisplayName("label1"), scala.Option.apply(new Color("#0000")), scala.Option.apply("label1 description"), false))).block();
        label1Id = label1.keyword();
        Label label2 =Mono.from(labelRepository.addLabel(ALICE, new LabelCreationRequest(new DisplayName("label2"), scala.Option.apply(new Color("#0000")), scala.Option.apply("label2 description"), false))).block();
        label2Id = label2.keyword();
        Label label3 =Mono.from(labelRepository.addLabel(ALICE, new LabelCreationRequest(new DisplayName("label3"), scala.Option.apply(new Color("#0000")), scala.Option.apply("label3 description"), false))).block();
        label3Id = label3.keyword();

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
            model,
            htmlTextExtractor,
            identityRepository,
            metricFactory,
            labelRepository,
            listenerConfig,
            promptRetrieverFactory,
            QuotaAdmission.DISABLED);

        jmapSettingsRepositoryUtils().reset(ALICE, ImmutableMap.of("ai.label-categorization.enabled", "true"));
    }

    public static IdentityRepository setUpIdentityRepository(EventBus eventBus) throws AddressException {
        DefaultIdentitySupplier identityFactory = mock(DefaultIdentitySupplier.class);
        Mockito.when(identityFactory.listIdentities(ALICE))
            .thenReturn(Flux.just(IdentityFixture.ALICE_SERVER_SET_IDENTITY()));
        Mockito.when(identityFactory.userCanSendFrom(any(), any()))
            .thenReturn(SMono.just(true));
        IdentityRepository identityRepository = new IdentityRepository(new MemoryCustomIdentityDAO(eventBus), identityFactory);

        Integer highPriorityOrder = 1;
        Integer lowPriorityOrder = 2;

        IdentityCreationRequest creationRequest1 = IdentityCreationRequestBuilder.builder()
            .email(ALICE.asMailAddress())
            .name("Alice in wonderland")
            .replyTo(List.of(EmailAddress.from(Optional.of("reply name 1"), new MailAddress("reply1@domain.org"))))
            .bcc(List.of(EmailAddress.from(Optional.of("bcc name 1"), new MailAddress("bcc1@domain.org"))))
            .sortOrder(highPriorityOrder)
            .textSignature("textSignature 1")
            .htmlSignature("htmlSignature 1")
            .build();

        IdentityCreationRequest creationRequest2 = IdentityCreationRequestBuilder.builder()
            .email(ALICE.asMailAddress())
            .name("Alice in borderland")
            .replyTo(List.of(EmailAddress.from(Optional.of("reply name 2"), new MailAddress("reply2@domain.org"))))
            .bcc(List.of(EmailAddress.from(Optional.of("bcc name 2"), new MailAddress("bcc2@domain.org"))))
            .sortOrder(lowPriorityOrder)
            .textSignature("textSignature 2")
            .htmlSignature("htmlSignature 2")
            .build();

        Mono.from(identityRepository.save(ALICE, creationRequest1)).block();
        Mono.from(identityRepository.save(ALICE, creationRequest2)).block();

        return identityRepository;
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
            model,
            new JsoupHtmlTextExtractor(),
            identityRepository,
            new RecordingMetricFactory(),
            labelRepository,
            overrideConfig,
            promptRetrieverFactory,
            QuotaAdmission.DISABLED);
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
    public void needActionsLlmHook() {
        this.model.llOutput = """
            %s, %s, %s""".formatted(NEEDS_ACTION_FLAG, label1Id, label2Id);
    }

    @Override
    public void noNeedActionsLlmHook() {
        this.model.llOutput = """
            %s""".formatted(label3Id);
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

    @Test
    void classificationShouldNameTheOwnerOfTheMailboxAndTheClassifierService() throws Exception {
        registerListenerToEventBus();
        needActionsLlmHook();

        aliceInbox.appendMessage(MessageManager.AppendCommand.builder()
                .isDelivery(true)
                .build(Message.Builder.of()
                    .setSubject("URGENT - Production API Failure")
                    .setMessageId("Message-ID")
                    .setFrom(BOB.asString())
                    .setTo(ALICE.asString())
                    .setBody("Please acknowledge as soon as possible.", StandardCharsets.UTF_8)),
            aliceSession);

        CALMLY_AWAIT.atMost(Durations.TEN_SECONDS)
            .untilAsserted(() -> assertThat(model.attributions).hasSize(1));

        GatewayAttribution attribution = model.attributions.get(0);
        assertThat(attribution.headers()).isEqualTo(Map.of("x-litellm-customer-id", "email:alice@example.com"));
        assertThatJson(attribution.applyTo(new ObjectMapper().createObjectNode()).toString()).isEqualTo("""
            {
              "metadata": {
                "service_detail": "mail.classifier",
                "initiator": "system"
              }
            }""");
    }

    private LlmMailBackendClassifierListener listenerAskingAdmissionTo(QuotaServiceConfiguration quotaServiceConfiguration) {
        return new LlmMailBackendClassifierListener(
            mailboxManager,
            messageIdManager,
            model,
            new JsoupHtmlTextExtractor(),
            identityRepository,
            new RecordingMetricFactory(),
            labelRepository,
            listenerConfig,
            promptRetrieverFactory,
            new HttpQuotaAdmission(quotaServiceConfiguration, new RecordingMetricFactory()));
    }

    private ComposedMessageId aMailForAlice() throws Exception {
        return aliceInbox.appendMessage(MessageManager.AppendCommand.builder()
                .build(Message.Builder.of()
                    .setSubject("URGENT - Production API Failure")
                    .setMessageId("Message-ID")
                    .setFrom(BOB.asString())
                    .setTo(ALICE.asString())
                    .setBody("Please acknowledge as soon as possible.", StandardCharsets.UTF_8)),
            aliceSession).getId();
    }

    private void classify(LlmMailBackendClassifierListener listener, ComposedMessageId mail) {
        Mono.from(listener.reactiveEvent(new AIAnalysisNeeded(Event.EventId.random(), ALICE, mail.getMailboxId(), mail.getMessageId())))
            .block(Duration.ofSeconds(30));
    }

    @Test
    void classificationShouldAskTheQuotaServiceAboutTheOwnerOfTheMailbox() throws Exception {
        quotaService.admits();
        needActionsLlmHook();
        ComposedMessageId mail = aMailForAlice();

        classify(listenerAskingAdmissionTo(quotaService.configuration(Duration.ofSeconds(10))), mail);

        quotaService.verify(postRequestedFor(urlEqualTo("/v1/admission"))
            .withRequestBody(equalToJson("""
                {"user":"email:alice@example.com","service":"mail","service_detail":"mail.classifier","initiator":"system"}""")));
    }

    @Test
    void classificationShouldLeaveTheMailUnclassifiedWhenTheQuotaServiceRefuses() throws Exception {
        quotaService.refuses("month", "2026-12-31T23:00:00Z", 1000800);
        needActionsLlmHook();
        ComposedMessageId mail = aMailForAlice();

        classify(listenerAskingAdmissionTo(quotaService.configuration(Duration.ofSeconds(10))), mail);

        assertThat(model.attributions).isEmpty();
        assertThat(readFlags(mail.getMessageId(), aliceSession).block().getUserFlags()).isEmpty();
    }

    @Test
    void classificationShouldGoOnWhenTheQuotaServiceAdmits() throws Exception {
        quotaService.admits();
        needActionsLlmHook();
        ComposedMessageId mail = aMailForAlice();

        classify(listenerAskingAdmissionTo(quotaService.configuration(Duration.ofSeconds(10))), mail);

        assertThat(model.attributions).hasSize(1);
        assertThat(readFlags(mail.getMessageId(), aliceSession).block().getUserFlags())
            .contains(NEEDS_ACTION_FLAG, label1Id, label2Id);
    }

    @Test
    void classificationShouldGoOnWhenTheQuotaServiceIsTooSlow() throws Exception {
        quotaService.answersAfter(Duration.ofSeconds(5), """
            {"admitted":false,"refusal":{"window":"month","resets_at":"2026-12-31T23:00:00Z","retry_after_seconds":1000800,"timezone":"Europe/Paris"}}""");
        needActionsLlmHook();
        ComposedMessageId mail = aMailForAlice();

        classify(listenerAskingAdmissionTo(quotaService.configuration(Duration.ofMillis(300))), mail);

        assertThat(readFlags(mail.getMessageId(), aliceSession).block().getUserFlags())
            .contains(NEEDS_ACTION_FLAG, label1Id, label2Id);
    }

    @Test
    void classificationShouldGoOnWhenTheQuotaServiceIsDown() throws Exception {
        needActionsLlmHook();
        ComposedMessageId mail = aMailForAlice();

        classify(listenerAskingAdmissionTo(new QuotaServiceConfiguration(WireMockQuotaServiceExtension.addressWhereNobodyListens(),
            WireMockQuotaServiceExtension.ADMISSION_KEY, Duration.ofSeconds(10))), mail);

        assertThat(readFlags(mail.getMessageId(), aliceSession).block().getUserFlags())
            .contains(NEEDS_ACTION_FLAG, label1Id, label2Id);
    }
}
