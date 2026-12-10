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

import java.time.Duration;

import org.apache.james.backends.rabbitmq.RabbitMQConfiguration;
import org.apache.james.backends.rabbitmq.ReceiverProvider;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.events.RetryBackoffConfiguration;
import org.apache.james.user.api.UsersRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.linagora.tmail.rabbitmq.ManagedRabbitMQConsumer;
import com.linagora.tmail.rabbitmq.QueueDeclaration;
import com.linagora.tmail.team.TeamMailboxRepository;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.rabbitmq.AcknowledgableDelivery;
import reactor.rabbitmq.Sender;

/**
 * Reads the pool and member states Twake Quota publishes, CloudEvents in structured JSON, and stores them with the
 * mailboxes. A state older than the stored one changes nothing, so a redelivered state is harmless. The queue has a
 * single active consumer handling one state at a time, so the version check of a mailbox does not race.
 */
public class QuotaStatesConsumer {
    public static final String POOL_CHANGED = "com.twake.quota.pool.changed.v1";
    public static final String MEMBER_CHANGED = "com.twake.quota.member.changed.v1";

    static class MalformedStateException extends RuntimeException {
        MalformedStateException(String message) {
            super(message);
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(QuotaStatesConsumer.class);
    // A pool state is written to every mailbox of its domain
    private static final Duration CONSUMER_TIMEOUT = Duration.ofMinutes(30L);
    private static final int PREFETCH = 1;
    private static final int CONCURRENCY = 4;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static ManagedRabbitMQConsumer create(Sender sender, ReceiverProvider receiverProvider, RabbitMQConfiguration rabbitMQConfiguration,
                                                 QuotaStatesConfiguration configuration, QuotaStatesConsumer consumer) {
        return new ManagedRabbitMQConsumer.Factory(sender, receiverProvider)
            .create(ManagedRabbitMQConsumer.Parameters.builder()
                .queueDeclaration(QueueDeclaration.builder()
                    .queue(configuration.queue())
                    .deadLetterQueue(configuration.deadLetterQueue())
                    .binding(configuration.exchange(), POOL_CHANGED)
                    .binding(configuration.exchange(), MEMBER_CHANGED)
                    .build())
                .queueArguments(rabbitMQConfiguration::workQueueArgumentsBuilder)
                .singleActiveConsumer()
                .consumerTimeout(CONSUMER_TIMEOUT)
                .qos(PREFETCH)
                .handleDelivery(consumer::handle)
                .build());
    }

    private final QuotaStates states;
    private final UsersRepository usersRepository;
    private final TeamMailboxRepository teamMailboxRepository;
    private final RetryBackoffConfiguration retryBackoff;

    public QuotaStatesConsumer(QuotaStates states, UsersRepository usersRepository, TeamMailboxRepository teamMailboxRepository) {
        this(states, usersRepository, teamMailboxRepository, RetryBackoffConfiguration.DEFAULT);
    }

    public QuotaStatesConsumer(QuotaStates states, UsersRepository usersRepository, TeamMailboxRepository teamMailboxRepository,
                               RetryBackoffConfiguration retryBackoff) {
        this.states = states;
        this.usersRepository = usersRepository;
        this.teamMailboxRepository = teamMailboxRepository;
        this.retryBackoff = retryBackoff;
    }

    public Mono<Void> handle(AcknowledgableDelivery delivery) {
        return handle(delivery.getEnvelope().getRoutingKey(), delivery.getBody());
    }

    /** Fails, so that the state is dead lettered, when its body is not JSON, or when storing it still fails once retried. */
    public Mono<Void> handle(String routingKey, byte[] body) {
        return Mono.fromCallable(() -> OBJECT_MAPPER.readTree(body))
            .flatMap(json -> Mono.defer(() -> apply(routingKey, json.path("data")))
                .retryWhen(retryBackoff.asReactorRetry()
                    .filter(error -> !(error instanceof MalformedStateException))
                    .onRetryExhaustedThrow((spec, signal) -> signal.failure())))
            .onErrorResume(MalformedStateException.class, e -> {
                LOGGER.warn("Dropping malformed {} state: {}", routingKey, e.getMessage());
                return Mono.empty();
            });
    }

    private Mono<Void> apply(String routingKey, JsonNode data) {
        return switch (routingKey) {
            case POOL_CHANGED -> applyPool(domain(data.path("pool")), state(data));
            case MEMBER_CHANGED -> states.applyMember(member(data.path("member")), state(data));
            default -> {
                LOGGER.debug("No handler for {}", routingKey);
                yield Mono.empty();
            }
        };
    }

    private Mono<Void> applyPool(Domain domain, QuotaStates.State state) {
        return Flux.merge(
                Flux.from(usersRepository.listUsersOfADomainReactive(domain))
                    .flatMap(user -> states.applyPool(user, state), CONCURRENCY),
                Flux.from(teamMailboxRepository.listTeamMailboxes(domain))
                    .flatMap(teamMailbox -> states.applyPool(teamMailbox, state), CONCURRENCY))
            .then();
    }

    private static QuotaStates.State state(JsonNode data) {
        String level = text(data, "level");
        JsonNode version = data.path("version");
        if (!version.canConvertToLong()) {
            throw new MalformedStateException("'version' must be a number");
        }
        return new QuotaStates.State(QuotaStates.Level.parse(level)
            .orElseThrow(() -> new MalformedStateException("Unknown level " + level)), version.asLong());
    }

    private static Domain domain(JsonNode pool) {
        String domain = text(pool, "domain");
        try {
            return Domain.of(domain);
        } catch (IllegalArgumentException e) {
            throw new MalformedStateException("Invalid 'domain' " + domain);
        }
    }

    private static Username member(JsonNode member) {
        String internalEmail = text(member, "internalEmail");
        try {
            return Username.of(internalEmail);
        } catch (IllegalArgumentException e) {
            throw new MalformedStateException("Invalid 'internalEmail' " + internalEmail);
        }
    }

    private static String text(JsonNode json, String field) {
        JsonNode value = json.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new MalformedStateException("'" + field + "' must be a non-blank string");
        }
        return value.asText();
    }
}
