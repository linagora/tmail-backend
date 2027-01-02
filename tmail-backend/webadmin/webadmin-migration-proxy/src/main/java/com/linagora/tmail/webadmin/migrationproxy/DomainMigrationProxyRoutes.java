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

package com.linagora.tmail.webadmin.migrationproxy;

import static org.apache.james.webadmin.Constants.SEPARATOR;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.domainlist.api.DomainListException;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.utils.ErrorResponder;
import org.apache.james.webadmin.utils.JsonExtractException;
import org.apache.james.webadmin.utils.JsonExtractor;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.apache.james.webadmin.utils.Responses;
import org.eclipse.jetty.http.HttpStatus;

import com.google.common.base.Preconditions;
import com.linagora.tmail.saas.api.DomainMigrationProxyRepository;

import spark.Request;
import spark.Response;
import spark.Service;

public class DomainMigrationProxyRoutes implements Routes {
    record MigrationProxyRequest(Boolean enabled) {
        MigrationProxyRequest {
            Preconditions.checkArgument(enabled != null, "'enabled' field is mandatory");
        }
    }

    record MigrationProxyResponse(boolean enabled) {
    }

    private static final String DOMAINS_BASE = SEPARATOR + "domains";
    private static final String DOMAIN_PARAM = ":domain";
    private static final String MIGRATION_PROXY_PATH = DOMAINS_BASE + SEPARATOR + DOMAIN_PARAM + SEPARATOR + "migration-proxy";

    private final DomainMigrationProxyRepository repository;
    private final DomainList domainList;
    private final JsonTransformer jsonTransformer;
    private final JsonExtractor<MigrationProxyRequest> jsonExtractor;

    @Inject
    public DomainMigrationProxyRoutes(DomainMigrationProxyRepository repository, DomainList domainList, JsonTransformer jsonTransformer) {
        this.repository = repository;
        this.domainList = domainList;
        this.jsonTransformer = jsonTransformer;
        this.jsonExtractor = new JsonExtractor<>(MigrationProxyRequest.class);
    }

    @Override
    public String getBasePath() {
        return DOMAINS_BASE;
    }

    @Override
    public void define(Service service) {
        service.get(MIGRATION_PROXY_PATH, (request, response) -> getMigrationProxy(request), jsonTransformer);
        service.put(MIGRATION_PROXY_PATH, this::setMigrationProxy);
    }

    private MigrationProxyResponse getMigrationProxy(Request request) throws DomainListException {
        return new MigrationProxyResponse(repository.isMigrationProxyEnabled(extractExistingDomain(request)).block());
    }

    private String setMigrationProxy(Request request, Response response) throws DomainListException, JsonExtractException {
        Domain domain = extractExistingDomain(request);
        boolean enabled = jsonExtractor.parse(request.body()).enabled();
        repository.setMigrationProxyEnabled(domain, enabled).block();
        return Responses.returnNoContent(response);
    }

    private Domain extractExistingDomain(Request request) throws DomainListException {
        Domain domain = Domain.of(request.params(DOMAIN_PARAM));
        if (!domainList.containsDomain(domain)) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.NOT_FOUND_404)
                .type(ErrorResponder.ErrorType.NOT_FOUND)
                .message("Domain '%s' does not exist", domain.asString())
                .haltError();
        }
        return domain;
    }
}
