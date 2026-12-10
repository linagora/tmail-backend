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

import org.apache.james.task.Task;
import org.apache.james.task.TaskManager;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.tasks.TaskFromRequestRegistry;
import org.apache.james.webadmin.tasks.TaskRegistrationKey;
import org.apache.james.webadmin.utils.JsonTransformer;

import spark.Request;
import spark.Service;

/**
 * {@code POST /rag?action=purge}: removes from OpenRAG the documents of every user whose {@code ai.rag.enabled}
 * setting is off.
 */
public class RagPurgeRoutes implements Routes {
    public static final String BASE_PATH = "/rag";
    private static final TaskRegistrationKey PURGE_REGISTRATION_KEY = TaskRegistrationKey.of("purge");

    private final RagUserDataPurger purger;
    private final TaskManager taskManager;
    private final JsonTransformer jsonTransformer;

    @Inject
    public RagPurgeRoutes(RagUserDataPurger purger, TaskManager taskManager, JsonTransformer jsonTransformer) {
        this.purger = purger;
        this.taskManager = taskManager;
        this.jsonTransformer = jsonTransformer;
    }

    @Override
    public String getBasePath() {
        return BASE_PATH;
    }

    @Override
    public void define(Service service) {
        service.post(BASE_PATH,
            TaskFromRequestRegistry.builder()
                .register(PURGE_REGISTRATION_KEY, this::purgeUsersWithRagDisabled)
                .buildAsRoute(taskManager),
            jsonTransformer);
    }

    private Task purgeUsersWithRagDisabled(Request request) {
        return RagPurgeTask.forUsersWithRagDisabled(purger);
    }
}
