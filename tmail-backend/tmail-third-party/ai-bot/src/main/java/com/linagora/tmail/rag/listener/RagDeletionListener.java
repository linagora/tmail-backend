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

import org.apache.james.events.Event;
import org.apache.james.events.EventListener;
import org.apache.james.events.Group;
import org.apache.james.mailbox.events.MailboxEvents;
import org.apache.james.mailbox.model.Mailbox;
import org.reactivestreams.Publisher;

import com.linagora.tmail.rag.deletion.RagDocumentDeleter;

import reactor.core.publisher.Mono;

/**
 * Removes the OpenRAG document of a deleted message, whatever the current {@code ai.rag.enabled} setting of the user:
 * the user may have indexed the message before opting out. Deleting a document that does not exist is a no-op.
 */
public class RagDeletionListener implements EventListener.ReactiveGroupEventListener {
    public static class RagDeletionListenerGroup extends Group {

    }

    public static final Group RAG_DELETION_LISTENER_GROUP = new RagDeletionListenerGroup();

    private final RagDocumentDeleter ragDocumentDeleter;

    @Inject
    public RagDeletionListener(RagDocumentDeleter ragDocumentDeleter) {
        this.ragDocumentDeleter = ragDocumentDeleter;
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
            return ragDocumentDeleter.delete(contentDeletionEvent.getUsername(), contentDeletionEvent.messageId(),
                (Mailbox mailbox) -> !contentDeletionEvent.mailboxId().equals(mailbox.getMailboxId()));
        }

        return Mono.empty();
    }
}
