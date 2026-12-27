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

import static org.apache.james.mailbox.model.MailboxACL.NEGATIVE_KEY;
import static org.apache.james.mailbox.model.MailboxACL.Right.Lookup;
import static org.apache.james.mailbox.model.MailboxACL.Right.Read;
import static org.apache.james.mailbox.model.MailboxACL.Right.Write;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.events.EventBus;
import org.apache.james.events.EventListener;
import org.apache.james.events.Group;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.acl.ACLDiff;
import org.apache.james.mailbox.events.MailboxEvents.MailboxACLUpdated;
import org.apache.james.mailbox.events.MailboxIdRegistrationKey;
import org.apache.james.mailbox.exception.MailboxException;
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.Mailbox;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MailboxACL.Entry;
import org.apache.james.mailbox.model.MailboxACL.EntryKey;
import org.apache.james.mailbox.model.MailboxACL.Rfc4314Rights;
import org.apache.james.mailbox.model.MailboxId;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.store.event.EventFactory;
import org.apache.james.mailbox.store.mail.MailboxMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.reactivestreams.Publisher;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

class EnrichACLListenerTest {
    private static class CountingACLUpdatedListener implements EventListener.ReactiveGroupEventListener {
        private static class CountingACLUpdatedListenerGroup extends Group {

        }

        private final AtomicInteger count = new AtomicInteger();

        @Override
        public Group getDefaultGroup() {
            return new CountingACLUpdatedListenerGroup();
        }

        @Override
        public boolean isHandling(Event event) {
            return event instanceof MailboxACLUpdated;
        }

        @Override
        public Publisher<Void> reactiveEvent(Event event) {
            return Mono.fromRunnable(count::incrementAndGet);
        }
    }

    private static final Username BOB = Username.of("bob@domain.tld");
    private static final Username BOB_WITHOUT_DOMAIN = Username.of("bob");
    private static final EntryKey ALICE_LOCAL_PART = EntryKey.createUserEntryKey("alice");
    private static final EntryKey ALICE = EntryKey.createUserEntryKey("alice@domain.tld");
    private static final EntryKey DAVID = EntryKey.createUserEntryKey("david@domain.tld");
    private static final EntryKey SALES_GROUP = EntryKey.createGroupEntryKey("sales@domain.tld");

    private InMemoryMailboxManager mailboxManager;
    private EventBus eventBus;
    private MailboxSession bobSession;
    private MailboxId bobInboxId;
    private CountingACLUpdatedListener countingListener;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryIntegrationResources resources = InMemoryIntegrationResources.defaultResources();
        mailboxManager = resources.getMailboxManager();
        eventBus = resources.getEventBus();
        bobSession = mailboxManager.createSystemSession(BOB);
        bobInboxId = mailboxManager.createMailbox(MailboxPath.inbox(BOB), bobSession).orElseThrow();
        countingListener = new CountingACLUpdatedListener();
        eventBus.register(countingListener);
        eventBus.register(new EnrichACLListener(mailboxManager));
    }

    @Test
    void shouldAppendOwnerDomainToLocalPartOnlyUserEntries() throws Exception {
        seedACL(bobInboxId, bobSession, new MailboxACL(new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read))));

        assertThat(mailboxManager.listRights(bobInboxId, bobSession).getEntries())
            .containsOnly(Map.entry(ALICE, new Rfc4314Rights(Lookup, Read)));
    }

    @Test
    void shouldPreserveNegativeEntries() throws Exception {
        EntryKey negativeAliceLocalPart = EntryKey.createUserEntryKey("alice", NEGATIVE_KEY);
        EntryKey negativeAlice = EntryKey.createUserEntryKey("alice@domain.tld", NEGATIVE_KEY);

        seedACL(bobInboxId, bobSession, new MailboxACL(new Entry(negativeAliceLocalPart, new Rfc4314Rights(Write))));

        assertThat(mailboxManager.listRights(bobInboxId, bobSession).getEntries())
            .containsOnly(Map.entry(negativeAlice, new Rfc4314Rights(Write)));
    }

    @Test
    void shouldMergeRightsWhenFullyQualifiedEntryAlreadyExists() throws Exception {
        seedACL(bobInboxId, bobSession, new MailboxACL(
            new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read)),
            new Entry(ALICE, new Rfc4314Rights(Write))));

        assertThat(mailboxManager.listRights(bobInboxId, bobSession).getEntries())
            .containsOnly(Map.entry(ALICE, new Rfc4314Rights(Lookup, Read, Write)));
    }

    @Test
    void shouldLeaveFullyQualifiedGroupAndSpecialEntriesUntouched() throws Exception {
        seedACL(bobInboxId, bobSession, new MailboxACL(
            new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup)),
            new Entry(DAVID, new Rfc4314Rights(Read)),
            new Entry(SALES_GROUP, new Rfc4314Rights(Write)),
            new Entry(MailboxACL.ANYONE_KEY, new Rfc4314Rights(Lookup))));

        assertThat(mailboxManager.listRights(bobInboxId, bobSession).getEntries())
            .containsOnly(
                Map.entry(ALICE, new Rfc4314Rights(Lookup)),
                Map.entry(DAVID, new Rfc4314Rights(Read)),
                Map.entry(SALES_GROUP, new Rfc4314Rights(Write)),
                Map.entry(MailboxACL.ANYONE_KEY, new Rfc4314Rights(Lookup)));
    }

    @Test
    void shouldNotRewriteACLWhenNoLocalPartOnlyEntry() throws Exception {
        seedACL(bobInboxId, bobSession, new MailboxACL(new Entry(ALICE, new Rfc4314Rights(Lookup, Read))));

        assertThat(mailboxManager.listRights(bobInboxId, bobSession).getEntries())
            .containsOnly(Map.entry(ALICE, new Rfc4314Rights(Lookup, Read)));
        assertThat(countingListener.count.get()).isEqualTo(1);
    }

    @Test
    void shouldNotRestoreAnEntryRevokedWhileEnriching() throws Exception {
        assertThat(enrichStaleACL(new MailboxACL(new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read)))))
            .containsOnly(Map.entry(ALICE, new Rfc4314Rights(Lookup, Read)));
    }

    @Test
    void shouldNotGrantAnEntryRevokedBeforeItsEnrichment() throws Exception {
        assertThat(enrichStaleACL(new MailboxACL(new Entry(DAVID, new Rfc4314Rights(Read)))))
            .containsOnly(Map.entry(DAVID, new Rfc4314Rights(Read)));
    }

    @Test
    void shouldNotGrantTheRightsRemovedBeforeTheEnrichment() throws Exception {
        assertThat(enrichStaleACL(new MailboxACL(new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup)))))
            .containsOnly(Map.entry(ALICE, new Rfc4314Rights(Lookup)));
    }

    // Each command triggers the listener again before it completes
    @Test
    @Timeout(60)
    void shouldEnrichMoreEntriesThanThreadsOfTheScheduler() throws Exception {
        int entryCount = Schedulers.DEFAULT_BOUNDED_ELASTIC_SIZE + 1;
        Entry[] entries = IntStream.range(0, entryCount)
            .mapToObj(i -> new Entry(EntryKey.createUserEntryKey("user" + i), new Rfc4314Rights(Read)))
            .toArray(Entry[]::new);

        seedACL(bobInboxId, bobSession, new MailboxACL(entries));

        assertThat(mailboxManager.listRights(bobInboxId, bobSession).getEntries().keySet())
            .hasSize(entryCount)
            .allMatch(key -> key.getName().endsWith("@domain.tld"));
    }

    @Test
    void shouldNotGrantAPositiveEntryWhenItsNegativeOneCouldNotBeEnriched() throws Exception {
        EntryKey negativeLocalPart = EntryKey.createUserEntryKey("alice", NEGATIVE_KEY);
        EntryKey negative = EntryKey.createUserEntryKey(ALICE.getName(), NEGATIVE_KEY);
        MailboxACL acl = new MailboxACL(
            new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read, Write)),
            new Entry(negativeLocalPart, new Rfc4314Rights(Write)));
        MailboxManager failingMailboxManager = spy(mailboxManager);
        doReturn(Mono.error(new MailboxException("Simulated failure"))).when(failingMailboxManager)
            .applyRightsCommandReactive(any(MailboxPath.class), argThat(command -> command.getEntryKey().equals(negative)), any());

        enrich(failingMailboxManager, acl);

        assertThat(mailboxManager.listRights(bobInboxId, bobSession).getEntries())
            .doesNotContainKey(ALICE);
    }

    // The ACL becomes currentACL after the listener read it
    private Map<EntryKey, Rfc4314Rights> enrichStaleACL(MailboxACL currentACL) throws Exception {
        MailboxManager racyMailboxManager = spy(mailboxManager);
        MailboxACL staleACL = new MailboxACL(
            new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read)),
            new Entry(DAVID, new Rfc4314Rights(Read)));
        doReturn(Mono.just(staleACL)).doCallRealMethod()
            .when(racyMailboxManager).listRightsReactive(eq(bobInboxId), any());

        enrich(racyMailboxManager, currentACL);
        return mailboxManager.listRights(bobInboxId, bobSession).getEntries();
    }

    // Stores the ACL without event, then runs the listener on it
    private void enrich(MailboxManager listenerMailboxManager, MailboxACL acl) throws Exception {
        MailboxMapper mapper = mailboxManager.getMapperFactory().getMailboxMapper(bobSession);
        Mailbox mailbox = mapper.findMailboxById(bobInboxId).block();
        mapper.setACL(mailbox, acl).block();

        Mono.from(new EnrichACLListener(listenerMailboxManager).reactiveEvent(EventFactory.aclUpdated()
                .randomEventId()
                .mailboxSession(bobSession)
                .mailbox(mailbox)
                .aclDiff(ACLDiff.computeDiff(MailboxACL.EMPTY, acl))
                .build()))
            .block();
    }

    @Test
    void shouldEnrichSeveralEntries() throws Exception {
        seedACL(bobInboxId, bobSession, new MailboxACL(
            new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read)),
            new Entry(EntryKey.createUserEntryKey("david"), new Rfc4314Rights(Read))));

        assertThat(mailboxManager.listRights(bobInboxId, bobSession).getEntries())
            .containsOnly(
                Map.entry(ALICE, new Rfc4314Rights(Lookup, Read)),
                Map.entry(DAVID, new Rfc4314Rights(Read)));
    }

    @Test
    void shouldNotLoopOnItsOwnUpdates() throws Exception {
        seedACL(bobInboxId, bobSession, new MailboxACL(new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read))));

        // The initial update, the addition of the enriched entry, then the removal of the local-part-only one: done upon
        // the event of the addition, and once more by the first execution
        assertThat(countingListener.count.get()).isBetween(3, 4);
    }

    @Test
    void shouldIgnoreMailboxesWhoseOwnerHasNoDomain() throws Exception {
        MailboxSession session = mailboxManager.createSystemSession(BOB_WITHOUT_DOMAIN);
        MailboxId inboxId = mailboxManager.createMailbox(MailboxPath.inbox(BOB_WITHOUT_DOMAIN), session).orElseThrow();

        seedACL(inboxId, session, new MailboxACL(new Entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read))));

        assertThat(mailboxManager.listRights(inboxId, session).getEntries())
            .containsOnly(Map.entry(ALICE_LOCAL_PART, new Rfc4314Rights(Lookup, Read)));
    }

    /**
     * Local-part-only ACL entries are refused by the mailbox manager when cross-domain sharing is disabled:
     * such legacy entries are seeded straight into the storage and the corresponding event is dispatched by hand.
     */
    private void seedACL(MailboxId mailboxId, MailboxSession session, MailboxACL acl) {
        MailboxMapper mapper = mailboxManager.getMapperFactory().getMailboxMapper(session);
        Mailbox mailbox = mapper.findMailboxById(mailboxId).block();

        mapper.setACL(mailbox, acl)
            .flatMap(aclDiff -> eventBus.dispatch(EventFactory.aclUpdated()
                    .randomEventId()
                    .mailboxSession(session)
                    .mailbox(mailbox)
                    .aclDiff(aclDiff)
                    .build(),
                new MailboxIdRegistrationKey(mailboxId)))
            .block();
    }
}
