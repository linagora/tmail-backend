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

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.apache.james.core.Username;
import org.apache.james.task.Task;
import org.apache.james.task.TaskExecutionDetails;
import org.apache.james.task.TaskType;

import com.google.common.annotations.VisibleForTesting;

import reactor.core.publisher.Mono;

/**
 * Removes documents from OpenRAG: the ones of {@code username} when given, otherwise the ones of every user
 * whose {@code ai.rag.enabled} setting is off.
 */
public class RagPurgeTask implements Task {
    public static final TaskType TASK_TYPE = TaskType.of("RagPurgeTask");

    public record AdditionalInformation(Instant timestamp,
                                        Optional<String> username,
                                        long purgedUserCount,
                                        long purgedMessageCount,
                                        long failedMessageCount) implements TaskExecutionDetails.AdditionalInformation {
        static AdditionalInformation from(RagPurgeTask task) {
            RagPurgeContext.Snapshot snapshot = task.context.snapshot();
            return new AdditionalInformation(Clock.systemUTC().instant(),
                task.username.map(Username::asString),
                snapshot.purgedUserCount(),
                snapshot.purgedMessageCount(),
                snapshot.failedMessageCount());
        }
    }

    public static RagPurgeTask forUser(RagUserDataPurger purger, Username username) {
        return new RagPurgeTask(purger, Optional.of(username));
    }

    public static RagPurgeTask forUsersWithRagDisabled(RagUserDataPurger purger) {
        return new RagPurgeTask(purger, Optional.empty());
    }

    private final RagUserDataPurger purger;
    private final Optional<Username> username;
    private final RagPurgeContext context;

    public RagPurgeTask(RagUserDataPurger purger, Optional<Username> username) {
        this.purger = purger;
        this.username = username;
        this.context = new RagPurgeContext();
    }

    @Override
    public Result run() {
        return purge()
            .then(Mono.fromSupplier(() -> context.snapshot().hasFailures() ? Result.PARTIAL : Result.COMPLETED))
            .block();
    }

    private Mono<Void> purge() {
        return username.map(user -> purger.purgeUser(user, context))
            .orElseGet(() -> purger.purgeUsersWithRagDisabled(context));
    }

    @Override
    public TaskType type() {
        return TASK_TYPE;
    }

    @Override
    public Optional<TaskExecutionDetails.AdditionalInformation> details() {
        return Optional.of(AdditionalInformation.from(this));
    }

    public Optional<Username> getUsername() {
        return username;
    }

    @VisibleForTesting
    public RagPurgeContext.Snapshot snapshot() {
        return context.snapshot();
    }
}
