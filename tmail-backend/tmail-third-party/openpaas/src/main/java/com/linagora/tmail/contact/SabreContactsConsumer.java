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

package com.linagora.tmail.contact;

import static com.linagora.tmail.OpenPaasModule.OPENPAAS_INJECTION_KEY;
import static com.linagora.tmail.contact.SabreContactMessage.MAX_INDEXED_ADDRESSES;
import static org.apache.james.util.ReactorUtils.DEFAULT_CONCURRENCY;
import static org.apache.james.util.ReactorUtils.LOW_CONCURRENCY;

import java.io.Closeable;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Named;

import org.apache.james.backends.rabbitmq.ReactorRabbitMQChannelPool;
import org.apache.james.backends.rabbitmq.ReceiverProvider;
import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.jmap.api.model.AccountId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.Sets;
import com.linagora.tmail.api.OpenPaasRestClient;
import com.linagora.tmail.contact.SabreContactMessage.ContactChange;
import com.linagora.tmail.dav.DavClientException;
import com.linagora.tmail.james.jmap.MailAddressOrder;
import com.linagora.tmail.james.jmap.contact.ContactFields;
import com.linagora.tmail.james.jmap.contact.EmailAddressContactSearchEngine;
import com.linagora.tmail.james.jmap.contact.UnicodeNormalization;

import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.rabbitmq.AcknowledgableDelivery;
import reactor.rabbitmq.ConsumeOptions;
import reactor.rabbitmq.Receiver;

public class SabreContactsConsumer implements Closeable {

    private static final Logger LOGGER = LoggerFactory.getLogger(SabreContactsConsumer.class);
    private static final boolean REQUEUE_ON_NACK = true;
    private static final BinaryOperator<ContactFields> KEEP_FIRST = (first, second) -> first;
    /**
     * Defence in depth: a card is bounded before ez-vcard parses it (see SabreContactMessage), which takes a few
     * milliseconds. A parse that times out is nacked without requeue, the card is not indexed: the limit is far above
     * the normal parse time so that a valid card still passes after a cold start, a GC pause or under CPU contention.
     * ez-vcard does not stop on interruption: a timed out parse goes on, on the parse scheduler only.
     */
    private static final Duration PARSE_TIMEOUT = Duration.ofSeconds(5);
    private static final int INDEXING_CONCURRENCY = LOW_CONCURRENCY;
    private static final int PARSE_THREADS = 4;
    private static final int PARSE_QUEUED_TASKS = 10_000;
    public static final String QUEUE_NAME_ADD = "sabre-contacts-queue-add";
    public static final String QUEUE_NAME_UPDATE = "sabre-contacts-queue-update";
    public static final String QUEUE_NAME_DELETE = "sabre-contacts-queue-delete";

    private final ReceiverProvider receiverProvider;
    private final EmailAddressContactSearchEngine contactSearchEngine;
    private final OpenPaasRestClient openPaasRestClient;
    private final Scheduler parseScheduler = Schedulers.newBoundedElastic(PARSE_THREADS, PARSE_QUEUED_TASKS, "sabre-contact-parse");
    private Disposable consumeAddedContactsDisposable;
    private Disposable consumeUpdatedContactsDisposable;
    private Disposable consumeDeletedContactsDisposable;

    @Inject
    public SabreContactsConsumer(@Named(OPENPAAS_INJECTION_KEY) ReactorRabbitMQChannelPool channelPool,
                                 EmailAddressContactSearchEngine contactSearchEngine,
                                 OpenPaasRestClient openPaasRestClient) {
        this.receiverProvider = channelPool::createReceiver;
        this.contactSearchEngine = contactSearchEngine;
        this.openPaasRestClient = openPaasRestClient;
    }

    @FunctionalInterface
    public interface ContactHandler {
        Mono<?> handleContact(AccountId ownerAccountId, ContactChange change);
    }

    @FunctionalInterface
    public interface DomainContactHandler {
        Mono<?> handleContact(Domain domain, ContactChange change);
    }

    public void start() {
        // Reads the limits of the cards now: a wrong value fails the startup rather than every card
        LOGGER.info("At most {} addresses of a card are indexed", MAX_INDEXED_ADDRESSES);
        consumeAddedContactsDisposable = doConsumeContactMessages(QUEUE_NAME_ADD, SabreContactMessage::addition, this::handleAddContact, this::handleAddDomainContact);
        consumeUpdatedContactsDisposable = doConsumeContactMessages(QUEUE_NAME_UPDATE, SabreContactMessage::update, this::handleUpdateContact, this::handleUpdateDomainContact);
        consumeDeletedContactsDisposable = doConsumeContactMessages(QUEUE_NAME_DELETE, SabreContactMessage::deletion, this::handleDeleteContact, this::handleDeleteDomainContact);
    }

    public void restart() {
        Disposable previousAddedConsumer = consumeAddedContactsDisposable;
        Disposable previousUpdatedConsumer = consumeUpdatedContactsDisposable;
        Disposable previousDeletedConsumer = consumeDeletedContactsDisposable;
        consumeAddedContactsDisposable = doConsumeContactMessages(QUEUE_NAME_ADD, SabreContactMessage::addition, this::handleAddContact, this::handleAddDomainContact);
        consumeUpdatedContactsDisposable = doConsumeContactMessages(QUEUE_NAME_UPDATE, SabreContactMessage::update, this::handleUpdateContact, this::handleUpdateDomainContact);
        consumeDeletedContactsDisposable = doConsumeContactMessages(QUEUE_NAME_DELETE, SabreContactMessage::deletion, this::handleDeleteContact, this::handleDeleteDomainContact);
        Optional.ofNullable(previousAddedConsumer).ifPresent(Disposable::dispose);
        Optional.ofNullable(previousUpdatedConsumer).ifPresent(Disposable::dispose);
        Optional.ofNullable(previousDeletedConsumer).ifPresent(Disposable::dispose);
    }

    private Disposable doConsumeContactMessages(String queue, Function<SabreContactMessage, ContactChange> toChange,
                                                ContactHandler userHandler, DomainContactHandler domainHandler) {
        return delivery(queue)
            .flatMap(delivery -> messageConsume(delivery, delivery.getBody(), toChange, userHandler, domainHandler), DEFAULT_CONCURRENCY)
            .subscribe();
    }

    public Flux<AcknowledgableDelivery> delivery(String queue) {
        return Flux.using(receiverProvider::createReceiver,
            receiver -> receiver.consumeManualAck(queue, new ConsumeOptions().qos(DEFAULT_CONCURRENCY)),
            Receiver::close);
    }

    private Mono<?> messageConsume(AcknowledgableDelivery ackDelivery, byte[] messagePayload, Function<SabreContactMessage, ContactChange> toChange,
                                   ContactHandler userHandler, DomainContactHandler domainHandler) {
        // Parsing a card and reading its addresses is CPU bound: it runs off the delivery thread, on its own scheduler, so that a slow card holds
        // back neither the other deliveries of the queue nor the shared schedulers; the handling goes on in parallel.
        // The timeout is subscribed on the parse scheduler: it bounds the parse, not the wait for a parse thread
        return Mono.fromCallable(() -> SabreContactMessage.parseAMQPMessage(messagePayload).map(toChange))
            .timeout(PARSE_TIMEOUT)
            .subscribeOn(parseScheduler)
            .publishOn(Schedulers.parallel())
            .filter(Optional::isPresent)
            .map(Optional::get)
            .flatMap(change -> switch (change.owner()) {
                case SabreContactMessage.Owner.UserOwner u ->
                    getAccountId(u.id())
                        .flatMap(accountId -> userHandler.handleContact(accountId, change)).then();
                case SabreContactMessage.Owner.DomainOwner d ->
                    openPaasRestClient.retrieveDomainName(d.id())
                        .flatMap(domain -> domainHandler.handleContact(domain, change)).then();
            })
            .doOnSuccess(result -> {
                LOGGER.debug("Consumed contact successfully '{}'", result);
                ackDelivery.ack();
            })
            .onErrorResume(error -> {
                LOGGER.warn("Error when consume message", error);
                ackDelivery.nack(!REQUEUE_ON_NACK);
                return Mono.empty();
            });
    }

    @VisibleForTesting
    Mono<Void> handleAddContact(AccountId ownerAccountId, ContactChange change) {
        return Flux.fromIterable(change.indexedContacts())
            .flatMap(contactFields ->
                Mono.from(contactSearchEngine.index(ownerAccountId, contactFields, change.vCardUid())), INDEXING_CONCURRENCY)
            .then();
    }

    @VisibleForTesting
    Mono<Void> handleUpdateContact(AccountId ownerAccountId, ContactChange change) {
        return Flux.from(contactSearchEngine.list(ownerAccountId, change.vCardUid()))
            .map(contact -> contact.fields().nfc())
            .collect(Collectors.toMap(ContactFields::address, Function.identity(), KEEP_FIRST, SabreContactsConsumer::sortedByAddress))
            .flatMap(existingContacts -> applyContactDiff(ownerAccountId, change, existingContacts));
    }

    // The addresses the index holds beyond the limit of indexed addresses are removed, even when the card still has them
    private Mono<Void> applyContactDiff(AccountId accountId, ContactChange change, Map<MailAddress, ContactFields> oldContacts) {
        Map<MailAddress, ContactFields> newContacts = change.indexedContacts().stream()
            .collect(Collectors.toMap(ContactFields::address, Function.identity(), KEEP_FIRST, SabreContactsConsumer::sortedByAddress));
        Set<MailAddress> newAddresses = newContacts.keySet();
        Set<MailAddress> oldAddresses = oldContacts.keySet();

        // The addresses of the previous card may not be searchable yet
        Set<MailAddress> toDelete = new TreeSet<>(MailAddressOrder.CASE_INSENSITIVE);
        toDelete.addAll(oldAddresses);
        toDelete.addAll(firstAddresses(change.removedAddresses()));
        toDelete.removeAll(newAddresses);
        Set<MailAddress> toAdd = Sets.difference(newAddresses, oldAddresses);
        List<MailAddress> toUpdate = Sets.intersection(oldAddresses, newAddresses)
            .stream()
            .filter(address -> !(oldContacts.get(address).identifier().equals(newContacts.get(address).identifier())))
            .toList();

        Mono<Void> addOp = Flux.fromIterable(toAdd)
            .flatMap(address -> Mono.from(contactSearchEngine.index(accountId, newContacts.get(address), change.vCardUid())), INDEXING_CONCURRENCY)
            .then();

        Mono<Void> updateOp = Flux.fromIterable(toUpdate)
            .flatMap(address -> Mono.from(contactSearchEngine.update(accountId, withFormerSpelling(oldContacts.get(address), newContacts.get(address)), change.vCardUid())), INDEXING_CONCURRENCY)
            .then();

        Mono<Void> deleteOp = Flux.fromIterable(toDelete)
            .flatMap(address -> Mono.from(contactSearchEngine.delete(accountId, address, change.vCardUid())), INDEXING_CONCURRENCY)
            .then();

        return Mono.when(addOp, updateOp, deleteOp);
    }

    // An address is indexed as it is spelled: the former spelling is kept, not to index the address twice
    private static ContactFields withFormerSpelling(ContactFields oldContact, ContactFields newContact) {
        return new ContactFields(oldContact.address(), newContact.firstname(), newContact.surname());
    }

    // The contacts of a user are listed by card: the index gives the other addresses to remove
    private static List<MailAddress> firstAddresses(List<MailAddress> addresses) {
        return addresses.stream()
            .limit(MAX_INDEXED_ADDRESSES)
            .toList();
    }

    private static Map<MailAddress, ContactFields> sortedByAddress() {
        return new TreeMap<>(MailAddressOrder.CASE_INSENSITIVE);
    }

    // The index also gives the other spellings the addresses of the card are indexed with. The other addresses it lists are left:
    // another address book of the user can hold a card with the same uid.
    @VisibleForTesting
    Mono<Void> handleDeleteContact(AccountId ownerAccountId, ContactChange change) {
        Set<MailAddress> cardAddresses = new TreeSet<>(MailAddressOrder.CASE_INSENSITIVE);
        cardAddresses.addAll(change.removedAddresses());
        Flux<MailAddress> indexedAddresses = Flux.from(contactSearchEngine.list(ownerAccountId, change.vCardUid()))
            .map(contact -> UnicodeNormalization.nfc(contact.fields().address()))
            .filter(cardAddresses::contains)
            .onErrorResume(error -> {
                LOGGER.warn("Failed to list the indexed addresses of a deleted contact for accountId {}", ownerAccountId.getIdentifier(), error);
                return Flux.empty();
            });

        return indexedAddresses
            .concatWith(Flux.fromIterable(firstAddresses(change.removedAddresses())))
            .distinct(MailAddress::asString)
            .flatMap(mailAddress -> Mono.from(contactSearchEngine.delete(ownerAccountId, mailAddress, change.vCardUid()))
                .onErrorResume(error -> {
                    LOGGER.warn("Failed to delete contact: {} for accountId {} ", mailAddress, ownerAccountId.getIdentifier(), error);
                    return Mono.empty();
                }), INDEXING_CONCURRENCY)
            .then();
    }

    @VisibleForTesting
    Mono<Void> handleAddDomainContact(Domain domain, ContactChange change) {
        return Flux.fromIterable(change.indexedContacts())
            .flatMap(contactFields -> Mono.from(contactSearchEngine.index(domain, contactFields)), INDEXING_CONCURRENCY)
            .then();
    }

    // The domain contact index does not record which card an address comes from: the addresses this update removed
    // are the ones of the previous card (`oldcarddata`) the new card no longer has. When the publisher does not send
    // the previous card, nothing is removed, the other domain members must never be. For the same reason the addresses
    // of the card beyond the limit of indexed addresses are left as they are in the index, until the card drops them.
    @VisibleForTesting
    Mono<Void> handleUpdateDomainContact(Domain domain, ContactChange change) {
        Mono<Void> upsertOp = Flux.fromIterable(change.indexedContacts())
            .flatMap(fields -> Mono.from(contactSearchEngine.update(domain, fields)), INDEXING_CONCURRENCY)
            .then();

        Mono<Void> removeOp = Flux.fromIterable(change.removedAddresses())
            .flatMap(removedAddress -> Mono.from(contactSearchEngine.delete(domain, removedAddress)), INDEXING_CONCURRENCY)
            .then();

        return Mono.when(upsertOp, removeOp);
    }

    @VisibleForTesting
    Mono<Void> handleDeleteDomainContact(Domain domain, ContactChange change) {
        return Flux.fromIterable(change.removedAddresses())
            .flatMap(mailAddress -> Mono.from(contactSearchEngine.delete(domain, mailAddress))
                .onErrorResume(error -> {
                    LOGGER.warn("Failed to delete domain contact: {} for domain {}", mailAddress, domain.name(), error);
                    return Mono.empty();
                }), INDEXING_CONCURRENCY)
            .then();
    }

    @PreDestroy
    @Override
    public void close() {
        Optional.ofNullable(consumeAddedContactsDisposable).ifPresent(Disposable::dispose);
        Optional.ofNullable(consumeUpdatedContactsDisposable).ifPresent(Disposable::dispose);
        Optional.ofNullable(consumeDeletedContactsDisposable).ifPresent(Disposable::dispose);
        parseScheduler.dispose();
    }

    private Mono<AccountId> getAccountId(String openpaasUserId) {
        return openPaasRestClient.retrieveMailAddress(openpaasUserId)
            .map(mailAddress -> AccountId.fromUsername(Username.fromMailAddress(mailAddress)))
            .switchIfEmpty(Mono.error(new DavClientException("Unable to find user in Dav server with id '%s'".formatted(openpaasUserId))));
    }
}
