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

package com.linagora.tmail.quota;

import static java.nio.charset.StandardCharsets.UTF_8;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.apache.james.backends.rabbitmq.RabbitMQExtension.IsolationPolicy.WEAK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.apache.james.backends.rabbitmq.RabbitMQExtension;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.core.quota.QuotaCountLimit;
import org.apache.james.core.quota.QuotaCountUsage;
import org.apache.james.core.quota.QuotaSizeLimit;
import org.apache.james.core.quota.QuotaSizeUsage;
import org.apache.james.events.Event;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.events.MailboxEvents.QuotaUsageUpdatedEvent;
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.Quota;
import org.apache.james.mailbox.model.QuotaRoot;
import org.apache.james.mailbox.store.StoreSubscriptionManager;
import org.apache.james.util.concurrency.ConcurrentTestRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxRepositoryImpl;
import com.rabbitmq.client.BuiltinExchangeType;

import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.rabbitmq.BindingSpecification;
import reactor.rabbitmq.ExchangeSpecification;
import reactor.rabbitmq.QueueSpecification;
import scala.jdk.javaapi.OptionConverters;

class MailUsageListenerTest {
    record Published(String routingKey, String contentType, Integer deliveryMode, String body) {
    }

    private static final Domain DOMAIN = Domain.of("linagora.com");
    private static final Username BOB = Username.of("bob@linagora.com");
    private static final QuotaRoot BOB_ROOT = QuotaRoot.quotaRoot("#private&bob@linagora.com", Optional.of(DOMAIN));
    private static final QuotaRoot MARKETING_ROOT = QuotaRoot.quotaRoot("#TeamMailbox&marketing@linagora.com", Optional.of(DOMAIN));
    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final MessageManager.AppendCommand MESSAGE = MessageManager.AppendCommand.builder()
        .build("Subject: Hello\r\n\r\nbody\r\n");
    private static final Duration WINDOW = Duration.ofMillis(500);

    @RegisterExtension
    static RabbitMQExtension rabbitMQExtension = RabbitMQExtension.singletonRabbitMQ()
        .isolationPolicy(WEAK);

    private String exchange;
    private InMemoryIntegrationResources resources;
    private MailUsageListener testee;
    private ConcurrentLinkedQueue<Published> published;
    private Disposable consumer;

    @BeforeEach
    void setUp() {
        exchange = "quota-" + UUID.randomUUID();
        resources = InMemoryIntegrationResources.defaultResources();
        testee = listener(WINDOW, false);

        String queue = "quota-" + UUID.randomUUID();
        rabbitMQExtension.getSender().declareExchange(ExchangeSpecification.exchange(exchange)
            .type(BuiltinExchangeType.TOPIC.getType())
            .durable(true)).block();
        rabbitMQExtension.getSender().declareQueue(QueueSpecification.queue(queue).autoDelete(true)).block();
        rabbitMQExtension.getSender().bind(BindingSpecification.binding(exchange, "#", queue)).block();
        published = new ConcurrentLinkedQueue<>();
        consumer = rabbitMQExtension.getReceiverProvider().createReceiver()
            .consumeAutoAck(queue)
            .subscribe(delivery -> published.add(new Published(
                delivery.getEnvelope().getRoutingKey(),
                delivery.getProperties().getContentType(),
                delivery.getProperties().getDeliveryMode(),
                new String(delivery.getBody(), UTF_8))));
    }

    @AfterEach
    void tearDown() {
        testee.stop();
        consumer.dispose();
    }

    @Test
    void usageOfAUserMailboxShouldBeReportedByItsInternalEmail() {
        handle(quotaEvent(BOB_ROOT, 1234));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
        Published report = published.peek();
        assertThat(report).isEqualTo(new Published("storage.usage.reported", "application/json", 2, report.body()));
        assertThatJson(report.body()).isEqualTo("""
            {
              "app": "mail",
              "account": { "internalEmail": "bob@linagora.com" },
              "usedBytes": 1234,
              "measuredAt": "2026-12-10T12:00:00Z"
            }""");
    }

    @Test
    void usageOfATeamMailboxShouldBeReportedByItsAddressAndDomain() {
        handle(quotaEvent(MARKETING_ROOT, 42));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
        assertThatJson(published.peek().body()).node("account").isEqualTo("""
            { "teamMailbox": { "address": "marketing@linagora.com", "domain": "linagora.com" } }""");
    }

    @Test
    void changesWithinAWindowShouldBeReportedOnceWithTheFreshestUsage() {
        handle(quotaEvent(BOB_ROOT, 10, NOW));
        handle(quotaEvent(BOB_ROOT, 30, NOW.plusSeconds(2)));
        handle(quotaEvent(BOB_ROOT, 20, NOW.plusSeconds(1)));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
        await().pollDelay(WINDOW.multipliedBy(2)).untilAsserted(() -> assertThat(published).hasSize(1));
        assertThatJson(published.peek().body()).isObject()
            .containsEntry("usedBytes", 30)
            .containsEntry("measuredAt", "2026-12-10T12:00:02Z");
    }

    @Test
    void stoppingShouldReportTheOpenWindowsAtOnce() {
        testee.stop();
        testee = listener(Duration.ofMinutes(10), false);
        handle(quotaEvent(BOB_ROOT, 10));
        handle(quotaEvent(BOB_ROOT, 20, NOW.plusSeconds(1)));
        handle(quotaEvent(MARKETING_ROOT, 0));

        testee.stop();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(2));
        assertThat(published).extracting(Published::body)
            .anySatisfy(body -> assertThat(body).contains("bob@linagora.com", "\"usedBytes\":20,"))
            .anySatisfy(body -> assertThat(body).contains("marketing@linagora.com", "\"usedBytes\":0,"));
    }

    @Test
    void anEventReceivedOnceStoppedShouldBeReportedAtOnce() {
        testee.stop();
        testee = listener(Duration.ofMinutes(10), false);
        testee.stop();

        handle(quotaEvent(BOB_ROOT, 10));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
        assertThatJson(published.peek().body()).isObject()
            .containsEntry("usedBytes", 10);
    }

    @Test
    void aZeroWindowShouldReportTheChanges() {
        testee.stop();
        testee = listener(Duration.ZERO, false);

        handle(quotaEvent(BOB_ROOT, 10));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
    }

    @Test
    void publishConfirmsShouldBeSupported() {
        testee.stop();
        testee = listener(WINDOW, true);

        handle(quotaEvent(BOB_ROOT, 10));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
    }

    @Test
    void aFailedReportShouldNotPreventTheNextOnes() {
        handle(new QuotaUsageUpdatedEvent(Event.EventId.random(), BOB, MARKETING_ROOT, null, null, NOW));
        await().pollDelay(WINDOW.multipliedBy(2)).until(() -> true);

        handle(quotaEvent(BOB_ROOT, 10));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
    }

    @Test
    void concurrentChangesOfManyMailboxesShouldAllBeReported() throws Exception {
        testee.stop();
        testee = listener(Duration.ofMillis(5), false);
        int mailboxes = 300;

        ConcurrentTestRunner.builder()
            .operation((thread, step) -> Mono.from(testee.reactiveEvent(quotaEvent(
                    QuotaRoot.quotaRoot("#private&user" + step + "@linagora.com", Optional.of(DOMAIN)),
                    thread, NOW.plusSeconds(thread))))
                .block())
            .threadCount(10)
            .operationCount(mailboxes)
            .runSuccessfullyWithin(Duration.ofMinutes(1));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(published.stream()
                .map(Published::body)
                .filter(body -> body.contains("\"usedBytes\":9,"))
                .distinct())
            .hasSize(mailboxes));
    }

    @Test
    void aChangeAfterTheWindowShouldBeReportedAgain() {
        handle(quotaEvent(BOB_ROOT));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));

        handle(quotaEvent(BOB_ROOT));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(2));
    }

    @Test
    void mailboxesShouldBeReportedSeparately() {
        handle(quotaEvent(BOB_ROOT));
        handle(quotaEvent(MARKETING_ROOT));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(2));
    }

    @Test
    void deletingAFolderShouldReportTheRemainingUsage() throws Exception {
        InMemoryMailboxManager mailboxManager = resources.getMailboxManager();
        MailboxSession session = mailboxManager.createSystemSession(BOB);
        MailboxPath archive = MailboxPath.forUser(BOB, "Archive");
        append(MailboxPath.inbox(BOB), session);
        long inboxUsage = Mono.from(resources.getCurrentQuotaManager().getCurrentStorage(BOB_ROOT)).block().asLong();
        append(archive, session);
        mailboxManager.getEventBus().register(testee);

        mailboxManager.deleteMailbox(archive, session);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
        assertThat(inboxUsage).isPositive();
        assertThatJson(published.peek().body()).node("usedBytes").isEqualTo(inboxUsage);
    }

    @Test
    void deletingATeamMailboxShouldReportItWithNoUsage() throws Exception {
        InMemoryMailboxManager mailboxManager = resources.getMailboxManager();
        TeamMailbox marketing = OptionConverters.toJava(TeamMailbox.fromJava(DOMAIN, "marketing")).orElseThrow();
        TeamMailboxRepositoryImpl teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager,
            new StoreSubscriptionManager(mailboxManager.getMapperFactory(), mailboxManager.getMapperFactory(), mailboxManager.getEventBus()),
            mailboxManager.getMapperFactory(),
            Set.of());
        Mono.from(teamMailboxRepository.createTeamMailbox(marketing)).block();
        MailboxSession session = mailboxManager.createSystemSession(marketing.owner());
        mailboxManager.getMailbox(marketing.inboxPath(), session).appendMessage(MESSAGE, session);
        mailboxManager.getMailbox(marketing.sentPath(), session).appendMessage(MESSAGE, session);
        mailboxManager.getEventBus().register(testee);

        Mono.from(teamMailboxRepository.deleteTeamMailbox(marketing)).block();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(1));
        // The in-memory resources do not support TMailQuotaRootResolver: the address is the one of the mailbox owner
        assertThatJson(published.peek().body()).node("account.teamMailbox").isPresent();
        assertThatJson(published.peek().body()).node("usedBytes").isEqualTo(0);
    }

    @Test
    void otherQuotaRootsShouldNotBeReported() {
        handle(quotaEvent(QuotaRoot.quotaRoot("#other&bob@linagora.com", Optional.of(DOMAIN))));

        assertNothingPublished();
    }

    @Test
    void usersWithoutDomainShouldNotBeReported() {
        handle(quotaEvent(QuotaRoot.quotaRoot("#private&bob", Optional.empty())));

        assertNothingPublished();
    }

    private MailUsageListener listener(Duration window, boolean publishConfirms) {
        MailUsageConfiguration configuration = new MailUsageConfiguration(exchange, window, publishConfirms);
        return new MailUsageListener(new MailUsageReporter(rabbitMQExtension.getSender(), resources.getCurrentQuotaManager(), CLOCK, configuration), configuration);
    }

    private void append(MailboxPath path, MailboxSession session) throws Exception {
        resources.getMailboxManager().createMailbox(path, session);
        resources.getMailboxManager().getMailbox(path, session).appendMessage(MESSAGE, session);
    }

    private void assertNothingPublished() {
        await().pollDelay(WINDOW.multipliedBy(2)).untilAsserted(() -> assertThat(published).isEmpty());
    }

    private void handle(Event event) {
        assertThat(testee.isHandling(event)).isTrue();
        Mono.from(testee.reactiveEvent(event)).block();
    }

    private static QuotaUsageUpdatedEvent quotaEvent(QuotaRoot quotaRoot) {
        return quotaEvent(quotaRoot, 1);
    }

    private static QuotaUsageUpdatedEvent quotaEvent(QuotaRoot quotaRoot, long usedBytes) {
        return quotaEvent(quotaRoot, usedBytes, NOW);
    }

    private static QuotaUsageUpdatedEvent quotaEvent(QuotaRoot quotaRoot, long usedBytes, Instant instant) {
        return new QuotaUsageUpdatedEvent(Event.EventId.random(), BOB, quotaRoot,
            Quota.<QuotaCountLimit, QuotaCountUsage>builder()
                .used(QuotaCountUsage.count(1))
                .computedLimit(QuotaCountLimit.unlimited())
                .build(),
            Quota.<QuotaSizeLimit, QuotaSizeUsage>builder()
                .used(QuotaSizeUsage.size(usedBytes))
                .computedLimit(QuotaSizeLimit.unlimited())
                .build(),
            instant);
    }
}
