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

package com.linagora.tmail.webadmin.organisationtemplates;

import static org.apache.james.webadmin.Constants.SEPARATOR;

import java.util.List;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.domainlist.api.DomainListException;
import org.apache.james.user.api.UsersRepository;
import org.apache.james.user.api.UsersRepositoryException;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.utils.ErrorResponder;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.apache.james.webadmin.utils.Responses;
import org.eclipse.jetty.http.HttpStatus;

import spark.HaltException;
import spark.Request;
import spark.Response;
import spark.Service;

public class OrganisationTemplatesRoutes implements Routes {
    private static final String DOMAINS_BASE = SEPARATOR + "domains";
    private static final String DOMAIN_PARAM = ":domain";
    private static final String USER_PARAM = ":user";
    private static final String TEMPLATES_PATH = DOMAINS_BASE + SEPARATOR + DOMAIN_PARAM + SEPARATOR + "organisation-templates";
    private static final String ADMINS_PATH = TEMPLATES_PATH + SEPARATOR + "admins";
    private static final String ADMIN_PATH = ADMINS_PATH + SEPARATOR + USER_PARAM;

    private final DomainList domainList;
    private final UsersRepository usersRepository;
    private final OrganisationTemplatesService service;
    private final JsonTransformer jsonTransformer;

    @Inject
    public OrganisationTemplatesRoutes(DomainList domainList, UsersRepository usersRepository, OrganisationTemplatesService service,
                                       JsonTransformer jsonTransformer) {
        this.domainList = domainList;
        this.usersRepository = usersRepository;
        this.service = service;
        this.jsonTransformer = jsonTransformer;
    }

    @Override
    public String getBasePath() {
        return DOMAINS_BASE;
    }

    @Override
    public void define(Service service) {
        service.put(TEMPLATES_PATH, this::createTemplates);
        service.head(TEMPLATES_PATH, this::templatesExist);
        service.get(ADMINS_PATH, this::listAdmins, jsonTransformer);
        service.put(ADMIN_PATH, this::grantAdmin);
        service.delete(ADMIN_PATH, this::revokeAdmin);
    }

    private String createTemplates(Request request, Response response) {
        Domain domain = extractExistingDomain(request);
        service.createTemplates(domain).block();
        return Responses.returnNoContent(response);
    }

    private String templatesExist(Request request, Response response) {
        Domain domain = extractExistingDomain(request);
        assertTemplatesExist(domain);
        return Responses.returnNoContent(response);
    }

    private List<String> listAdmins(Request request, Response response) {
        Domain domain = extractExistingDomain(request);
        assertTemplatesExist(domain);
        return service.listAdmins(domain).block()
            .stream()
            .map(Username::asString)
            .toList();
    }

    private String grantAdmin(Request request, Response response) {
        Domain domain = extractExistingDomain(request);
        Username user = extractUserOfDomain(request, domain);
        assertTemplatesExist(domain);
        assertUserExists(user);
        service.grantAdmin(domain, user).block();
        return Responses.returnNoContent(response);
    }

    // No user existence check, so that the entry of a deleted user can still be removed
    private String revokeAdmin(Request request, Response response) {
        Domain domain = extractExistingDomain(request);
        Username user = extractUserOfDomain(request, domain);
        assertTemplatesExist(domain);
        service.revokeAdmin(domain, user).block();
        return Responses.returnNoContent(response);
    }

    // Every route checks the domain: deleting a domain leaves its templates mailbox in place
    private Domain extractExistingDomain(Request request) {
        Domain domain = extractDomain(request);
        assertDomainExists(domain);
        return domain;
    }

    private Domain extractDomain(Request request) {
        try {
            return Domain.of(request.params(DOMAIN_PARAM));
        } catch (IllegalArgumentException e) {
            throw badRequest("Invalid domain: '%s'", request.params(DOMAIN_PARAM))
                .cause(e)
                .haltError();
        }
    }

    // Checked here rather than left to James: James accepts other domains once james.rights.crossdomain.allow is on
    private Username extractUserOfDomain(Request request, Domain domain) {
        Username user = extractUser(request);
        if (!user.getDomainPart().map(domain::equals).orElse(false)) {
            throw badRequest("User '%s' does not belong to domain '%s'", user.asString(), domain.asString())
                .haltError();
        }
        return user;
    }

    private Username extractUser(Request request) {
        try {
            return Username.of(request.params(USER_PARAM));
        } catch (IllegalArgumentException e) {
            throw badRequest("Invalid username: '%s'", request.params(USER_PARAM))
                .cause(e)
                .haltError();
        }
    }

    private void assertDomainExists(Domain domain) {
        try {
            if (!domainList.containsDomain(domain)) {
                throw notFound("Domain '%s' does not exist", domain.asString());
            }
        } catch (DomainListException e) {
            throw serverError("Error while checking domain existence", e);
        }
    }

    private void assertTemplatesExist(Domain domain) {
        if (!Boolean.TRUE.equals(service.templatesExist(domain).block())) {
            throw notFound("The organisation templates mailbox of domain '%s' does not exist", domain.asString());
        }
    }

    private void assertUserExists(Username user) {
        try {
            if (!usersRepository.contains(user)) {
                throw notFound("User '%s' does not exist", user.asString());
            }
        } catch (UsersRepositoryException e) {
            throw serverError("Error while checking user existence", e);
        }
    }

    private ErrorResponder badRequest(String message, Object... arguments) {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
            .message(message, arguments);
    }

    private HaltException notFound(String message, Object... arguments) {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .type(ErrorResponder.ErrorType.NOT_FOUND)
            .message(message, arguments)
            .haltError();
    }

    private HaltException serverError(String message, Exception cause) {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.INTERNAL_SERVER_ERROR_500)
            .type(ErrorResponder.ErrorType.SERVER_ERROR)
            .message(message)
            .cause(cause)
            .haltError();
    }
}
