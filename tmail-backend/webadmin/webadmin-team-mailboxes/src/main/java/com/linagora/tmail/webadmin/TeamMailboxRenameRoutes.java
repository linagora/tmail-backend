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

package com.linagora.tmail.webadmin;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.mailbox.exception.MailboxNameException;
import org.apache.james.webadmin.Constants;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.utils.ErrorResponder;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.apache.james.webadmin.utils.Responses;
import org.eclipse.jetty.http.HttpStatus;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxName;
import com.linagora.tmail.team.TeamMailboxNameConflictException;
import com.linagora.tmail.team.TeamMailboxNotFoundException;

import spark.Request;
import spark.Route;
import spark.Service;

public class TeamMailboxRenameRoutes implements Routes {
    private static final String TEAM_MAILBOX_DOMAIN_PARAM = ":dom";
    private static final String TEAM_MAILBOX_NAME_PARAM = ":name";
    private static final String NEW_TEAM_MAILBOX_NAME_PARAM = ":newName";
    public static final String RENAME_PATH = TeamMailboxManagementRoutes.BASE_PATH + Constants.SEPARATOR + TEAM_MAILBOX_NAME_PARAM
        + Constants.SEPARATOR + "rename" + Constants.SEPARATOR + NEW_TEAM_MAILBOX_NAME_PARAM;

    private final TeamMailboxRenameService teamMailboxRenameService;
    private final JsonTransformer jsonTransformer;

    @Inject
    public TeamMailboxRenameRoutes(TeamMailboxRenameService teamMailboxRenameService, JsonTransformer jsonTransformer) {
        this.teamMailboxRenameService = teamMailboxRenameService;
        this.jsonTransformer = jsonTransformer;
    }

    @Override
    public String getBasePath() {
        return TeamMailboxManagementRoutes.BASE_PATH;
    }

    @Override
    public void define(Service service) {
        service.post(RENAME_PATH, renameTeamMailbox(), jsonTransformer);
    }

    public Route renameTeamMailbox() {
        return (request, response) -> {
            Domain domain = Domain.of(request.params(TEAM_MAILBOX_DOMAIN_PARAM));
            TeamMailbox from = new TeamMailbox(domain, extractName(request, TEAM_MAILBOX_NAME_PARAM));
            TeamMailbox to = new TeamMailbox(domain, extractName(request, NEW_TEAM_MAILBOX_NAME_PARAM));

            teamMailboxRenameService.rename(from, to)
                .onErrorMap(TeamMailboxNotFoundException.class, e -> ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested team mailbox does not exists")
                    .cause(e)
                    .haltError())
                .onErrorMap(TeamMailboxNameConflictException.class, e -> ErrorResponder.builder()
                    .statusCode(HttpStatus.CONFLICT_409)
                    .type(ErrorResponder.ErrorType.WRONG_STATE)
                    .message(e.getMessage())
                    .haltError())
                .onErrorMap(MailboxNameException.class, e -> ErrorResponder.builder()
                    .statusCode(HttpStatus.BAD_REQUEST_400)
                    .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                    .message("Attempt to rename to an invalid team mailbox")
                    .cause(e)
                    .haltError())
                .block();
            return Responses.returnNoContent(response);
        };
    }

    private TeamMailboxName extractName(Request request, String param) {
        return TeamMailboxName.fromString(request.params(param))
            .fold(e -> {
                throw e;
            }, name -> name);
    }
}
