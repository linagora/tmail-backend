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

import static org.apache.james.util.ReactorUtils.DEFAULT_CONCURRENCY;

import java.time.Duration;

import jakarta.inject.Inject;

import org.apache.james.blob.api.BlobStoreDAO;
import org.apache.james.blob.api.BucketName;
import org.apache.james.blob.api.ObjectNotFoundException;
import org.apache.james.core.Username;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.vault.DeletedMessage;
import org.apache.james.vault.metadata.DeletedMessageMetadataVault;
import org.apache.james.vault.metadata.DeletedMessageWithStorageInformation;
import org.apache.james.vault.metadata.StorageInformation;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxCallback;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

/**
 * The vault entries of a team mailbox are stored under its address (see {@link TeamMailboxDeletedMessageVaultDeletionListener}):
 * upon renaming they follow the team mailbox, so that the next holder of the old address can not restore them.
 *
 * <p>Only the metadata change owner: the stored messages are neither read nor copied, and keep their retention.
 */
public class TeamMailboxDeletedMessageVaultCallback implements TeamMailboxCallback {
    private static final Logger LOGGER = LoggerFactory.getLogger(TeamMailboxDeletedMessageVaultCallback.class);
    private static final Retry REMOVE_RETRY = Retry.backoff(5, Duration.ofMillis(100));

    private final DeletedMessageMetadataVault metadataVault;
    private final BlobStoreDAO blobStoreDAO;

    @Inject
    public TeamMailboxDeletedMessageVaultCallback(DeletedMessageMetadataVault metadataVault, BlobStoreDAO blobStoreDAO) {
        this.metadataVault = metadataVault;
        this.blobStoreDAO = blobStoreDAO;
    }

    @Override
    public Publisher<Void> teamMailboxAdded(TeamMailbox teamMailbox) {
        return Mono.empty();
    }

    // The entries are kept: they allow restoring the messages of a team mailbox deleted by mistake, once created again
    @Override
    public Publisher<Void> teamMailboxRemoved(TeamMailbox teamMailbox) {
        return Mono.empty();
    }

    // The folders are already renamed: a failure is logged, failing would skip the other entries and the steps of the renaming
    // that follow
    @Override
    public Publisher<Void> teamMailboxRenamed(TeamMailbox from, TeamMailbox to) {
        return Flux.from(metadataVault.listRelatedBuckets())
            .concatMap(bucketName -> changeOwner(bucketName, from.self(), to.self()))
            .then()
            .onErrorResume(e -> {
                LOGGER.error("Failed to list the vault of {} to move it to {}: its deleted messages can still be restored by the holder of the former address",
                    from.asString(), to.asString(), e);
                return Mono.empty();
            });
    }

    private Mono<Void> changeOwner(BucketName bucketName, Username from, Username to) {
        return Flux.from(metadataVault.listMessages(bucketName, from))
            .flatMap(message -> changeOwner(message, from, to), DEFAULT_CONCURRENCY)
            .then()
            .onErrorResume(e -> {
                LOGGER.error("Failed to list the bucket {} of the vault of {} to move it to {}: its deleted messages can still be restored by the holder of the former address",
                    bucketName.asString(), from.asString(), to.asString(), e);
                return Mono.empty();
            });
    }

    private Mono<Void> changeOwner(DeletedMessageWithStorageInformation message, Username from, Username to) {
        MessageId messageId = message.getDeletedMessage().getMessageId();

        return removeFormerEntry(message, to)
            .then(Mono.defer(() -> Mono.from(metadataVault.store(withOwner(message, to)))))
            .then(Mono.defer(() -> Mono.from(metadataVault.remove(message.getStorageInformation().getBucketName(), from, messageId)))
                // Both addresses reference the same content until then: deleting it through one would break the other
                .retryWhen(REMOVE_RETRY))
            .onErrorResume(e -> {
                LOGGER.error("Failed to move the deleted message {} from the vault of {} to the vault of {}: it can still be restored by the holder of the former address",
                    messageId.serialize(), from.asString(), to.asString(), e);
                return Mono.empty();
            });
    }

    // The new address may already hold the message: replaced rather than trusted, as a store that failed half way leaves
    // storage information without searchable metadata. Its content is deleted unless it is the one being moved: without
    // metadata it would never expire.
    private Mono<Void> removeFormerEntry(DeletedMessageWithStorageInformation message, Username owner) {
        MessageId messageId = message.getDeletedMessage().getMessageId();

        return Mono.from(metadataVault.retrieveStorageInformation(owner, messageId))
            .flatMap(former -> deleteContentUnlessShared(former, message.getStorageInformation())
                .then(Mono.defer(() -> Mono.from(metadataVault.remove(former.getBucketName(), owner, messageId)))));
    }

    private Mono<Void> deleteContentUnlessShared(StorageInformation former, StorageInformation moved) {
        if (former.getBucketName().equals(moved.getBucketName())
            && former.getBlobId().asString().equals(moved.getBlobId().asString())) {
            return Mono.empty();
        }
        return Mono.from(blobStoreDAO.delete(former.getBucketName(), former.getBlobId()))
            .onErrorResume(ObjectNotFoundException.class, e -> Mono.empty());
    }

    private DeletedMessageWithStorageInformation withOwner(DeletedMessageWithStorageInformation message, Username owner) {
        DeletedMessage deletedMessage = message.getDeletedMessage();

        return new DeletedMessageWithStorageInformation(
            DeletedMessage.builder()
                .messageId(deletedMessage.getMessageId())
                .originMailboxes(deletedMessage.getOriginMailboxes())
                .user(owner)
                .deliveryDate(deletedMessage.getDeliveryDate())
                .deletionDate(deletedMessage.getDeletionDate())
                .sender(deletedMessage.getSender())
                .recipients(deletedMessage.getRecipients())
                .hasAttachment(deletedMessage.hasAttachment())
                .size(deletedMessage.getSize())
                .subject(deletedMessage.getSubject())
                .build(),
            message.getStorageInformation());
    }
}
