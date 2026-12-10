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

import static io.restassured.RestAssured.given;
import static java.nio.charset.StandardCharsets.UTF_8;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.apache.james.backends.rabbitmq.RabbitMQExtension.IsolationPolicy.WEAK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.is;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.apache.james.backends.rabbitmq.RabbitMQExtension;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.dnsservice.api.InMemoryDNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.json.DTOConverter;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.store.StoreSubscriptionManager;
import org.apache.james.task.Hostname;
import org.apache.james.task.MemoryTaskManager;
import org.apache.james.task.Task;
import org.apache.james.user.memory.MemoryUsersRepository;
import org.apache.james.webadmin.WebAdminServer;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.routes.TasksRoutes;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxRepositoryImpl;
import com.rabbitmq.client.BuiltinExchangeType;

import io.restassured.RestAssured;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.rabbitmq.BindingSpecification;
import reactor.rabbitmq.ExchangeSpecification;
import reactor.rabbitmq.QueueSpecification;
import scala.jdk.javaapi.OptionConverters;

class MailUsageReportTaskTest {
    private static final Domain DOMAIN = Domain.of("linagora.com");
    private static final Username BOB = Username.of("bob@linagora.com");
    private static final Username ALICE = Username.of("alice@linagora.com");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC);
    private static final String MESSAGE = """
        Subject: Hello\r
        \r
        body\r
        """;

    @RegisterExtension
    static RabbitMQExtension rabbitMQExtension = RabbitMQExtension.singletonRabbitMQ()
        .isolationPolicy(WEAK);

    private ConcurrentLinkedQueue<String> published;
    private Disposable consumer;
    private MailUsageScan scan;
    private MailUsageReportTask testee;
    private long bobUsage;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryIntegrationResources resources = InMemoryIntegrationResources.defaultResources();
        InMemoryMailboxManager mailboxManager = resources.getMailboxManager();

        MemoryDomainList domainList = new MemoryDomainList(new InMemoryDNSService());
        domainList.configure(DomainListConfiguration.DEFAULT);
        domainList.addDomain(DOMAIN);
        MemoryUsersRepository usersRepository = MemoryUsersRepository.withVirtualHosting(domainList);
        usersRepository.addUser(BOB, "secret");
        usersRepository.addUser(ALICE, "secret");

        MailboxSession bobSession = mailboxManager.createSystemSession(BOB);
        mailboxManager.createMailbox(MailboxPath.inbox(BOB), bobSession);
        mailboxManager.getMailbox(MailboxPath.inbox(BOB), bobSession)
            .appendMessage(MessageManager.AppendCommand.builder().build(MESSAGE), bobSession);
        bobUsage = Mono.from(resources.getCurrentQuotaManager().getCurrentStorage(resources.getDefaultUserQuotaRootResolver().forUser(BOB)))
            .block()
            .asLong();

        TeamMailboxRepositoryImpl teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager,
            new StoreSubscriptionManager(mailboxManager.getMapperFactory(), mailboxManager.getMapperFactory(), mailboxManager.getEventBus()),
            mailboxManager.getMapperFactory(),
            Set.of());
        Mono.from(teamMailboxRepository.createTeamMailbox(OptionConverters.toJava(TeamMailbox.fromJava(DOMAIN, "marketing")).orElseThrow()))
            .block();

        String exchange = "quota-" + UUID.randomUUID();
        MailUsageReporter reporter = new MailUsageReporter(rabbitMQExtension.getSender(), resources.getCurrentQuotaManager(), CLOCK,
            new MailUsageConfiguration(exchange, Duration.ZERO, false));
        scan = new MailUsageScan(usersRepository, resources.getDefaultUserQuotaRootResolver(), teamMailboxRepository, reporter);
        testee = new MailUsageReportTask(scan);

        String queue = "quota-" + UUID.randomUUID();
        rabbitMQExtension.getSender().declareExchange(ExchangeSpecification.exchange(exchange)
            .type(BuiltinExchangeType.TOPIC.getType())
            .durable(true)).block();
        rabbitMQExtension.getSender().declareQueue(QueueSpecification.queue(queue).autoDelete(true)).block();
        rabbitMQExtension.getSender().bind(BindingSpecification.binding(exchange, "#", queue)).block();
        published = new ConcurrentLinkedQueue<>();
        consumer = rabbitMQExtension.getReceiverProvider().createReceiver()
            .consumeAutoAck(queue)
            .subscribe(delivery -> published.add(new String(delivery.getBody(), UTF_8)));
    }

    @AfterEach
    void tearDown() {
        consumer.dispose();
    }

    @Test
    void shouldReportEveryUserAndTeamMailbox() {
        assertThat(testee.run()).isEqualTo(Task.Result.COMPLETED);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(published).hasSize(3));
        List<String> reports = List.copyOf(published);
        assertThat(reports).anySatisfy(report -> assertThatJson(report).isEqualTo("""
            {
              "app": "mail",
              "account": { "internalEmail": "bob@linagora.com" },
              "usedBytes": %d,
              "measuredAt": "2026-12-10T12:00:00Z"
            }""".formatted(bobUsage)));
        assertThat(reports).anySatisfy(report -> assertThatJson(report).isObject()
            .containsEntry("usedBytes", 0)
            .node("account").isEqualTo("""
                { "internalEmail": "alice@linagora.com" }"""));
        assertThat(reports).anySatisfy(report -> assertThatJson(report).node("account").isEqualTo("""
            { "teamMailbox": { "address": "marketing@linagora.com", "domain": "linagora.com" } }"""));
    }

    @Test
    void detailsShouldCountTheReportedMailboxes() {
        testee.run();

        assertThat(testee.details())
            .hasValueSatisfying(details -> assertThat(details)
                .isInstanceOfSatisfying(MailUsageReportTask.Details.class, reportDetails -> {
                    assertThat(reportDetails.reportedMailboxes()).isEqualTo(3);
                    assertThat(reportDetails.failedMailboxes()).isZero();
                }));
    }

    @Nested
    class Routes {
        private WebAdminServer webAdminServer;
        private MemoryTaskManager taskManager;

        @BeforeEach
        void setUp() {
            taskManager = new MemoryTaskManager(new Hostname("foo"));
            JsonTransformer jsonTransformer = new JsonTransformer();
            webAdminServer = WebAdminUtils.createWebAdminServer(
                    new MailUsageRoutes(scan, taskManager, jsonTransformer),
                    new TasksRoutes(taskManager, jsonTransformer, DTOConverter.of(MailUsageReportTask.DetailsDTO.SERIALIZATION_MODULE)))
                .start();
            RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(webAdminServer).build();
        }

        @AfterEach
        void tearDown() {
            webAdminServer.destroy();
            taskManager.stop();
        }

        @Test
        void reportShouldRunAsATask() {
            String taskId = given()
                .queryParam("action", "report")
            .when()
                .post(MailUsageRoutes.BASE_PATH)
            .then()
                .statusCode(201)
                .extract()
                .jsonPath()
                .get("taskId");

            given()
                .basePath(TasksRoutes.BASE)
            .when()
                .get(taskId + "/await")
            .then()
                .statusCode(200)
                .body("status", is("completed"))
                .body("type", is("mail-usage-report"))
                .body("additionalInformation.reportedMailboxes", is(3))
                .body("additionalInformation.failedMailboxes", is(0));
        }

        @Test
        void unknownActionShouldBeRejected() {
            given()
                .queryParam("action", "unknown")
            .when()
                .post(MailUsageRoutes.BASE_PATH)
            .then()
                .statusCode(400);
        }

        @Test
        void missingActionShouldBeRejected() {
            given()
            .when()
                .post(MailUsageRoutes.BASE_PATH)
            .then()
                .statusCode(400);
        }
    }
}
