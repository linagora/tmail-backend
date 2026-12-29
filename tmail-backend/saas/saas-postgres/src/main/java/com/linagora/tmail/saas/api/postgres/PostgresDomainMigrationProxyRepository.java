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

package com.linagora.tmail.saas.api.postgres;

import static com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition.PostgresDomainTable.DOMAIN;
import static com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition.PostgresDomainTable.MIGRATION_PROXY;
import static com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition.PostgresDomainTable.TABLE_NAME;
import static org.apache.james.backends.postgres.utils.PostgresExecutor.DEFAULT_INJECT;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import org.apache.james.backends.postgres.utils.PostgresExecutor;
import org.apache.james.core.Domain;

import com.linagora.tmail.saas.api.DomainMigrationProxyRepository;

import reactor.core.publisher.Mono;

public class PostgresDomainMigrationProxyRepository implements DomainMigrationProxyRepository {
    private final PostgresExecutor postgresExecutor;

    @Inject
    public PostgresDomainMigrationProxyRepository(@Named(DEFAULT_INJECT) PostgresExecutor postgresExecutor) {
        this.postgresExecutor = postgresExecutor;
    }

    @Override
    public Mono<Boolean> isMigrationProxyEnabled(Domain domain) {
        return postgresExecutor.executeRow(dsl -> Mono.from(dsl.select(MIGRATION_PROXY)
                .from(TABLE_NAME)
                .where(DOMAIN.eq(domain.asString()))))
            .map(row -> Boolean.TRUE.equals(row.get(MIGRATION_PROXY)))
            .defaultIfEmpty(false);
    }

    @Override
    public Mono<Void> setMigrationProxyEnabled(Domain domain, boolean enabled) {
        return postgresExecutor.executeVoid(dsl -> Mono.from(dsl.insertInto(TABLE_NAME)
            .set(DOMAIN, domain.asString())
            .set(MIGRATION_PROXY, enabled)
            .onConflict(DOMAIN)
            .doUpdate()
            .set(MIGRATION_PROXY, enabled)));
    }
}
