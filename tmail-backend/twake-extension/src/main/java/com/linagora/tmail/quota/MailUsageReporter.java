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

import static com.linagora.tmail.saas.rabbitmq.TWPConstants.TWP_INJECTION_KEY;
import static com.rabbitmq.client.MessageProperties.PERSISTENT_TEXT_PLAIN;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import org.apache.james.core.Domain;
import org.apache.james.mailbox.events.MailboxEvents.QuotaUsageUpdatedEvent;
import org.apache.james.mailbox.model.MailboxConstants;
import org.apache.james.mailbox.model.QuotaRoot;
import org.apache.james.mailbox.quota.CurrentQuotaManager;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.linagora.tmail.team.TeamMailboxNameSpace;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.BuiltinExchangeType;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.rabbitmq.ExchangeSpecification;
import reactor.rabbitmq.OutboundMessage;
import reactor.rabbitmq.Sender;

/**
 * Sends the size usage of a user or team mailbox to Twake Quota, as {@code storage.usage.reported} on a topic
 * exchange of the Twake Workplace RabbitMQ.
 */
public class MailUsageReporter {
    sealed interface Account {
        static Optional<Account> from(QuotaRoot quotaRoot) {
            int separator = quotaRoot.getValue().indexOf('&');
            if (separator < 0) {
                return Optional.empty();
            }
            String namespace = quotaRoot.getValue().substring(0, separator);
            String name = quotaRoot.getValue().substring(separator + 1);
            if (namespace.equals(MailboxConstants.USER_NAMESPACE)) {
                return quotaRoot.getDomain().map(domain -> new User(name));
            }
            if (namespace.equals(TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE())) {
                return quotaRoot.getDomain().map(domain -> new TeamMailbox(name, domain));
            }
            return Optional.empty();
        }
    }

    record User(String internalEmail) implements Account {
    }

    record TeamMailbox(String address, Domain domain) implements Account {
    }

    record Report(Account account, long usedBytes, Instant measuredAt) {
    }

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String ROUTING_KEY = "storage.usage.reported";
    private static final String CONTENT_TYPE = "application/json";
    private static final String APP = "mail";
    private static final Duration PUBLICATION_TIMEOUT = Duration.ofSeconds(30);
    // Without publish confirms, publishing on an exchange deleted since then fails silently
    private static final Duration EXCHANGE_DECLARATION_TTL = Duration.ofMinutes(5);

    private final Sender sender;
    private final CurrentQuotaManager currentQuotaManager;
    private final Clock clock;
    private final MailUsageConfiguration configuration;
    private final Mono<AMQP.Exchange.DeclareOk> exchangeDeclaration;

    @Inject
    public MailUsageReporter(@Named(TWP_INJECTION_KEY) Sender sender, CurrentQuotaManager currentQuotaManager, Clock clock,
                             MailUsageConfiguration configuration) {
        this.sender = sender;
        this.currentQuotaManager = currentQuotaManager;
        this.clock = clock;
        this.configuration = configuration;
        this.exchangeDeclaration = sender.declareExchange(ExchangeSpecification.exchange(configuration.exchange())
                .type(BuiltinExchangeType.TOPIC.getType())
                .durable(true))
            .cache(declareOk -> EXCHANGE_DECLARATION_TTL, error -> Duration.ZERO, () -> Duration.ZERO);
    }

    /** Fails when RabbitMQ cannot be reached. */
    public Mono<Void> declareExchange() {
        return exchangeDeclaration
            .timeout(PUBLICATION_TIMEOUT, Mono.error(() -> new RuntimeException("The mail usage exchange was not declared within " + PUBLICATION_TIMEOUT)))
            .then();
    }

    public static boolean isReported(QuotaRoot quotaRoot) {
        return Account.from(quotaRoot).isPresent();
    }

    /** Reports the usage carried by the event. */
    public Mono<Void> report(QuotaUsageUpdatedEvent event) {
        return Mono.justOrEmpty(Account.from(event.getQuotaRoot()))
            .map(account -> new Report(account, event.getSizeQuota().getUsed().asLong(), event.getInstant()))
            .flatMap(this::publish);
    }

    /** Reports the stored usage, when no event carries it. */
    public Mono<Void> report(QuotaRoot quotaRoot) {
        return Mono.justOrEmpty(Account.from(quotaRoot))
            .flatMap(account -> {
                // Before the read: a change happening meanwhile must look fresher than this usage
                Instant measuredAt = clock.instant();
                return Mono.from(currentQuotaManager.getCurrentStorage(quotaRoot))
                    .map(usage -> new Report(account, usage.asLong(), measuredAt));
            })
            .flatMap(this::publish);
    }

    private Mono<Void> publish(Report report) {
        return exchangeDeclaration
            .then(Mono.defer(() -> send(Mono.fromCallable(() -> toMessage(report)))))
            .timeout(PUBLICATION_TIMEOUT, Mono.error(() -> new RuntimeException("The mail usage report was not sent to RabbitMQ within "
                + PUBLICATION_TIMEOUT)))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<Void> send(Mono<OutboundMessage> message) {
        if (configuration.publishConfirms()) {
            return sender.sendWithPublishConfirms(message)
                .handle((result, sink) -> {
                    if (!result.isAck()) {
                        sink.error(new RuntimeException("The mail usage report was not acked by RabbitMQ"));
                    }
                })
                .then();
        }
        return sender.send(message);
    }

    private OutboundMessage toMessage(Report report) throws JsonProcessingException {
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
            .messageId(UUID.randomUUID().toString())
            .contentType(CONTENT_TYPE)
            .deliveryMode(PERSISTENT_TEXT_PLAIN.getDeliveryMode())
            .build();
        return new OutboundMessage(configuration.exchange(), ROUTING_KEY, properties,
            OBJECT_MAPPER.writeValueAsBytes(toJson(report)));
    }

    private ObjectNode toJson(Report report) {
        ObjectNode json = OBJECT_MAPPER.createObjectNode().put("app", APP);
        ObjectNode account = json.putObject("account");
        switch (report.account()) {
            case User user -> account.put("internalEmail", user.internalEmail());
            case TeamMailbox teamMailbox -> account.putObject("teamMailbox")
                .put("address", teamMailbox.address())
                .put("domain", teamMailbox.domain().asString());
        }
        return json
            .put("usedBytes", report.usedBytes())
            .put("measuredAt", report.measuredAt().toString());
    }
}
