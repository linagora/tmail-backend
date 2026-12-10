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

package com.linagora.tmail.quota;

import jakarta.inject.Inject;

import org.apache.james.task.TaskManager;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.tasks.TaskFromRequestRegistry;
import org.apache.james.webadmin.tasks.TaskRegistrationKey;
import org.apache.james.webadmin.utils.JsonTransformer;

import spark.Service;

/** {@code POST /quota/usage?action=report} reports the size usage of every user and team mailbox. */
public class MailUsageRoutes implements Routes {
    public static final String BASE_PATH = "/quota/usage";
    private static final TaskRegistrationKey REPORT = TaskRegistrationKey.of("report");

    private final MailUsageScan scan;
    private final TaskManager taskManager;
    private final JsonTransformer jsonTransformer;

    @Inject
    public MailUsageRoutes(MailUsageScan scan, TaskManager taskManager, JsonTransformer jsonTransformer) {
        this.scan = scan;
        this.taskManager = taskManager;
        this.jsonTransformer = jsonTransformer;
    }

    @Override
    public String getBasePath() {
        return BASE_PATH;
    }

    @Override
    public void define(Service service) {
        service.post(BASE_PATH, TaskFromRequestRegistry.builder()
            .parameterName("action")
            .register(REPORT, request -> new MailUsageReportTask(scan))
            .buildAsRoute(taskManager), jsonTransformer);
    }
}
