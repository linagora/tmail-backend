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
 *******************************************************************/

package com.linagora.tmail.rag.listener;

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.events.EventListener;
import org.apache.james.events.Group;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.SessionProvider;
import org.apache.james.mailbox.events.MailboxEvents;
import org.apache.james.mailbox.model.Mailbox;
import org.apache.james.mailbox.model.MailboxId;
import org.apache.james.mailbox.store.MailboxSessionMapperFactory;
import org.apache.james.util.FunctionalUtils;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.james.jmap.settings.JmapSettings;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;
import com.linagora.tmail.rag.httpclient.OpenRagClient;
import com.linagora.tmail.rag.utils.DocumentId;
import com.linagora.tmail.rag.utils.Partition;

import reactor.core.publisher.Mono;

public class RagDeletionListener implements EventListener.ReactiveGroupEventListener {
    public static class RagDeletionListenerGroup extends Group {

    }

    public static final Group RAG_DELETION_LISTENER_GROUP = new RagDeletionListenerGroup();
    private static final Username ADMIN = Username.of("admin");
    private static final Logger LOGGER = LoggerFactory.getLogger(RagDeletionListener.class);

    private final MailboxSession session;
    private final JmapSettingsRepository jmapSettingsRepository;
    private final MailboxSessionMapperFactory mapperFactory;
    private final Partition.Factory partitionFactory;
    private final OpenRagClient openRagClient;

    @Inject
    public RagDeletionListener(JmapSettingsRepository jmapSettingsRepository,
                               SessionProvider sessionProvider,
                               MailboxSessionMapperFactory mapperFactory,
                               Partition.Factory partitionFactory,
                               OpenRagClient openRagClient) {
        this.session = sessionProvider.createSystemSession(ADMIN);
        this.jmapSettingsRepository = jmapSettingsRepository;
        this.mapperFactory = mapperFactory;
        this.partitionFactory = partitionFactory;
        this.openRagClient = openRagClient;
    }

    @Override
    public Group getDefaultGroup() {
        return RAG_DELETION_LISTENER_GROUP;
    }

    @Override
    public boolean isHandling(Event event) {
        return event instanceof MailboxEvents.MessageContentDeletionEvent;
    }

    @Override
    public Publisher<Void> reactiveEvent(Event event) {
        if (event instanceof MailboxEvents.MessageContentDeletionEvent contentDeletionEvent) {
            return aiRagSettingEnabled(contentDeletionEvent.getUsername())
                .flatMap(any -> partitionFactory.forUsername(contentDeletionEvent.getUsername()))
                .filterWhen(partition -> isUnreferencedInPartition(contentDeletionEvent, partition))
                .flatMap(any -> deleteRagDocument(contentDeletionEvent));
        }

        return Mono.empty();
    }

    private Mono<Boolean> isUnreferencedInPartition(MailboxEvents.MessageContentDeletionEvent contentDeletionEvent, Partition partition) {
        return mapperFactory.getMessageIdMapper(session)
            .findMailboxesReactive(contentDeletionEvent.messageId())
            .filter(mailboxId -> !mailboxId.equals(contentDeletionEvent.mailboxId()))
            .flatMap(this::retrieveMailboxUser)
            .distinct()
            .filterWhen(owner -> sharesPartition(owner, contentDeletionEvent.getUsername(), partition))
            .hasElements()
            .map(FunctionalUtils.negate());
    }

    private Mono<Boolean> sharesPartition(Username owner, Username deletingUser, Partition deletingUserPartition) {
        if (owner.equals(deletingUser)) {
            return Mono.just(true);
        }
        return partitionFactory.forUsername(owner)
            .map(deletingUserPartition::equals);
    }

    private Mono<Username> retrieveMailboxUser(MailboxId mailboxId) {
        return mapperFactory.getMailboxMapper(session)
            .findMailboxById(mailboxId)
            .map(Mailbox::getUser);
    }

    private Mono<Boolean> aiRagSettingEnabled(Username username) {
        return Mono.from(jmapSettingsRepository.get(username))
            .map(JmapSettings::aiRagEnable)
            .defaultIfEmpty(JmapSettings.AI_RAG_DISABLE_DEFAULT_VALUE())
            .filter(Boolean::booleanValue);
    }

    private Mono<Void> deleteRagDocument(MailboxEvents.MessageContentDeletionEvent contentDeletionEvent) {
        return partitionFactory.candidatesForUsername(contentDeletionEvent.getUsername())
            .flatMap(partition -> deleteRagDocument(contentDeletionEvent, partition))
            .then();
    }

    private Mono<Void> deleteRagDocument(MailboxEvents.MessageContentDeletionEvent contentDeletionEvent, Partition partition) {
        DocumentId documentId = new DocumentId(contentDeletionEvent.messageId());

        return openRagClient.deleteDocument(partition, documentId)
            .doOnSuccess(any -> LOGGER.debug("Deleted RAG document {} with partition {} for user {}",
                documentId.asString(), partition.partitionName(), contentDeletionEvent.getUsername().asString()))
            .doOnError(error -> LOGGER.error("Failed to delete RAG document {} with partition {} for user {}",
                documentId.asString(), partition.partitionName(), contentDeletionEvent.getUsername().asString(), error));
    }
}
