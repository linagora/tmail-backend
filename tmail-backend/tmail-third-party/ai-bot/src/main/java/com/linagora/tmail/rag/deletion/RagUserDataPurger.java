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

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.model.Mailbox;
import org.apache.james.mailbox.model.MailboxMetaData;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.mailbox.model.MessageRange;
import org.apache.james.mailbox.model.search.MailboxQuery;
import org.apache.james.user.api.UsersRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.james.jmap.settings.JmapSettings;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Removes from OpenRAG the documents of every message of the private mailboxes of a user.
 *
 * Documents can not be listed by owner in OpenRAG, hence the purge relies on the messages of the user: it must run
 * before their mailboxes are deleted.
 */
public class RagUserDataPurger {
    private static final Logger LOGGER = LoggerFactory.getLogger(RagUserDataPurger.class);
    private static final int MESSAGE_CONCURRENCY = 8;

    private final MailboxManager mailboxManager;
    private final RagDocumentDeleter ragDocumentDeleter;
    private final UsersRepository usersRepository;
    private final JmapSettingsRepository jmapSettingsRepository;

    @Inject
    public RagUserDataPurger(MailboxManager mailboxManager,
                             RagDocumentDeleter ragDocumentDeleter,
                             UsersRepository usersRepository,
                             JmapSettingsRepository jmapSettingsRepository) {
        this.mailboxManager = mailboxManager;
        this.ragDocumentDeleter = ragDocumentDeleter;
        this.usersRepository = usersRepository;
        this.jmapSettingsRepository = jmapSettingsRepository;
    }

    public Mono<Void> purgeUser(Username username, RagPurgeContext context) {
        MailboxSession session = mailboxManager.createSystemSession(username);
        return messageIds(session)
            .flatMap(messageId -> purgeMessage(username, messageId, context), MESSAGE_CONCURRENCY)
            .then(Mono.fromRunnable(context::incrementPurgedUsers))
            .doFinally(any -> mailboxManager.endProcessingRequest(session))
            .then();
    }

    public Mono<Void> purgeUsersWithRagDisabled(RagPurgeContext context) {
        return Flux.from(usersRepository.listReactive())
            .filterWhen(this::isRagDisabled)
            .concatMap(username -> purgeUser(username, context))
            .then();
    }

    private Flux<MessageId> messageIds(MailboxSession session) {
        return mailboxManager.search(MailboxQuery.privateMailboxesBuilder(session).build(), session)
            .map(MailboxMetaData::getId)
            .concatMap(mailboxId -> Mono.from(mailboxManager.getMailboxReactive(mailboxId, session)))
            .concatMap(messageManager -> listMessageIds(messageManager, session));
    }

    private Flux<MessageId> listMessageIds(MessageManager messageManager, MailboxSession session) {
        return Flux.from(messageManager.listMessagesMetadata(MessageRange.all(), session))
            .map(metadata -> metadata.getComposedMessageId().getMessageId());
    }

    private Mono<Void> purgeMessage(Username username, MessageId messageId, RagPurgeContext context) {
        return ragDocumentDeleter.delete(username, messageId, (Mailbox mailbox) -> !mailbox.getUser().equals(username))
            .then(Mono.fromRunnable(context::incrementPurgedMessages))
            .onErrorResume(error -> {
                LOGGER.error("Failed to purge the RAG document of message {} for user {}", messageId.serialize(), username.asString(), error);
                context.incrementFailedMessages();
                return Mono.empty();
            })
            .then();
    }

    private Mono<Boolean> isRagDisabled(Username username) {
        return Mono.from(jmapSettingsRepository.get(username))
            .map(JmapSettings::aiRagEnable)
            .defaultIfEmpty(JmapSettings.AI_RAG_DISABLE_DEFAULT_VALUE())
            .map(enabled -> !enabled);
    }
}
