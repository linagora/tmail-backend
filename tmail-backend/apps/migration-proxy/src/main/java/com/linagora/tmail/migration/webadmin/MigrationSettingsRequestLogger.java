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

package com.linagora.tmail.migration.webadmin;

import static org.apache.james.webadmin.Constants.SEPARATOR;
import static org.apache.james.webadmin.authentication.AuthenticationFilter.LOGIN;
import static org.apache.james.webadmin.mdc.LoggingRequestFilter.ENDPOINT;
import static org.apache.james.webadmin.mdc.LoggingRequestFilter.IP;
import static org.apache.james.webadmin.mdc.LoggingRequestFilter.LOGGER;
import static org.apache.james.webadmin.mdc.LoggingRequestFilter.METHOD;
import static org.apache.james.webadmin.mdc.LoggingRequestFilter.REQUEST_ID;

import org.apache.james.util.MDCStructuredLogger;
import org.apache.james.webadmin.mdc.RequestId;
import org.apache.james.webadmin.mdc.RequestLogger;

import spark.Request;

/**
 * Logs the migration settings requests without their body, which holds the password of the SMTP relay. The query
 * parameters are left out too: reading them consumes a body sent as a form, the default of {@code curl -d}.
 */
public class MigrationSettingsRequestLogger implements RequestLogger {
    @Override
    public boolean applies(Request request) {
        return request.uri().contains(SEPARATOR + MigrationSettingsRoutes.MIGRATION_SETTINGS);
    }

    @Override
    public void log(Request request, RequestId requestId) {
        readFormBody(request);
        MDCStructuredLogger.forLogger(LOGGER)
            .field(REQUEST_ID, requestId.asString())
            .field(IP, request.ip())
            .field(ENDPOINT, request.url())
            .field(METHOD, request.requestMethod())
            .field(LOGIN, request.attribute(LOGIN))
            .log(logger -> logger.info("WebAdmin request received: migration settings request"));
    }

    // When no route reads a form body, James parses it as query parameters and logs it, password included
    private void readFormBody(Request request) {
        request.body();
    }
}
