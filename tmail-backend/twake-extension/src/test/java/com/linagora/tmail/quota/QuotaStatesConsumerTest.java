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
import static org.apache.james.backends.rabbitmq.RabbitMQExtension.IsolationPolicy.WEAK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;

import org.apache.james.backends.rabbitmq.RabbitMQExtension;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.dnsservice.api.InMemoryDNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.events.RetryBackoffConfiguration;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.exception.OverQuotaException;
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.MailboxAnnotation;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.QuotaRoot;
import org.apache.james.mailbox.quota.QuotaManager;
import org.apache.james.mailbox.store.StoreSubscriptionManager;
import org.apache.james.mailbox.store.quota.QuotaChecker;
import org.apache.james.user.memory.MemoryUsersRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.common.collect.ImmutableSet;
import com.linagora.tmail.rabbitmq.ManagedRabbitMQConsumer;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxRepositoryImpl;

import reactor.core.publisher.Mono;
import reactor.rabbitmq.OutboundMessage;
import scala.jdk.javaapi.OptionConverters;

class QuotaStatesConsumerTest {
    private static final Domain DOMAIN = Domain.of("linagora.com");
    private static final Domain OTHER_DOMAIN = Domain.of("other.com");
    private static final Username BOB = Username.of("bob@linagora.com");
    private static final Username ALICE = Username.of("alice@linagora.com");
    private static final Username CAROL = Username.of("carol@other.com");
    private static final Username DAVE = Username.of("dave@linagora.com");
    private static final TeamMailbox MARKETING = OptionConverters.toJava(TeamMailbox.fromJava(DOMAIN, "marketing")).orElseThrow();

    @RegisterExtension
    static RabbitMQExtension rabbitMQExtension = RabbitMQExtension.singletonRabbitMQ()
        .isolationPolicy(WEAK);

    private InMemoryMailboxManager mailboxManager;
    private InMemoryIntegrationResources resources;
    private QuotaManager quotaManager;
    private QuotaStates states;
    private QuotaStatesConsumer testee;

    @BeforeEach
    void setUp() throws Exception {
        resources = InMemoryIntegrationResources.defaultResources();
        mailboxManager = resources.getMailboxManager();

        MemoryDomainList domainList = new MemoryDomainList(new InMemoryDNSService());
        domainList.configure(DomainListConfiguration.DEFAULT);
        domainList.addDomain(DOMAIN);
        domainList.addDomain(OTHER_DOMAIN);
        MemoryUsersRepository usersRepository = MemoryUsersRepository.withVirtualHosting(domainList);
        for (Username user : ImmutableSet.of(BOB, ALICE, CAROL, DAVE)) {
            usersRepository.addUser(user, "secret");
        }
        for (Username user : ImmutableSet.of(BOB, ALICE, CAROL)) {
            mailboxManager.createMailbox(MailboxPath.inbox(user), mailboxManager.createSystemSession(user));
        }

        TeamMailboxRepositoryImpl teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager,
            new StoreSubscriptionManager(mailboxManager.getMapperFactory(), mailboxManager.getMapperFactory(), mailboxManager.getEventBus()),
            mailboxManager.getMapperFactory(),
            Set.of());
        Mono.from(teamMailboxRepository.createTeamMailbox(MARKETING)).block();

        states = new QuotaStates(mailboxManager.getSessionProvider(), mailboxManager.getMapperFactory());
        quotaManager = new QuotaStatesQuotaManager(resources.getQuotaManager(), states);
        testee = new QuotaStatesConsumer(states, usersRepository, teamMailboxRepository, RetryBackoffConfiguration.FAST);
    }

    @Test
    void anExceededPoolShouldRefuseEveryMailboxOfItsDomain() throws Exception {
        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "exceeded", 1));

        assertThat(isRefused(userRoot(BOB))).isTrue();
        assertThat(isRefused(userRoot(ALICE))).isTrue();
        assertThat(isRefused(MARKETING.quotaRoot())).isTrue();
        assertThat(isRefused(userRoot(CAROL))).isFalse();
    }

    @Test
    void anExceededMemberShouldRefuseOnlyItsMailbox() throws Exception {
        handle(QuotaStatesConsumer.MEMBER_CHANGED, member(BOB, "exceeded", 1));

        assertThat(isRefused(userRoot(BOB))).isTrue();
        assertThat(isRefused(userRoot(ALICE))).isFalse();
        assertThat(isRefused(MARKETING.quotaRoot())).isFalse();
    }

    @Test
    void levelsBelowExceededShouldNotRefuse() throws Exception {
        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "critical", 1));

        assertThat(isRefused(userRoot(BOB))).isFalse();
    }

    @Test
    void aStateBackUnderTheLimitShouldLiftTheRefusal() throws Exception {
        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "exceeded", 1));
        handle(QuotaStatesConsumer.MEMBER_CHANGED, member(BOB, "exceeded", 1));

        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "ok", 2));
        handle(QuotaStatesConsumer.MEMBER_CHANGED, member(BOB, "ok", 2));

        assertThat(isRefused(userRoot(BOB))).isFalse();
        assertThat(isRefused(MARKETING.quotaRoot())).isFalse();
    }

    @Test
    void anOlderStateShouldBeDropped() throws Exception {
        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "exceeded", 2));

        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "ok", 1));

        assertThat(isRefused(userRoot(BOB))).isTrue();
    }

    @Test
    void aRedeliveredStateShouldChangeNothing() throws Exception {
        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "exceeded", 2));

        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "ok", 2));

        assertThat(isRefused(userRoot(BOB))).isTrue();
    }

    @Test
    void aRefusedMailboxShouldRejectAppends() {
        handle(QuotaStatesConsumer.MEMBER_CHANGED, member(BOB, "exceeded", 1));

        assertThatThrownBy(() -> new QuotaChecker(quotaManager.getQuotas(userRoot(BOB)), userRoot(BOB)).tryAddition(1, 100))
            .isInstanceOf(OverQuotaException.class);
    }

    @Test
    void reactiveQuotasShouldBeRefusedToo() {
        handle(QuotaStatesConsumer.MEMBER_CHANGED, member(BOB, "exceeded", 1));

        assertThat(Mono.from(quotaManager.getQuotasReactive(userRoot(BOB))).block().getStorageQuota().isOverQuotaWithAdditionalValue(1))
            .isTrue();
    }

    @Test
    void aMemberWithoutInboxShouldBeSkipped() throws Exception {
        handle(QuotaStatesConsumer.MEMBER_CHANGED, member(DAVE, "exceeded", 1));
        handle(QuotaStatesConsumer.POOL_CHANGED, pool(DOMAIN, "exceeded", 1));

        assertThat(isRefused(userRoot(BOB))).isTrue();
    }

    @Test
    void theStateShouldBeReadableAsAnAnnotation() throws Exception {
        handle(QuotaStatesConsumer.MEMBER_CHANGED, member(BOB, "exceeded", 7));

        MailboxSession session = mailboxManager.createSystemSession(BOB);
        assertThat(mailboxManager.getAllAnnotations(MailboxPath.inbox(BOB), session))
            .containsExactly(MailboxAnnotation.newInstance(QuotaStates.MEMBER, "{\"level\":\"exceeded\",\"version\":7}"));
    }

    @Test
    void malformedStatesShouldBeDropped() throws Exception {
        handle(QuotaStatesConsumer.POOL_CHANGED, """
            {"type": "com.twake.quota.pool.changed.v1", "data": {"pool": {"domain": "linagora.com"}, "level": "unknown", "version": 1}}""");
        handle(QuotaStatesConsumer.MEMBER_CHANGED, """
            {"type": "com.twake.quota.member.changed.v1", "data": {"member": {}, "level": "exceeded", "version": 1}}""");
        handle(QuotaStatesConsumer.POOL_CHANGED, """
            {"type": "com.twake.quota.pool.changed.v1", "data": {"pool": {"domain": "linagora.com"}, "level": "exceeded"}}""");

        assertThat(isRefused(userRoot(BOB))).isFalse();
    }

    @Test
    void aBodyThatIsNotJsonShouldFail() {
        assertThatThrownBy(() -> testee.handle(QuotaStatesConsumer.POOL_CHANGED, "not json".getBytes(UTF_8)).block())
            .isNotNull();
    }

    @Test
    void consumerShouldApplyStatesPublishedOnTheQuotaExchange() throws Exception {
        String suffix = UUID.randomUUID().toString();
        QuotaStatesConfiguration configuration = new QuotaStatesConfiguration("quota-" + suffix, "quota-states-" + suffix,
            "quota-states-dead-letter-" + suffix);
        ManagedRabbitMQConsumer rabbitMQConsumer = QuotaStatesConsumer.create(rabbitMQExtension.getSender(), rabbitMQExtension.getReceiverProvider(),
            rabbitMQExtension.getRabbitMQ().getConfiguration(), configuration, testee);
        rabbitMQConsumer.init();
        try {
            rabbitMQExtension.getSender().send(Mono.just(new OutboundMessage(configuration.exchange(), QuotaStatesConsumer.POOL_CHANGED,
                pool(DOMAIN, "exceeded", 1).getBytes(UTF_8)))).block();

            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(isRefused(userRoot(BOB))).isTrue());
        } finally {
            rabbitMQConsumer.close();
        }
    }

    private void handle(String routingKey, String body) {
        testee.handle(routingKey, body.getBytes(UTF_8)).block();
    }

    private boolean isRefused(QuotaRoot quotaRoot) throws Exception {
        return quotaManager.getQuotas(quotaRoot).getStorageQuota().isOverQuotaWithAdditionalValue(1);
    }

    private QuotaRoot userRoot(Username user) {
        return resources.getDefaultUserQuotaRootResolver().forUser(user);
    }

    private static String pool(Domain domain, String level, long version) {
        return """
            {
              "specversion": "1.0",
              "type": "com.twake.quota.pool.changed.v1",
              "source": "twake://quota",
              "id": "%s",
              "twakeorg": "acme123",
              "datacontenttype": "application/json",
              "data": {
                "pool": { "organizationId": "acme123", "domain": "%s" },
                "limitBytes": 1000,
                "usedBytes": 1000,
                "level": "%s",
                "version": %d
              }
            }""".formatted(UUID.randomUUID(), domain.asString(), level, version);
    }

    private static String member(Username member, String level, long version) {
        return """
            {
              "specversion": "1.0",
              "type": "com.twake.quota.member.changed.v1",
              "source": "twake://quota",
              "id": "%s",
              "twakeorg": "acme123",
              "datacontenttype": "application/json",
              "data": {
                "member": { "organizationId": "acme123", "internalEmail": "%s" },
                "limitBytes": 1000,
                "usedBytes": 1000,
                "level": "%s",
                "version": %d
              }
            }""".formatted(UUID.randomUUID(), member.asString(), level, version);
    }
}
