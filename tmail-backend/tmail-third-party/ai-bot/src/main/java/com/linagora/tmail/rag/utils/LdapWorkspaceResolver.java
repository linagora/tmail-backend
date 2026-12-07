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

package com.linagora.tmail.rag.utils;

import java.util.Optional;

import org.apache.james.core.Username;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;

import com.github.fge.lambdas.Throwing;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPSearchException;
import com.unboundid.ldap.sdk.SearchScope;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Reads the workspace from an attribute of the user's LDAP entry holding the instance URL, e.g. {@code twakeWorkspaceUrl}.
 */
public class LdapWorkspaceResolver implements WorkspaceResolver {
    private final LDAPConnectionPool ldapConnectionPool;
    private final LdapRepositoryConfiguration ldapConfiguration;
    private final String workspaceAttribute;
    private final Filter objectClassFilter;
    private final Optional<Filter> userExtraFilter;

    public LdapWorkspaceResolver(LDAPConnectionPool ldapConnectionPool, LdapRepositoryConfiguration ldapConfiguration,
                                 String workspaceAttribute) {
        this.ldapConnectionPool = ldapConnectionPool;
        this.ldapConfiguration = ldapConfiguration;
        this.workspaceAttribute = workspaceAttribute;
        this.objectClassFilter = Filter.createEqualityFilter("objectClass", ldapConfiguration.getUserObjectClass());
        this.userExtraFilter = Optional.ofNullable(ldapConfiguration.getFilter())
            .map(Throwing.function(Filter::create).sneakyThrow());
    }

    @Override
    public Mono<Workspace> resolve(Username username) {
        return Mono.fromCallable(() -> searchWorkspace(username))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(Mono::justOrEmpty);
    }

    private Optional<Workspace> searchWorkspace(Username username) throws LDAPSearchException {
        return ldapConnectionPool.search(userBase(username), SearchScope.SUB, userFilter(username), workspaceAttribute)
            .getSearchEntries()
            .stream()
            .findFirst()
            .map(entry -> entry.getAttributeValue(workspaceAttribute))
            .flatMap(Workspace::fromAttributeValue);
    }

    private String userBase(Username username) {
        return username.getDomainPart()
            .map(domain -> ldapConfiguration.getPerDomainBaseDN().getOrDefault(domain, ldapConfiguration.getUserBase()))
            .orElse(ldapConfiguration.getUserBase());
    }

    private Filter userFilter(Username username) {
        Filter specificUserFilter = Filter.createEqualityFilter(ldapConfiguration.getUserIdAttribute(), username.asString());
        return userExtraFilter
            .map(extraFilter -> Filter.createANDFilter(objectClassFilter, specificUserFilter, extraFilter))
            .orElseGet(() -> Filter.createANDFilter(objectClassFilter, specificUserFilter));
    }
}
