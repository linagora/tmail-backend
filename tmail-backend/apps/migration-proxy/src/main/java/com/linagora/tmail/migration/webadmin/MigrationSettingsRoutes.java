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

import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.domainlist.api.AutoDetectedDomainRemovalException;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.utils.ErrorResponder;
import org.apache.james.webadmin.utils.JsonExtractException;
import org.apache.james.webadmin.utils.JsonExtractor;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.apache.james.webadmin.utils.Responses;
import org.eclipse.jetty.http.HttpStatus;

import com.linagora.tmail.migration.core.EncryptedPassword;
import com.linagora.tmail.migration.core.MigrationSettingsService;
import com.linagora.tmail.migration.core.SmtpRelay;

import spark.HaltException;
import spark.Request;
import spark.Response;
import spark.Service;

/**
 * Manages the migration settings of a domain: the SMTP relay of its old system.
 *
 * <ul>
 *     <li>{@code GET /domains/{domain}/migrationSettings} reads the settings, 404 when the domain has none</li>
 *     <li>{@code PUT /domains/{domain}/migrationSettings} creates or replaces them, and has the proxy manage the domain</li>
 *     <li>{@code DELETE /domains/{domain}/migrationSettings} deletes them, and has the proxy stop managing the domain</li>
 * </ul>
 */
public class MigrationSettingsRoutes implements Routes {
    static final String MIGRATION_SETTINGS = "migrationSettings";
    private static final String BASE_PATH = SEPARATOR + "domains";
    private static final String DOMAIN_PARAM = ":domain";
    private static final String SETTINGS_PATH = BASE_PATH + SEPARATOR + DOMAIN_PARAM + SEPARATOR + MIGRATION_SETTINGS;

    private final MigrationSettingsService migrationSettingsService;
    private final JsonTransformer jsonTransformer;
    private final JsonExtractor<MigrationSettingsRequest> jsonExtractor;

    @Inject
    public MigrationSettingsRoutes(MigrationSettingsService migrationSettingsService, JsonTransformer jsonTransformer) {
        this.migrationSettingsService = migrationSettingsService;
        this.jsonTransformer = jsonTransformer;
        this.jsonExtractor = new JsonExtractor<>(MigrationSettingsRequest.class);
    }

    @Override
    public String getBasePath() {
        return BASE_PATH;
    }

    @Override
    public void define(Service service) {
        service.get(SETTINGS_PATH, this::getSettings, jsonTransformer);
        service.put(SETTINGS_PATH, this::putSettings);
        service.delete(SETTINGS_PATH, this::deleteSettings);
    }

    private MigrationSettingsResponse getSettings(Request request, Response response) {
        Domain domain = extractDomain(request);
        return migrationSettingsService.findSmtpRelay(domain)
            .map(MigrationSettingsResponse::from)
            .orElseThrow(() -> ErrorResponder.notFound("No migration settings for domain '%s'", domain.asString()));
    }

    private String putSettings(Request request, Response response) throws Exception {
        Domain domain = extractDomain(request);
        migrationSettingsService.save(domain, parseBody(request).toSmtpRelay(storedPassword(domain)));
        return Responses.returnNoContent(response);
    }

    private MigrationSettingsRequest parseBody(Request request) {
        try {
            return jsonExtractor.parse(request.body());
        } catch (JsonExtractException e) {
            throw invalidJson();
        }
    }

    // Without the cause: Jackson quotes the rejected values, the password might be one of them
    private HaltException invalidJson() {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
            .message("The JSON body does not describe valid migration settings")
            .haltError();
    }

    private Optional<EncryptedPassword> storedPassword(Domain domain) {
        return migrationSettingsService.findSmtpRelay(domain)
            .flatMap(SmtpRelay::credentials)
            .map(SmtpRelay.Credentials::password);
    }

    private String deleteSettings(Request request, Response response) throws Exception {
        try {
            migrationSettingsService.delete(extractDomain(request));
            return Responses.returnNoContent(response);
        } catch (AutoDetectedDomainRemovalException e) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.BAD_REQUEST_400)
                .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                .message("The proxy can not stop managing its default domain")
                .cause(e)
                .haltError();
        }
    }

    private Domain extractDomain(Request request) {
        return Domain.of(request.params(DOMAIN_PARAM));
    }
}
