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
 *******************************************************************/

package com.linagora.tmail.rag.listener;

import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import com.linagora.tmail.rag.configuration.RagConfig;
import jakarta.mail.Flags;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.events.EventBus;
import org.apache.james.events.InVMEventBus;
import org.apache.james.events.MemoryEventDeadLetters;
import org.apache.james.events.RetryBackoffConfiguration;
import org.apache.james.events.delivery.InVmEventDelivery;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.SessionProvider;
import org.apache.james.mailbox.events.MailboxEvents;
import org.apache.james.mailbox.inmemory.InMemoryId;
import org.apache.james.mailbox.model.Mailbox;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.TestMessageId;
import org.apache.james.mailbox.store.MailboxSessionMapperFactory;
import org.apache.james.mailbox.store.mail.MailboxMapper;
import org.apache.james.mailbox.store.mail.MessageIdMapper;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.common.collect.ImmutableMap;
import com.linagora.tmail.extension.WireMockAiServerExtension;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepositoryJavaUtils;
import com.linagora.tmail.james.jmap.settings.MemoryJmapSettingsRepository;
import com.linagora.tmail.rag.httpclient.OpenRagClient;
import com.linagora.tmail.rag.utils.Partition;
import com.linagora.tmail.rag.utils.Workspace;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public class RagDeletionListenerTest {

    @RegisterExtension
    static WireMockAiServerExtension wireMockRagServerExtension = new WireMockAiServerExtension();

    private EventBus eventBus;
    private JmapSettingsRepository jmapSettingsRepository;
    private JmapSettingsRepositoryJavaUtils jmapSettingsRepositoryUtils;
    private MailboxSessionMapperFactory mapperFactory;
    private MailboxMapper mailboxMapper;
    private MessageIdMapper messageIdMapper;
    private SessionProvider sessionProvider;
    private OpenRagClient openRagClient;

    @BeforeEach
    void setUp() {
        RetryBackoffConfiguration backoffConfiguration = RetryBackoffConfiguration.builder()
            .maxRetries(2)
            .firstBackoff(Duration.ofMillis(1))
            .jitterFactor(0.5)
            .build();
        eventBus = new InVMEventBus(new InVmEventDelivery(new RecordingMetricFactory()),
            backoffConfiguration, new MemoryEventDeadLetters());

        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", wireMockRagServerExtension.getBaseUrl().toString());
        configuration.addProperty("openrag.token", "dummy-token");
        configuration.addProperty("openrag.ssl.trust.all.certs", "true");
        configuration.addProperty("openrag.partition.pattern", "{localPart}.twake.{domainName}");
        RagConfig ragConfig = RagConfig.from(configuration);
        openRagClient = new OpenRagClient(ragConfig);
        Partition.Factory partitionFactory = Partition.Factory.fromPattern(ragConfig.getPartitionPattern());

        jmapSettingsRepository = new MemoryJmapSettingsRepository();
        jmapSettingsRepositoryUtils = new JmapSettingsRepositoryJavaUtils(jmapSettingsRepository);

        MailboxSession session = mock(MailboxSession.class);
        sessionProvider = mock(SessionProvider.class);
        mapperFactory = mock(MailboxSessionMapperFactory.class);
        mailboxMapper = mock(MailboxMapper.class);
        messageIdMapper = mock(MessageIdMapper.class);

        when(sessionProvider.createSystemSession(Username.of("admin"))).thenReturn(session);
        when(mapperFactory.getMessageIdMapper(session)).thenReturn(messageIdMapper);
        when(mapperFactory.getMailboxMapper(session)).thenReturn(mailboxMapper);
        when(messageIdMapper.findMailboxesReactive(TestMessageId.of(1))).thenReturn(reactor.core.publisher.Flux.empty());

        RagDeletionListener ragDeletionListener = new RagDeletionListener(jmapSettingsRepository, sessionProvider, mapperFactory, partitionFactory, openRagClient);
        eventBus.register(ragDeletionListener);
    }

    @Test
    void shouldDeleteRagDocumentOnMessageContentDeletionEvent() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username username = Username.of("bob@domain.tld");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.of("ai.rag.enabled", "true"));

        MailboxEvents.MessageContentDeletionEvent messageContentDeletionEvent = new MailboxEvents.MessageContentDeletionEvent(
            Event.EventId.random(),
            username,
            InMemoryId.of(1),
            MailboxACL.EMPTY,
            TestMessageId.of(1),
            123L,
            Instant.now(),
            new Flags(),
            false,
            Optional.of("headerBlobId"),
            Optional.empty(),
            "bodyBlobId",
            Optional.empty());

        eventBus.dispatch(messageContentDeletionEvent, Set.of()).block();

        Awaitility.await()
            .atMost(10, TimeUnit.SECONDS)
            .untilAsserted(() -> verify(1, deleteRequestedFor(urlMatching("/indexer/partition/.*/file/.*"))));
    }

    @Test
    void shouldDeleteRagDocumentOnceWhenBothContentDeletionEventsAreHandled() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username username = Username.of("bob@domain.tld");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.of("ai.rag.enabled", "true"));

        eventBus.dispatch(contentDeletionEvent(username), Set.of()).block();
        eventBus.dispatch(unreferencedContentDeletionEvent(username), Set.of()).block();

        Awaitility.await()
            .atMost(10, TimeUnit.SECONDS)
            .untilAsserted(() -> verify(1, deleteRequestedFor(urlMatching("/indexer/partition/.*/file/.*"))));
        Awaitility.await()
            .during(2, TimeUnit.SECONDS)
            .atMost(3, TimeUnit.SECONDS)
            .untilAsserted(() -> verify(1, deleteRequestedFor(urlMatching("/indexer/partition/.*/file/.*"))));
    }

    @Test
    void shouldNotDeleteRagDocumentWhenAiRagSettingIsDisabled() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username username = Username.of("bob@domain.tld");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.of("ai.rag.enabled", "false"));

        MailboxEvents.MessageContentDeletionEvent messageContentDeletionEvent = new MailboxEvents.MessageContentDeletionEvent(
            Event.EventId.random(),
            username,
            InMemoryId.of(1),
            MailboxACL.EMPTY,
            TestMessageId.of(1),
            123L,
            Instant.now(),
            new Flags(),
            false,
            Optional.of("headerBlobId"),
            Optional.empty(),
            "bodyBlobId",
            Optional.empty());

        eventBus.dispatch(messageContentDeletionEvent, Set.of()).block();

        Awaitility.await()
            .pollDelay(1, TimeUnit.SECONDS)
            .atMost(2, TimeUnit.SECONDS)
            .untilAsserted(() -> verify(0, deleteRequestedFor(urlMatching("/indexer/partition/.*/file/.*"))));
    }

    @Test
    void shouldNotDeleteRagDocumentWhenMessageStillReferencedElsewhereByTheEventUser() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username username = Username.of("bob@domain.tld");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.of("ai.rag.enabled", "true"));
        when(messageIdMapper.findMailboxesReactive(TestMessageId.of(1))).thenReturn(Flux.just(InMemoryId.of(2)));
        Mailbox mailbox = mock(Mailbox.class);
        when(mailboxMapper.findMailboxById(InMemoryId.of(2))).thenReturn(Mono.just(mailbox));
        when(mailbox.getUser()).thenReturn(username);

        MailboxEvents.MessageContentDeletionEvent messageContentDeletionEvent = new MailboxEvents.MessageContentDeletionEvent(
            Event.EventId.random(),
            username,
            InMemoryId.of(1),
            MailboxACL.EMPTY,
            TestMessageId.of(1),
            123L,
            Instant.now(),
            new Flags(),
            false,
            Optional.of("headerBlobId"),
            Optional.empty(),
            "bodyBlobId",
            Optional.empty());

        eventBus.dispatch(messageContentDeletionEvent, Set.of()).block();

        Awaitility.await()
            .pollDelay(1, TimeUnit.SECONDS)
            .atMost(2, TimeUnit.SECONDS)
            .untilAsserted(() -> verify(0, deleteRequestedFor(urlMatching("/indexer/partition/.*/file/.*"))));
    }

    @Test
    void shouldDeleteRagDocumentWhenAnotherUserStillReferencesMessage() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username username = Username.of("bob@domain.tld");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.of("ai.rag.enabled", "true"));
        when(messageIdMapper.findMailboxesReactive(TestMessageId.of(1))).thenReturn(Flux.just(InMemoryId.of(2)));
        Mailbox mailbox = mock(Mailbox.class);
        when(mailboxMapper.findMailboxById(InMemoryId.of(2))).thenReturn(Mono.just(mailbox));

        // Other users references the message should not prevent RAG cleanup for the event user `bob@domain.tld`
        when(mailbox.getUser()).thenReturn(Username.of("alice@domain.tld"));

        MailboxEvents.MessageContentDeletionEvent messageContentDeletionEvent = new MailboxEvents.MessageContentDeletionEvent(
            Event.EventId.random(),
            username,
            InMemoryId.of(1),
            MailboxACL.EMPTY,
            TestMessageId.of(1),
            123L,
            Instant.now(),
            new Flags(),
            false,
            Optional.of("headerBlobId"),
            Optional.empty(),
            "bodyBlobId",
            Optional.empty());

        eventBus.dispatch(messageContentDeletionEvent, Set.of()).block();

        Awaitility.await()
            .atMost(10, TimeUnit.SECONDS)
            .untilAsserted(() -> verify(1, deleteRequestedFor(urlMatching("/indexer/partition/.*/file/.*"))));
    }

    @Test
    void shouldNotDeleteRagDocumentWhenAiRagSettingIsNotSet() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username username = Username.of("bob@domain.tld");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.of());

        MailboxEvents.MessageContentDeletionEvent messageContentDeletionEvent = new MailboxEvents.MessageContentDeletionEvent(
            Event.EventId.random(),
            username,
            InMemoryId.of(1),
            MailboxACL.EMPTY,
            TestMessageId.of(1),
            123L,
            Instant.now(),
            new Flags(),
            false,
            Optional.of("headerBlobId"),
            Optional.empty(),
            "bodyBlobId",
            Optional.empty());

        eventBus.dispatch(messageContentDeletionEvent, Set.of()).block();

        Awaitility.await()
            .pollDelay(1, TimeUnit.SECONDS)
            .atMost(2, TimeUnit.SECONDS)
            .untilAsserted(() -> verify(0, deleteRequestedFor(urlMatching("/indexer/partition/.*/file/.*"))));
    }

    @Test
    void shouldNotDeleteRagDocumentWhenAnotherUserOfTheSameWorkspaceStillReferencesMessage() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username username = Username.of("bob@domain.tld");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.of("ai.rag.enabled", "true"));
        when(messageIdMapper.findMailboxesReactive(TestMessageId.of(1))).thenReturn(Flux.just(InMemoryId.of(2)));
        Mailbox mailbox = mock(Mailbox.class);
        when(mailboxMapper.findMailboxById(InMemoryId.of(2))).thenReturn(Mono.just(mailbox));
        when(mailbox.getUser()).thenReturn(Username.of("alice@domain.tld"));

        Mono.from(workspaceListener().reactiveEvent(contentDeletionEvent(username))).block();

        verify(0, deleteRequestedFor(urlMatching("/indexer/partition/workplace\\.domain\\.tld/file/.*")));
        // Alice does not use Bob's fallback partition: its copy of the document is cleaned
        verify(1, deleteRequestedFor(urlMatching("/indexer/partition/bob\\.twake\\.domain\\.tld/file/.*")));
    }

    @Test
    void shouldDeleteRagDocumentFromBothWorkspaceAndFallbackPartitions() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username username = Username.of("bob@domain.tld");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.of("ai.rag.enabled", "true"));

        Mono.from(workspaceListener().reactiveEvent(contentDeletionEvent(username))).block();

        verify(1, deleteRequestedFor(urlMatching("/indexer/partition/workplace\\.domain\\.tld/file/.*")));
        verify(1, deleteRequestedFor(urlMatching("/indexer/partition/bob\\.twake\\.domain\\.tld/file/.*")));
    }

    @Test
    void shouldPreserveRagDocumentInFallbackPartitionWhenAnotherUserOfThatPartitionStillReferencesMessage() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        Username bob = Username.of("bob@domain.tld");
        Username alice = Username.of("alice@domain.tld");
        jmapSettingsRepositoryUtils.reset(bob, ImmutableMap.of("ai.rag.enabled", "true"));
        when(messageIdMapper.findMailboxesReactive(TestMessageId.of(1))).thenReturn(Flux.just(InMemoryId.of(2)));
        Mailbox mailbox = mock(Mailbox.class);
        when(mailboxMapper.findMailboxById(InMemoryId.of(2))).thenReturn(Mono.just(mailbox));
        when(mailbox.getUser()).thenReturn(alice);

        // Alice's workspace partition is Bob's fallback partition
        Partition.Factory partitionFactory = Partition.Factory.fromWorkspacePattern("{workspace}", "{localPart}.twake.{domainName}",
            username -> Mono.justOrEmpty(Workspace.fromAttributeValue(username.equals(alice) ? "https://bob.twake.domain.tld/" : "https://other.example/")));
        RagDeletionListener listener = new RagDeletionListener(jmapSettingsRepository, sessionProvider, mapperFactory, partitionFactory, openRagClient);

        Mono.from(listener.reactiveEvent(contentDeletionEvent(bob))).block();

        verify(1, deleteRequestedFor(urlMatching("/indexer/partition/other\\.example/file/.*")));
        verify(0, deleteRequestedFor(urlMatching("/indexer/partition/bob\\.twake\\.domain\\.tld/file/.*")));
    }

    private RagDeletionListener workspaceListener() {
        Partition.Factory sharedWorkspacePartitionFactory = Partition.Factory.fromWorkspacePattern("{workspace}", "{localPart}.twake.{domainName}",
            any -> Mono.justOrEmpty(Workspace.fromAttributeValue("https://workplace.domain.tld/")));
        return new RagDeletionListener(jmapSettingsRepository, sessionProvider, mapperFactory, sharedWorkspacePartitionFactory, openRagClient);
    }

    private static MailboxEvents.MessageContentDeletionEvent unreferencedContentDeletionEvent(Username username) {
        return new MailboxEvents.MessageContentDeletionEvent(
            Event.EventId.random(),
            username,
            InMemoryId.of(1),
            MailboxACL.EMPTY,
            TestMessageId.of(1),
            123L,
            Instant.now(),
            new Flags(),
            false,
            Optional.of("headerBlobId"),
            Optional.empty(),
            "bodyBlobId",
            Optional.empty(),
            false);
    }

    private static MailboxEvents.MessageContentDeletionEvent contentDeletionEvent(Username username) {
        return new MailboxEvents.MessageContentDeletionEvent(
            Event.EventId.random(),
            username,
            InMemoryId.of(1),
            MailboxACL.EMPTY,
            TestMessageId.of(1),
            123L,
            Instant.now(),
            new Flags(),
            false,
            Optional.of("headerBlobId"),
            Optional.empty(),
            "bodyBlobId",
            Optional.empty());
    }
}
