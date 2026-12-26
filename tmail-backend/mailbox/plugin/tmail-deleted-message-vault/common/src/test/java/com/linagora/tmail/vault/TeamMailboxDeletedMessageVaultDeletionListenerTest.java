/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                  *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package com.linagora.tmail.vault;

import static org.apache.james.vault.search.Query.ALL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.mail.Flags;

import org.apache.james.blob.api.BlobId;
import org.apache.james.blob.api.BlobStore;
import org.apache.james.blob.api.ObjectNotFoundException;
import org.apache.james.blob.api.PlainBlobId;
import org.apache.james.blob.memory.MemoryBlobStoreDAO;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageIdManager;
import org.apache.james.mailbox.SessionProvider;
import org.apache.james.mailbox.events.MailboxEvents.MessageContentDeletionEvent;
import org.apache.james.mailbox.inmemory.InMemoryId;
import org.apache.james.mailbox.inmemory.InMemoryMessageId;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.apache.james.server.blob.deduplication.BlobStoreFactory;
import org.apache.james.vault.DeletedMessage;
import org.apache.james.vault.DeletedMessageVault;
import org.apache.james.vault.VaultConfiguration;
import org.apache.james.vault.blob.BlobStoreDeletedMessageVault;
import org.apache.james.vault.blob.BucketNameGenerator;
import org.apache.james.vault.memory.metadata.MemoryDeletedMessageMetadataVault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.google.common.collect.ImmutableSet;
import com.linagora.tmail.team.TeamMailbox;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import scala.jdk.javaapi.OptionConverters;

class TeamMailboxDeletedMessageVaultDeletionListenerTest {
    private static final TeamMailbox TEAM_MAILBOX = OptionConverters.toJava(TeamMailbox.fromJava(Domain.of("domain.tld"), "marketing")).orElseThrow();
    private static final MessageId MESSAGE_ID = InMemoryMessageId.of(42);
    private static final String HEADER = "Subject: hello\r\nFrom: alice@domain.tld\r\nTo: marketing@domain.tld\r\n\r\n";
    private static final String BODY = "body of the message\r\n";

    private final PlainBlobId.Factory blobIdFactory = new PlainBlobId.Factory();
    private BlobStore blobStore;
    private DeletedMessageVault vault;
    private MessageIdManager messageIdManager;
    private BlobId headerBlobId;
    private BlobId bodyBlobId;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.systemUTC();
        MemoryBlobStoreDAO blobStoreDAO = new MemoryBlobStoreDAO();
        blobStore = BlobStoreFactory.builder()
            .blobStoreDAO(blobStoreDAO)
            .blobIdFactory(blobIdFactory)
            .defaultBucketName()
            .passthrough();
        vault = new BlobStoreDeletedMessageVault(new RecordingMetricFactory(), new MemoryDeletedMessageMetadataVault(),
            blobStore, blobStoreDAO, blobIdFactory, new BucketNameGenerator(clock), clock, VaultConfiguration.ENABLED_DEFAULT);
        messageIdManager = mock(MessageIdManager.class);

        headerBlobId = Mono.from(blobStore.save(blobStore.getDefaultBucketName(), HEADER.getBytes(StandardCharsets.UTF_8), BlobStore.StoragePolicy.LOW_COST)).block();
        bodyBlobId = Mono.from(blobStore.save(blobStore.getDefaultBucketName(), BODY.getBytes(StandardCharsets.UTF_8), BlobStore.StoragePolicy.LOW_COST)).block();
    }

    @Test
    void unreferencedTeamMailboxMessageShouldBeCopiedBeforeDeletingItsBlobsWhenAConcurrentCopyReferencesIt() {
        when(messageIdManager.accessibleMessagesReactive(any(), any())).thenReturn(Mono.just(ImmutableSet.of(MESSAGE_ID)));

        Mono.from(listener().reactiveEvent(unreferencedTeamMailboxEvent())).block();

        assertThat(vaultMessages(TEAM_MAILBOX.self())).containsExactly(MESSAGE_ID);
        assertThat(exists(headerBlobId)).isFalse();
        assertThat(exists(bodyBlobId)).isFalse();
    }

    private TeamMailboxDeletedMessageVaultDeletionListener listener() {
        SessionProvider sessionProvider = mock(SessionProvider.class);
        when(sessionProvider.createSystemSession(any())).thenReturn(mock(MailboxSession.class));
        return new TeamMailboxDeletedMessageVaultDeletionListener(blobIdFactory, vault, blobStore, Clock.systemUTC(),
            messageIdManager, sessionProvider);
    }

    private MessageContentDeletionEvent unreferencedTeamMailboxEvent() {
        return new MessageContentDeletionEvent(Event.EventId.random(), TEAM_MAILBOX.owner(), InMemoryId.of(18), MailboxACL.EMPTY, MESSAGE_ID,
            HEADER.length() + BODY.length(), Instant.parse("2026-12-15T08:00:00Z"), new Flags(), false,
            Optional.of(headerBlobId.asString()), Optional.empty(), bodyBlobId.asString(),
            Optional.of(TEAM_MAILBOX.inboxPath().asEscapedString()), false);
    }

    private boolean exists(BlobId blobId) {
        return Mono.from(blobStore.readBytes(blobStore.getDefaultBucketName(), blobId))
            .map(any -> true)
            .onErrorResume(ObjectNotFoundException.class, e -> Mono.just(false))
            .block();
    }

    private List<MessageId> vaultMessages(Username username) {
        return Flux.from(vault.search(username, ALL))
            .map(DeletedMessage::getMessageId)
            .collectList()
            .block();
    }
}
