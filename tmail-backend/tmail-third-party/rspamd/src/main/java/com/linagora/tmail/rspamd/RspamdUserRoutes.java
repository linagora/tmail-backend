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

package com.linagora.tmail.rspamd;

import static org.apache.james.webadmin.Constants.SEPARATOR;

import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.apache.james.user.api.UsersRepository;
import org.apache.james.user.api.UsersRepositoryException;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.utils.ErrorResponder;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.eclipse.jetty.http.HttpStatus;

import spark.Request;
import spark.Service;

/**
 * The anti-spam state of a user as Rspamd holds it, read through the tmail controller plugin of Rspamd.
 * Each kind of information has its own section, so that more can be added.
 */
public class RspamdUserRoutes implements Routes {
    public record BayesDTO(long learnedSpam, long learnedHam, Optional<Integer> minLearns, boolean active) {
        static BayesDTO from(BayesStatistics statistics) {
            return new BayesDTO(statistics.learnedSpam(), statistics.learnedHam(), statistics.minLearns(), statistics.active());
        }
    }

    public record UserDTO(String user, BayesDTO bayes) {
    }

    static final String BASE_PATH = SEPARATOR + "rspamd" + SEPARATOR + "users";
    private static final String USER_PARAM = ":username";
    static final String USER_PATH = BASE_PATH + SEPARATOR + USER_PARAM;

    private final RspamdPluginClient client;
    private final UsersRepository usersRepository;
    private final JsonTransformer jsonTransformer;

    @Inject
    public RspamdUserRoutes(RspamdPluginClient client, UsersRepository usersRepository, JsonTransformer jsonTransformer) {
        this.client = client;
        this.usersRepository = usersRepository;
        this.jsonTransformer = jsonTransformer;
    }

    @Override
    public String getBasePath() {
        return BASE_PATH;
    }

    @Override
    public void define(Service service) {
        service.get(USER_PATH, (req, res) -> getUser(req), jsonTransformer);
    }

    private UserDTO getUser(Request request) throws UsersRepositoryException {
        Username username = extractUsername(request);
        if (!usersRepository.contains(username)) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.NOT_FOUND_404)
                .type(ErrorResponder.ErrorType.NOT_FOUND)
                .message("User '%s' does not exist", username.asString())
                .haltError();
        }

        try {
            BayesStatistics bayes = client.bayes(username).block();
            return new UserDTO(username.asString(), BayesDTO.from(bayes));
        } catch (RspamdPluginClient.PluginNotInstalledException | RspamdPluginClient.PerUserBayesDisabledException e) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.SERVICE_UNAVAILABLE_503)
                .type(ErrorResponder.ErrorType.SERVER_ERROR)
                .message(e.getMessage())
                .haltError();
        }
    }

    private Username extractUsername(Request request) {
        try {
            return Username.of(request.params(USER_PARAM));
        } catch (IllegalArgumentException e) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.BAD_REQUEST_400)
                .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                .message("Invalid user: %s", e.getMessage())
                .cause(e)
                .haltError();
        }
    }
}
