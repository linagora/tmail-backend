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

package com.linagora.tmail.webadmin.dkim;

import static org.apache.james.webadmin.Constants.SEPARATOR;
import static spark.Spark.halt;

import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.domainlist.api.DomainListException;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.utils.ErrorResponder;
import org.apache.james.webadmin.utils.JsonExtractException;
import org.apache.james.webadmin.utils.JsonExtractor;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.eclipse.jetty.http.HttpStatus;

import com.linagora.tmail.dkim.DomainDkimConfiguration;
import com.linagora.tmail.dkim.DomainDkimRepository;

import spark.Request;
import spark.Service;

public class DomainDkimRoutes implements Routes {
    static final String DOMAINS_BASE = SEPARATOR + "domains";
    private static final String DOMAIN_PARAM = ":domain";
    private static final int MAX_DNS_NAME_LENGTH = 253;
    static final String DKIM_PATH = DOMAINS_BASE + SEPARATOR + DOMAIN_PARAM + SEPARATOR + "dkim";

    private final DomainDkimRepository repository;
    private final DomainList domainList;
    private final JsonTransformer jsonTransformer;
    private final JsonExtractor<DkimConfigurationRequest> jsonExtractor;

    @Inject
    public DomainDkimRoutes(DomainDkimRepository repository, DomainList domainList, JsonTransformer jsonTransformer) {
        this.repository = repository;
        this.domainList = domainList;
        this.jsonTransformer = jsonTransformer;
        this.jsonExtractor = new JsonExtractor<>(DkimConfigurationRequest.class);
    }

    @Override
    public String getBasePath() {
        return DOMAINS_BASE;
    }

    @Override
    public void define(Service service) {
        service.get(DKIM_PATH, (req, res) -> getDkim(req), jsonTransformer);
        service.put(DKIM_PATH, (req, res) -> {
            putDkim(req);
            return halt(HttpStatus.NO_CONTENT_204);
        });
        service.delete(DKIM_PATH, (req, res) -> {
            deleteDkim(req);
            return halt(HttpStatus.NO_CONTENT_204);
        });
    }

    private DkimConfigurationResponse getDkim(Request request) throws DomainListException {
        Domain domain = extractDomain(request);
        assertDomainExists(domain);

        DomainDkimConfiguration configuration = repository.get(domain)
            .blockOptional()
            .orElseThrow(() -> ErrorResponder.builder()
                .statusCode(HttpStatus.NOT_FOUND_404)
                .type(ErrorResponder.ErrorType.NOT_FOUND)
                .message("No DKIM configuration found for domain '%s'", domain.asString())
                .haltError());

        return DkimConfigurationResponse.from(domain, configuration.selector(), configuration.publicKey());
    }

    private void putDkim(Request request) throws DomainListException {
        Domain domain = extractDomain(request);
        assertDomainExists(domain);

        DkimConfigurationRequest dto = parseBody(request);
        if (!DomainDkimConfiguration.isValidSelector(dto.selector())) {
            throw badRequest("Invalid or missing 'selector'");
        }
        String dnsRecordName = DkimConfigurationResponse.dnsRecordName(domain, dto.selector());
        if (dnsRecordName.length() > MAX_DNS_NAME_LENGTH) {
            throw badRequest("DKIM DNS record name '" + dnsRecordName + "' exceeds " + MAX_DNS_NAME_LENGTH + " characters: use a shorter 'selector'");
        }
        String privateKey = Optional.ofNullable(dto.privateKey())
            .orElseGet(DkimPrivateKeys::generate);
        String publicKey = derivePublicKey(privateKey);

        repository.store(domain, new DomainDkimConfiguration(dto.selector(), privateKey, publicKey)).block();
    }

    private String derivePublicKey(String privateKey) {
        if (privateKey.isBlank()) {
            throw badRequest("Blank 'privateKey': omit it to generate a key");
        }
        try {
            return DkimPrivateKeys.publicKey(DkimPrivateKeys.parse(privateKey));
        } catch (DkimPrivateKeys.InvalidDkimKeyException e) {
            throw badRequest("Invalid 'privateKey': " + e.getMessage(), e);
        }
    }

    private void deleteDkim(Request request) throws DomainListException {
        Domain domain = extractDomain(request);
        assertDomainExists(domain);
        repository.delete(domain).block();
    }

    private DkimConfigurationRequest parseBody(Request request) {
        DkimConfigurationRequest dto;
        try {
            dto = jsonExtractor.parse(request.body());
        } catch (JsonExtractException e) {
            throw badRequest("Invalid JSON body", e);
        }
        if (dto == null) {
            throw badRequest("Missing JSON body");
        }
        return dto;
    }

    private Domain extractDomain(Request request) {
        try {
            return Domain.of(request.params(DOMAIN_PARAM));
        } catch (IllegalArgumentException e) {
            throw badRequest("Invalid domain: '" + request.params(DOMAIN_PARAM) + "'", e);
        }
    }

    private void assertDomainExists(Domain domain) throws DomainListException {
        if (!domainList.containsDomain(domain)) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.NOT_FOUND_404)
                .type(ErrorResponder.ErrorType.NOT_FOUND)
                .message("Domain '%s' does not exist", domain.asString())
                .haltError();
        }
    }

    private RuntimeException badRequest(String message) {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
            .message(message)
            .haltError();
    }

    private RuntimeException badRequest(String message, Exception cause) {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
            .message(message)
            .cause(cause)
            .haltError();
    }
}
