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

package com.linagora.tmail.rag.deletion;

import java.util.List;
import java.util.function.Predicate;

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.SessionProvider;
import org.apache.james.mailbox.exception.MailboxNotFoundException;
import org.apache.james.mailbox.model.Mailbox;
import org.apache.james.mailbox.model.MailboxId;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.mailbox.store.MailboxSessionMapperFactory;
import org.apache.james.util.FunctionalUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.rag.httpclient.OpenRagClient;
import com.linagora.tmail.rag.utils.DocumentId;
import com.linagora.tmail.rag.utils.Partition;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Removes the OpenRAG document of a message from the partitions of a user, regardless of their AI settings.
 *
 * A partition may be shared (Twake Workplace partitions): the document is kept in a partition where another mailbox
 * still holds the message for a user of that partition.
 */
public class RagDocumentDeleter {
    private static final Username ADMIN = Username.of("admin");
    private static final Logger LOGGER = LoggerFactory.getLogger(RagDocumentDeleter.class);

    private final MailboxSession session;
    private final MailboxSessionMapperFactory mapperFactory;
    private final Partition.Factory partitionFactory;
    private final OpenRagClient openRagClient;

    @Inject
    public RagDocumentDeleter(SessionProvider sessionProvider,
                              MailboxSessionMapperFactory mapperFactory,
                              Partition.Factory partitionFactory,
                              OpenRagClient openRagClient) {
        this.session = sessionProvider.createSystemSession(ADMIN);
        this.mapperFactory = mapperFactory;
        this.partitionFactory = partitionFactory;
        this.openRagClient = openRagClient;
    }

    /**
     * @param remainingReference tells which mailboxes still holding the message keep referencing it
     */
    public Mono<Void> delete(Username username, MessageId messageId, Predicate<Mailbox> remainingReference) {
        return remainingReferenceOwners(messageId, remainingReference)
            .flatMapMany(owners -> partitionFactory.candidatesForUsername(username)
                .filterWhen(partition -> isUnreferencedInPartition(owners, username, partition)))
            .concatMap(partition -> deleteDocument(username, new DocumentId(messageId), partition))
            .then();
    }

    private Mono<List<Username>> remainingReferenceOwners(MessageId messageId, Predicate<Mailbox> remainingReference) {
        return mapperFactory.getMessageIdMapper(session)
            .findMailboxesReactive(messageId)
            .concatMap(this::retrieveMailbox)
            .filter(remainingReference)
            .map(Mailbox::getUser)
            .distinct()
            .collectList();
    }

    private Mono<Mailbox> retrieveMailbox(MailboxId mailboxId) {
        return mapperFactory.getMailboxMapper(session)
            .findMailboxById(mailboxId)
            .onErrorResume(MailboxNotFoundException.class, deletedMailbox -> Mono.empty());
    }

    private Mono<Boolean> isUnreferencedInPartition(List<Username> owners, Username username, Partition partition) {
        return Flux.fromIterable(owners)
            .filterWhen(owner -> sharesPartition(owner, username, partition))
            .hasElements()
            .map(FunctionalUtils.negate());
    }

    private Mono<Boolean> sharesPartition(Username owner, Username username, Partition partition) {
        if (owner.equals(username)) {
            return Mono.just(true);
        }
        return partitionFactory.candidatesForUsername(owner)
            .any(partition::equals);
    }

    private Mono<Void> deleteDocument(Username username, DocumentId documentId, Partition partition) {
        return openRagClient.deleteDocument(partition, documentId)
            .doOnSuccess(any -> LOGGER.debug("Deleted RAG document {} with partition {} for user {}",
                documentId.asString(), partition.partitionName(), username.asString()))
            .doOnError(error -> LOGGER.error("Failed to delete RAG document {} with partition {} for user {}",
                documentId.asString(), partition.partitionName(), username.asString(), error));
    }
}
