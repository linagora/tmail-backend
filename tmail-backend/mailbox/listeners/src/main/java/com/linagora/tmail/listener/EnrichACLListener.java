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

package com.linagora.tmail.listener;

import java.util.Comparator;
import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.events.EventListener;
import org.apache.james.events.Group;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.events.MailboxEvents.MailboxACLUpdated;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MailboxACL.ACLCommand;
import org.apache.james.mailbox.model.MailboxACL.EntryKey;
import org.apache.james.mailbox.model.MailboxACL.NameType;
import org.apache.james.mailbox.model.MailboxACL.Rfc4314Rights;
import org.apache.james.mailbox.model.MailboxId;
import org.apache.james.mailbox.model.MailboxPath;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.fge.lambdas.Throwing;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Rewrites ACL entries designating a user by its sole local part (e.g. {@code alice}) into
 * fully qualified entries built with the domain of the mailbox owner (e.g. {@code alice@domain.tld}).
 *
 * Rights of a local-part-only entry are merged into the fully qualified entry when the latter already exists.
 * Negative entries are preserved, group and special entries are left untouched.
 *
 * This listener is not bound by default and must be declared in {@code listeners.xml}.
 */
public class EnrichACLListener implements EventListener.ReactiveGroupEventListener {
    public static class EnrichACLListenerGroup extends Group {

    }

    private static final Group GROUP = new EnrichACLListenerGroup();
    private static final Logger LOGGER = LoggerFactory.getLogger(EnrichACLListener.class);
    private static final String DOMAIN_SEPARATOR = "@";

    private final MailboxManager mailboxManager;

    @Inject
    public EnrichACLListener(MailboxManager mailboxManager) {
        this.mailboxManager = mailboxManager;
    }

    @Override
    public Group getDefaultGroup() {
        return GROUP;
    }

    @Override
    public boolean isHandling(Event event) {
        if (event instanceof MailboxACLUpdated aclUpdated) {
            return ownerDomain(aclUpdated.getMailboxPath()).isPresent()
                && hasLocalPartOnlyUserEntry(aclUpdated.getAclDiff().getNewACL());
        }
        return false;
    }

    @Override
    public Publisher<Void> reactiveEvent(Event event) {
        if (event instanceof MailboxACLUpdated aclUpdated) {
            return ownerDomain(aclUpdated.getMailboxPath())
                .map(domain -> enrichACL(aclUpdated.getMailboxId(), aclUpdated.getMailboxPath(), domain))
                .orElseGet(Mono::empty);
        }
        return Mono.empty();
    }

    private Mono<Void> enrichACL(MailboxId mailboxId, MailboxPath mailboxPath, Domain ownerDomain) {
        MailboxSession session = mailboxManager.createSystemSession(mailboxPath.getUser());

        return Mono.from(mailboxManager.listRightsReactive(mailboxId, session))
            .flatMap(acl -> enrich(mailboxId, acl, ownerDomain, session))
            .onErrorResume(error -> {
                LOGGER.error("Failed to enrich local-part-only ACL entries of {}", mailboxPath.asString(), error);
                return Mono.empty();
            });
    }

    // One command per entry: writing back the whole ACL would restore the entries revoked since it was read.
    // The negative entries first: a positive one is only effective, and only added, once what it is denied is.
    private Mono<Void> enrich(MailboxId mailboxId, MailboxACL acl, Domain ownerDomain, MailboxSession session) {
        return Flux.fromIterable(acl.getEntries().keySet())
            .filter(this::isLocalPartOnlyUser)
            .sort(Comparator.comparing(EntryKey::isNegative).reversed())
            .concatMap(key -> enrich(mailboxId, key, ownerDomain, session))
            .then();
    }

    // Reads the entry again: it may have been revoked or reduced since the ACL was read. No lock is held: a revocation
    // landing between this read and the addition is still missed.
    private Mono<Void> enrich(MailboxId mailboxId, EntryKey key, Domain ownerDomain, MailboxSession session) {
        return Mono.from(mailboxManager.listRightsReactive(mailboxId, session))
            .flatMap(acl -> Mono.justOrEmpty(acl.getEntries().get(key))
                .flatMap(rights -> replace(mailboxId, key, enrich(key, ownerDomain), rights, acl, session)));
    }

    // Adds before removing: a failure in between leaves both entries, and the next ACL update resumes from there
    private Mono<Void> replace(MailboxId mailboxId, EntryKey key, EntryKey enrichedKey, Rfc4314Rights rights, MailboxACL acl, MailboxSession session) {
        // The addition triggers this listener too: adding only the missing rights ends the recursion
        Mono<Void> addition = holds(acl, enrichedKey, rights)
            ? Mono.empty()
            : applyRightsCommand(mailboxId, MailboxACL.command().key(enrichedKey).rights(rights).asAddition(), session);
        return addition
            .then(applyRightsCommand(mailboxId, MailboxACL.command().key(key).rights(rights).asRemoval(), session));
    }

    // Does not block: the event of the command can run this listener again before the command completes, and each level
    // would hold a thread. Leaving the current thread keeps these levels from piling up on its stack.
    private Mono<Void> applyRightsCommand(MailboxId mailboxId, ACLCommand command, MailboxSession session) {
        return Mono.from(mailboxManager.getMailboxReactive(mailboxId, session))
            .map(Throwing.function(MessageManager::getMailboxPath).sneakyThrow())
            .flatMap(mailboxPath -> Mono.from(mailboxManager.applyRightsCommandReactive(mailboxPath, command, session)))
            .subscribeOn(Schedulers.boundedElastic())
            .publishOn(Schedulers.boundedElastic());
    }

    private boolean holds(MailboxACL acl, EntryKey key, Rfc4314Rights rights) {
        return Optional.ofNullable(acl.getEntries().get(key))
            .filter(present -> present.list().containsAll(rights.list()))
            .isPresent();
    }

    private EntryKey enrich(EntryKey key, Domain ownerDomain) {
        return EntryKey.createUserEntryKey(Username.fromLocalPartWithDomain(key.getName(), ownerDomain), key.isNegative());
    }

    private boolean hasLocalPartOnlyUserEntry(MailboxACL acl) {
        return acl.getEntries().keySet().stream()
            .anyMatch(this::isLocalPartOnlyUser);
    }

    private boolean isLocalPartOnlyUser(EntryKey key) {
        return key.getNameType() == NameType.user
            && !key.getName().contains(DOMAIN_SEPARATOR);
    }

    private Optional<Domain> ownerDomain(MailboxPath mailboxPath) {
        return Optional.ofNullable(mailboxPath.getUser())
            .flatMap(Username::getDomainPart);
    }
}
