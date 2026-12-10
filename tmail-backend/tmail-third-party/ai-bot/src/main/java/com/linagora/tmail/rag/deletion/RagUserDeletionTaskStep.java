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
import org.apache.james.user.api.DeleteUserDataTaskStep;
import org.reactivestreams.Publisher;

import reactor.core.publisher.Mono;

/**
 * Removes the user's documents from OpenRAG, whatever their {@code ai.rag.enabled} setting.
 *
 * Runs before the mailboxes are deleted (priority 5): the documents to remove are found from the user's messages.
 */
public class RagUserDeletionTaskStep implements DeleteUserDataTaskStep {
    public static final StepName STEP_NAME = new StepName("RagUserDeletionTaskStep");
    private static final int PRIORITY = 4;

    private final RagUserDataPurger purger;

    @Inject
    public RagUserDeletionTaskStep(RagUserDataPurger purger) {
        this.purger = purger;
    }

    @Override
    public StepName name() {
        return STEP_NAME;
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public Publisher<Void> deleteUserData(Username username) {
        RagPurgeContext context = new RagPurgeContext();
        return purger.purgeUser(username, context)
            .then(Mono.defer(() -> failOnPurgeFailures(username, context.snapshot())));
    }

    private Mono<Void> failOnPurgeFailures(Username username, RagPurgeContext.Snapshot snapshot) {
        if (snapshot.hasFailures()) {
            return Mono.error(new RuntimeException("Failed to remove %d RAG documents of %s"
                .formatted(snapshot.failedMessageCount(), username.asString())));
        }
        return Mono.empty();
    }
}
