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
import org.apache.james.task.TaskManager;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.james.jmap.settings.JmapSettings;
import com.linagora.tmail.james.jmap.settings.JmapSettingsUpdateListener;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Withdrawing the consent to the AI RAG feature stops its processing: turning {@code ai.rag.enabled} off submits a
 * task removing the user's documents from OpenRAG.
 */
public class RagOptOutListener implements JmapSettingsUpdateListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(RagOptOutListener.class);

    private final TaskManager taskManager;
    private final RagUserDataPurger purger;

    @Inject
    public RagOptOutListener(TaskManager taskManager, RagUserDataPurger purger) {
        this.taskManager = taskManager;
        this.purger = purger;
    }

    @Override
    public Publisher<Void> onUpdate(Username username, JmapSettings before, JmapSettings after) {
        if (isOptOut(before, after)) {
            return Mono.fromCallable(() -> taskManager.submit(RagPurgeTask.forUser(purger, username)))
                .subscribeOn(Schedulers.boundedElastic())
                .doOnNext(taskId -> LOGGER.info("{} turned AI RAG off: submitted task {} removing their RAG documents",
                    username.asString(), taskId.asString()))
                .then();
        }
        return Mono.empty();
    }

    private boolean isOptOut(JmapSettings before, JmapSettings after) {
        return before.aiRagEnable() && !after.aiRagEnable();
    }
}
