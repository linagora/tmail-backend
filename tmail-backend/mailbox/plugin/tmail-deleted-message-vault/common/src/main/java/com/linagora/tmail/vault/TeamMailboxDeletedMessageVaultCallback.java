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

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.vault.DeletedMessage;
import org.apache.james.vault.metadata.DeletedMessageMetadataVault;
import org.apache.james.vault.metadata.DeletedMessageWithStorageInformation;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxCallback;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The vault entries of a team mailbox are stored under its address (see {@link TeamMailboxDeletedMessageVaultDeletionListener}):
 * upon renaming they follow the team mailbox, so that the next holder of the old address can not restore them.
 *
 * <p>Only the metadata change owner: the stored messages are neither read nor copied, and keep their retention.
 */
public class TeamMailboxDeletedMessageVaultCallback implements TeamMailboxCallback {
    private static final Logger LOGGER = LoggerFactory.getLogger(TeamMailboxDeletedMessageVaultCallback.class);

    private final DeletedMessageMetadataVault metadataVault;

    @Inject
    public TeamMailboxDeletedMessageVaultCallback(DeletedMessageMetadataVault metadataVault) {
        this.metadataVault = metadataVault;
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

    @Override
    public Publisher<Void> teamMailboxRenamed(TeamMailbox from, TeamMailbox to) {
        return Flux.from(metadataVault.listRelatedBuckets())
            .concatMap(bucketName -> metadataVault.listMessages(bucketName, from.self()))
            .concatMap(message -> changeOwner(message, from.self(), to.self()))
            .then();
    }

    // The folders are already renamed: failing would skip the other entries, and the steps of the renaming that follow
    private Mono<Void> changeOwner(DeletedMessageWithStorageInformation message, Username from, Username to) {
        MessageId messageId = message.getDeletedMessage().getMessageId();

        return storeUnlessPresent(withOwner(message, to))
            .then(Mono.defer(() -> Mono.from(metadataVault.remove(message.getStorageInformation().getBucketName(), from, messageId))))
            .onErrorResume(e -> {
                LOGGER.error("Failed to move the deleted message {} from the vault of {} to the vault of {}: it can still be restored by the holder of the former address",
                    messageId.serialize(), from.asString(), to.asString(), e);
                return Mono.empty();
            });
    }

    private Mono<Void> storeUnlessPresent(DeletedMessageWithStorageInformation message) {
        DeletedMessage deletedMessage = message.getDeletedMessage();

        return Mono.from(metadataVault.retrieveStorageInformation(deletedMessage.getOwner(), deletedMessage.getMessageId()))
            .hasElement()
            .filter(alreadyPresent -> !alreadyPresent)
            .flatMap(absent -> Mono.from(metadataVault.store(message)));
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
