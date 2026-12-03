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

package com.linagora.tmail.domainlist.cassandra;

import static com.datastax.oss.driver.api.querybuilder.QueryBuilder.bindMarker;
import static com.datastax.oss.driver.api.querybuilder.QueryBuilder.selectFrom;
import static com.datastax.oss.driver.api.querybuilder.QueryBuilder.update;
import static com.linagora.tmail.domainlist.cassandra.TMailCassandraDomainListDataDefinition.DKIM_PRIVATE_KEY;
import static com.linagora.tmail.domainlist.cassandra.TMailCassandraDomainListDataDefinition.DKIM_PUBLIC_KEY;
import static com.linagora.tmail.domainlist.cassandra.TMailCassandraDomainListDataDefinition.DKIM_SELECTOR;
import static com.linagora.tmail.domainlist.cassandra.TMailCassandraDomainListDataDefinition.DOMAIN;
import static com.linagora.tmail.domainlist.cassandra.TMailCassandraDomainListDataDefinition.TABLE_NAME;

import jakarta.inject.Inject;

import org.apache.james.backends.cassandra.utils.CassandraAsyncExecutor;
import org.apache.james.core.Domain;
import org.apache.james.util.ReactorUtils;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.type.codec.TypeCodecs;
import com.linagora.tmail.dkim.DomainDkimConfiguration;
import com.linagora.tmail.dkim.DomainDkimRepository;

import reactor.core.publisher.Mono;

public class CassandraDomainDkimRepository implements DomainDkimRepository {
    private final CassandraAsyncExecutor executor;
    private final PreparedStatement selectStatement;
    private final PreparedStatement updateStatement;

    @Inject
    public CassandraDomainDkimRepository(CqlSession session) {
        this.executor = new CassandraAsyncExecutor(session);
        this.selectStatement = session.prepare(selectFrom(TABLE_NAME)
            .columns(DKIM_SELECTOR, DKIM_PRIVATE_KEY, DKIM_PUBLIC_KEY)
            .whereColumn(DOMAIN).isEqualTo(bindMarker(DOMAIN))
            .build());
        this.updateStatement = session.prepare(update(TABLE_NAME)
            .setColumn(DKIM_SELECTOR, bindMarker(DKIM_SELECTOR))
            .setColumn(DKIM_PRIVATE_KEY, bindMarker(DKIM_PRIVATE_KEY))
            .setColumn(DKIM_PUBLIC_KEY, bindMarker(DKIM_PUBLIC_KEY))
            .whereColumn(DOMAIN).isEqualTo(bindMarker(DOMAIN))
            .build());
    }

    @Override
    public Mono<DomainDkimConfiguration> get(Domain domain) {
        return executor.executeSingleRowOptional(selectStatement.bind()
                .set(DOMAIN, domain.asString(), TypeCodecs.TEXT))
            .handle(ReactorUtils.publishIfPresent())
            .handle((row, sink) -> {
                String selector = row.get(DKIM_SELECTOR, TypeCodecs.TEXT);
                String privateKey = row.get(DKIM_PRIVATE_KEY, TypeCodecs.TEXT);
                String publicKey = row.get(DKIM_PUBLIC_KEY, TypeCodecs.TEXT);
                if (selector != null && privateKey != null && publicKey != null) {
                    sink.next(new DomainDkimConfiguration(selector, privateKey, publicKey));
                }
            });
    }

    @Override
    public Mono<Void> store(Domain domain, DomainDkimConfiguration configuration) {
        return executor.executeVoid(updateStatement.bind()
            .set(DOMAIN, domain.asString(), TypeCodecs.TEXT)
            .set(DKIM_SELECTOR, configuration.selector(), TypeCodecs.TEXT)
            .set(DKIM_PRIVATE_KEY, configuration.privateKey(), TypeCodecs.TEXT)
            .set(DKIM_PUBLIC_KEY, configuration.publicKey(), TypeCodecs.TEXT));
    }

    @Override
    public Mono<Void> delete(Domain domain) {
        return executor.executeVoid(updateStatement.bind()
            .set(DOMAIN, domain.asString(), TypeCodecs.TEXT)
            .setToNull(DKIM_SELECTOR)
            .setToNull(DKIM_PRIVATE_KEY)
            .setToNull(DKIM_PUBLIC_KEY));
    }
}
