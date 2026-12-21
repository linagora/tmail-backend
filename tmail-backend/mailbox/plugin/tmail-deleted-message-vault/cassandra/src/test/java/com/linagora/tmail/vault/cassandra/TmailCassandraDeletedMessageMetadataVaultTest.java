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

package com.linagora.tmail.vault.cassandra;

import static org.apache.james.backends.cassandra.Scenario.Builder.fail;
import static org.apache.james.vault.metadata.DeletedMessageMetadataDataDefinition.MODULE;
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

import org.apache.james.backends.cassandra.CassandraCluster;
import org.apache.james.backends.cassandra.CassandraClusterExtension;
import org.apache.james.blob.api.BlobId;
import org.apache.james.blob.api.BlobStore;
import org.apache.james.blob.api.BucketName;
import org.apache.james.blob.api.ObjectNotFoundException;
import org.apache.james.blob.api.PlainBlobId;
import org.apache.james.blob.memory.MemoryBlobStoreDAO;
import org.apache.james.core.Username;
import org.apache.james.domainlist.api.DomainList;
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
import org.apache.james.user.memory.MemoryUsersRepository;
import org.apache.james.vault.DeletedMessage;
import org.apache.james.vault.DeletedMessageVaultDeletionListener;
import org.apache.james.vault.VaultConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.common.collect.ImmutableSet;
import com.linagora.tmail.vault.blob.BucketNameGenerator;
import com.linagora.tmail.vault.blob.TmailBlobStoreDeletedMessageVault;
import com.linagora.tmail.vault.dto.TmailDeletedMessageWithStorageInformationConverter;
import com.linagora.tmail.vault.metadata.TmailMetadataSerializer;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class TmailCassandraDeletedMessageMetadataVaultTest {
    @RegisterExtension
    static CassandraClusterExtension cassandraCluster = new CassandraClusterExtension(MODULE);

    private static final Username BOB = Username.of("bob@domain.tld");
    private static final MessageId MESSAGE_ID = InMemoryMessageId.of(42);
    private static final String HEADER = "Subject: hello\r\nFrom: alice@domain.tld\r\nTo: bob@domain.tld\r\n\r\n";
    private static final String BODY = "body of the message\r\n";
    private static final String INSERT_METADATA = "INSERT INTO deletedmessagemetadata (bucketname,owner,messageid,payload)";

    private final PlainBlobId.Factory blobIdFactory = new PlainBlobId.Factory();
    private TmailBlobStoreDeletedMessageVault vault;
    private MemoryBlobStoreDAO vaultBlobStoreDAO;
    private TmailStorageInformationDAO storageInformationDAO;
    private BlobStore mailboxBlobStore;
    private DeletedMessageVaultDeletionListener listener;
    private BlobId headerBlobId;
    private BlobId bodyBlobId;

    @BeforeEach
    void setUp(CassandraCluster cassandra) throws Exception {
        InMemoryMessageId.Factory messageIdFactory = new InMemoryMessageId.Factory();
        TmailMetadataSerializer metadataSerializer = new TmailMetadataSerializer(
            new TmailDeletedMessageWithStorageInformationConverter(messageIdFactory, new InMemoryId.Factory()));
        storageInformationDAO = new TmailStorageInformationDAO(cassandra.getConf());
        TmailCassandraDeletedMessageMetadataVault metadataVault = new TmailCassandraDeletedMessageMetadataVault(
            new TmailMetadataDAO(cassandra.getConf(), messageIdFactory, metadataSerializer),
            storageInformationDAO,
            new TmailUserPerBucketDAO(cassandra.getConf()));

        DomainList domainList = mock(DomainList.class);
        when(domainList.containsDomain(any())).thenReturn(true);
        MemoryUsersRepository usersRepository = MemoryUsersRepository.withVirtualHosting(domainList);
        usersRepository.addUser(BOB, "secret");

        Clock clock = Clock.systemUTC();
        vaultBlobStoreDAO = new MemoryBlobStoreDAO();
        vault = new TmailBlobStoreDeletedMessageVault(new RecordingMetricFactory(), metadataVault, vaultBlobStoreDAO,
            new BucketNameGenerator(clock), clock, VaultConfiguration.ENABLED_DEFAULT, usersRepository);

        mailboxBlobStore = BlobStoreFactory.builder()
            .blobStoreDAO(new MemoryBlobStoreDAO())
            .blobIdFactory(blobIdFactory)
            .defaultBucketName()
            .passthrough();
        headerBlobId = Mono.from(mailboxBlobStore.save(mailboxBlobStore.getDefaultBucketName(), HEADER.getBytes(StandardCharsets.UTF_8), BlobStore.StoragePolicy.LOW_COST)).block();
        bodyBlobId = Mono.from(mailboxBlobStore.save(mailboxBlobStore.getDefaultBucketName(), BODY.getBytes(StandardCharsets.UTF_8), BlobStore.StoragePolicy.LOW_COST)).block();

        MessageIdManager messageIdManager = mock(MessageIdManager.class);
        when(messageIdManager.accessibleMessagesReactive(any(), any())).thenReturn(Mono.just(ImmutableSet.of()));
        SessionProvider sessionProvider = mock(SessionProvider.class);
        when(sessionProvider.createSystemSession(any())).thenReturn(mock(MailboxSession.class));
        listener = new DeletedMessageVaultDeletionListener(blobIdFactory, vault, mailboxBlobStore, clock, messageIdManager, sessionProvider);
    }

    @Test
    void unreferencedMessageShouldStaySearchableWhenItsMetadataWriteFailsOnce(CassandraCluster cassandra) {
        cassandra.getConf()
            .registerScenario(fail()
                .times(1)
                .whenQueryStartsWith(INSERT_METADATA));

        try {
            Mono.from(listener.reactiveEvent(unreferencedEvent())).block();
        } catch (Exception e) {
            // the event bus retries the event
        }
        Mono.from(listener.reactiveEvent(unreferencedEvent())).block();

        assertThat(vaultMessages()).containsExactly(MESSAGE_ID);
        assertThat(exists(headerBlobId)).isFalse();
        assertThat(exists(bodyBlobId)).isFalse();
    }

    @Test
    void containsShouldBeFalseWhenTheMetadataWriteFailed(CassandraCluster cassandra) {
        cassandra.getConf()
            .registerScenario(fail()
                .times(1)
                .whenQueryStartsWith(INSERT_METADATA));

        try {
            Mono.from(listener.reactiveEvent(unreferencedEvent())).block();
        } catch (Exception e) {
            // ignored
        }

        assertThat(Mono.from(vault.contains(BOB, MESSAGE_ID)).block()).isFalse();
    }

    @Test
    void vaultDeletionShouldDeleteTheBlobAndTheStorageInformationOfAHalfWrittenEntry(CassandraCluster cassandra) {
        cassandra.getConf()
            .registerScenario(fail()
                .times(1)
                .whenQueryStartsWith(INSERT_METADATA));
        try {
            Mono.from(listener.reactiveEvent(unreferencedEvent())).block();
        } catch (Exception e) {
            // ignored
        }

        Mono.from(vault.delete(BOB, MESSAGE_ID)).block();

        assertThat(storageInformationDAO.retrieveStorageInformation(BOB, MESSAGE_ID).blockOptional()).isEmpty();
        assertThat(Flux.from(vaultBlobStoreDAO.listBlobs(BucketName.of("tmail-deleted-message-vault"))).collectList().block()).isEmpty();
    }

    private MessageContentDeletionEvent unreferencedEvent() {
        return new MessageContentDeletionEvent(Event.EventId.random(), BOB, InMemoryId.of(18), MailboxACL.EMPTY, MESSAGE_ID,
            HEADER.length() + BODY.length(), Instant.parse("2026-12-15T08:00:00Z"), new Flags(), false,
            Optional.of(headerBlobId.asString()), Optional.empty(), bodyBlobId.asString(), Optional.empty(), false);
    }

    private boolean exists(BlobId blobId) {
        return Mono.from(mailboxBlobStore.readBytes(mailboxBlobStore.getDefaultBucketName(), blobId))
            .map(any -> true)
            .onErrorResume(ObjectNotFoundException.class, e -> Mono.just(false))
            .block();
    }

    private List<MessageId> vaultMessages() {
        return Flux.from(vault.search(BOB, ALL))
            .map(DeletedMessage::getMessageId)
            .collectList()
            .block();
    }
}
