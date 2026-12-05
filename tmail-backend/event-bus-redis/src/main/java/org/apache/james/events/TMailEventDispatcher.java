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

package org.apache.james.events;

import static org.apache.james.events.GroupRegistration.DEFAULT_RETRY_COUNT;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

import org.apache.james.backends.rabbitmq.RabbitMQConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;

import io.lettuce.core.RedisException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public class TMailEventDispatcher {
    public static final Predicate<? super Throwable> REDIS_ERROR_PREDICATE = throwable -> throwable instanceof RedisException || throwable instanceof TimeoutException;
    private static final Logger LOGGER = LoggerFactory.getLogger(TMailEventDispatcher.class);
    private static final boolean REDELIVERY = true;

    private record SerializedPart(Event event, SerializationResult serializedEvent) {

    }

    private final EventSerializer eventSerializer;
    private final TmailGroupRegistrationHandler groupRegistrationHandler;
    private final TmailGroupEventDispatcher groupEventDispatcher;
    private final RedisKeyEventDispatcher keyEventDispatcher;
    private final LocalKeyListenerExecutor localKeyListenerExecutor;
    private final RabbitMQConfiguration configuration;

    TMailEventDispatcher(EventSerializer eventSerializer,
                         TmailGroupRegistrationHandler groupRegistrationHandler,
                         TmailGroupEventDispatcher groupEventDispatcher,
                         RedisKeyEventDispatcher keyEventDispatcher,
                         LocalKeyListenerExecutor localKeyListenerExecutor,
                         RabbitMQConfiguration configuration) {
        this.eventSerializer = eventSerializer;
        this.groupRegistrationHandler = groupRegistrationHandler;
        this.groupEventDispatcher = groupEventDispatcher;
        this.keyEventDispatcher = keyEventDispatcher;
        this.localKeyListenerExecutor = localKeyListenerExecutor;
        this.configuration = configuration;
    }

    void start() {
        groupEventDispatcher.start();
    }

    Mono<Void> dispatch(Event event, Set<RegistrationKey> keys) {
        return Flux
            .concat(
                executeLocalSynchronousListeners(ImmutableList.of(new EventBus.EventWithRegistrationKey(event, keys))),
                localKeyListenerExecutor.execute(event, keys),
                dispatchToRemoteListeners(event, keys))
            .doOnError(throwable -> LOGGER.error("error while dispatching event", throwable))
            .then();
    }

    /**
     * Dispatches again an event of the dispatching failure dead letters to the remote groups. When it still can not be
     * dispatched, it fails without being stored again: the original dead letter is kept.
     */
    Mono<Void> reDispatch(Event event) {
        return dispatchToRemoteListeners(event, ImmutableSet.of(), REDELIVERY)
            .doOnError(throwable -> LOGGER.error("error while dispatching event", throwable));
    }

    Mono<Void> dispatch(Collection<EventBus.EventWithRegistrationKey> events) {
        return Flux
            .concat(
                executeLocalSynchronousListeners(events),
                localKeyListenerExecutor.execute(events),
                dispatchToRemoteListeners(events))
            .doOnError(throwable -> LOGGER.error("error while dispatching event", throwable))
            .then();
    }

    private Mono<Void> executeLocalSynchronousListeners(Collection<EventBus.EventWithRegistrationKey> events) {
        if (RabbitMQAndRedisEventBus.listenersToExecuteSynchronously.isEmpty()) {
            return Mono.empty();
        }
        return Flux.fromStream(groupRegistrationHandler.synchronousGroupRegistrations())
            .flatMap(registration -> registration.runListenerReliably(DEFAULT_RETRY_COUNT, events.stream()
                .map(EventBus.EventWithRegistrationKey::event)
                .collect(ImmutableList.toImmutableList())))
            .then();
    }

    private Mono<Void> dispatchToRemoteListeners(Collection<EventBus.EventWithRegistrationKey> events) {
        ImmutableList<Event> underlyingEvents = events.stream()
            .map(EventBus.EventWithRegistrationKey::event)
            .collect(ImmutableList.toImmutableList());

        ImmutableSet<RegistrationKey> keys = events.stream()
            .flatMap(event -> event.keys().stream())
            .collect(ImmutableSet.toImmutableSet());

        return Mono.fromCallable(() -> eventSerializer.toJson(underlyingEvents))
            .flatMap(serializedEvent -> {
                if (exceedsMaxMessageSize(serializedEvent.jsonBytes())) {
                    // Each event is then sent alone, split if needed. A failing event does not prevent the next ones
                    // from being published or stored as dead letters
                    return Flux.fromIterable(events)
                        .concatMapDelayError(event -> dispatchToRemoteListeners(event.event(), event.keys()))
                        .then();
                }
                return Mono.zipDelayError(
                        remoteGroupsDispatch(serializedEvent.jsonBytes(), underlyingEvents),
                        keyEventDispatcher.remoteKeysDispatch(serializedEvent.json(), keys))
                    .then();
            });
    }

    private Mono<Void> dispatchToRemoteListeners(Event event, Set<RegistrationKey> keys) {
        return dispatchToRemoteListeners(event, keys, !REDELIVERY);
    }

    // A part failing to be published does not prevent the next ones from being published. Redelivering an event
    // whose part failed publishes again all its parts: group listeners get them at least once.
    private Mono<Void> dispatchToRemoteListeners(Event event, Set<RegistrationKey> keys, boolean redelivery) {
        return Mono.fromCallable(() -> serializeFittingParts(event))
            .flatMap(fittingParts -> fittingParts
                .map(parts -> Flux.fromIterable(parts)
                    .concatMapDelayError(part -> Mono.zipDelayError(
                            remoteGroupsDispatch(part.serializedEvent().jsonBytes(), part.event(), redelivery),
                            keyEventDispatcher.remoteKeysDispatch(part.serializedEvent().json(), keys))
                        .then())
                    .then())
                .orElseGet(() -> dispatchOversizedEvent(event, keys, redelivery)));
    }

    // event.bus.max.message.size is a RabbitMQ limit: Redis still notifies the key listeners (IMAP IDLE, JMAP push...)
    private Mono<Void> dispatchOversizedEvent(Event event, Set<RegistrationKey> keys, boolean redelivery) {
        return Mono.zipDelayError(
                handleOversizedEvent(event, redelivery),
                Mono.fromCallable(() -> eventSerializer.toJson(event).json())
                    .flatMap(json -> keyEventDispatcher.remoteKeysDispatch(json, keys)))
            .then();
    }

    /**
     * @return the event, or the parts it was split into, serialized, when every one of them fits event.bus.max.message.size.
     * Nothing is published before knowing that the whole event can be.
     */
    private Optional<List<SerializedPart>> serializeFittingParts(Event event) {
        SerializationResult serializedEvent = eventSerializer.toJson(event);
        if (!exceedsMaxMessageSize(serializedEvent.jsonBytes())) {
            return Optional.of(ImmutableList.of(new SerializedPart(event, serializedEvent)));
        }
        Optional<List<Event>> parts = event.splitInHalf();
        if (parts.isEmpty()) {
            return Optional.empty();
        }
        ImmutableList.Builder<SerializedPart> result = ImmutableList.builder();
        for (Event part : parts.get()) {
            Optional<List<SerializedPart>> serializedParts = serializeFittingParts(part);
            if (serializedParts.isEmpty()) {
                return Optional.empty();
            }
            result.addAll(serializedParts.get());
        }
        return Optional.of(result.build());
    }

    private Mono<Void> handleOversizedEvent(Event event, boolean redelivery) {
        IllegalStateException error = new IllegalStateException(String.format(
            "Event %s does not fit, even split, the %d bytes allowed by event.bus.max.message.size: it is not dispatched to remote listeners",
            event.getEventId().getId(), configuration.getEventBusMaxMessageSizeInBytes()));
        LOGGER.error("Can not dispatch event of type '{}' belonging '{}' to remote listeners",
            event.getClass().getSimpleName(), event.getUsername().asString(), error);
        if (redelivery) {
            // The dead letter being redelivered is kept
            return Mono.error(error);
        }
        return groupEventDispatcher.storeUndispatchable(event, error);
    }

    private boolean exceedsMaxMessageSize(byte[] serializedEvent) {
        return serializedEvent.length > configuration.getEventBusMaxMessageSizeInBytes();
    }

    private Mono<Void> remoteGroupsDispatch(byte[] serializedEvent, Event event, boolean redelivery) {
        if (redelivery) {
            return groupEventDispatcher.reDispatch(serializedEvent, event);
        }
        return groupEventDispatcher.dispatch(serializedEvent, event);
    }

    private Mono<Void> remoteGroupsDispatch(byte[] serializedEvent, List<Event> events) {
        return groupEventDispatcher.dispatch(serializedEvent, events);
    }
}
