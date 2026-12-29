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

package com.linagora.tmail.saas.api.cassandra;

import static com.datastax.oss.driver.api.querybuilder.QueryBuilder.bindMarker;
import static com.datastax.oss.driver.api.querybuilder.QueryBuilder.selectFrom;
import static com.datastax.oss.driver.api.querybuilder.QueryBuilder.update;
import static com.linagora.tmail.domainlist.cassandra.TMailCassandraDomainListDataDefinition.DOMAIN;
import static com.linagora.tmail.domainlist.cassandra.TMailCassandraDomainListDataDefinition.MIGRATION_PROXY;
import static com.linagora.tmail.domainlist.cassandra.TMailCassandraDomainListDataDefinition.TABLE_NAME;

import jakarta.inject.Inject;

import org.apache.james.backends.cassandra.utils.CassandraAsyncExecutor;
import org.apache.james.core.Domain;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.linagora.tmail.saas.api.DomainMigrationProxyRepository;

import reactor.core.publisher.Mono;

public class CassandraDomainMigrationProxyRepository implements DomainMigrationProxyRepository {
    private final CassandraAsyncExecutor executor;
    private final PreparedStatement selectStatement;
    private final PreparedStatement updateStatement;

    @Inject
    public CassandraDomainMigrationProxyRepository(CqlSession session) {
        this.executor = new CassandraAsyncExecutor(session);
        this.selectStatement = session.prepare(selectFrom(TABLE_NAME)
            .column(MIGRATION_PROXY)
            .whereColumn(DOMAIN).isEqualTo(bindMarker(DOMAIN))
            .build());
        this.updateStatement = session.prepare(update(TABLE_NAME)
            .setColumn(MIGRATION_PROXY, bindMarker(MIGRATION_PROXY))
            .whereColumn(DOMAIN).isEqualTo(bindMarker(DOMAIN))
            .build());
    }

    @Override
    public Mono<Boolean> isMigrationProxyEnabled(Domain domain) {
        return executor.executeSingleRow(selectStatement.bind()
                .setString(DOMAIN, domain.asString()))
            .map(row -> row.getBoolean(MIGRATION_PROXY))
            .defaultIfEmpty(false);
    }

    @Override
    public Mono<Void> setMigrationProxyEnabled(Domain domain, boolean enabled) {
        return executor.executeVoid(updateStatement.bind()
            .setString(DOMAIN, domain.asString())
            .setBoolean(MIGRATION_PROXY, enabled));
    }
}
