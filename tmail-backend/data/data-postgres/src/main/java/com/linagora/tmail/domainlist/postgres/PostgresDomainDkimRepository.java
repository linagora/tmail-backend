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

package com.linagora.tmail.domainlist.postgres;

import static com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition.PostgresDomainTable.DKIM_PRIVATE_KEY;
import static com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition.PostgresDomainTable.DKIM_PUBLIC_KEY;
import static com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition.PostgresDomainTable.DKIM_SELECTOR;
import static com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition.PostgresDomainTable.DOMAIN;
import static com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition.PostgresDomainTable.TABLE_NAME;
import static org.apache.james.backends.postgres.utils.PostgresExecutor.DEFAULT_INJECT;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import org.apache.james.backends.postgres.utils.PostgresExecutor;
import org.apache.james.core.Domain;

import com.linagora.tmail.dkim.DomainDkimConfiguration;
import com.linagora.tmail.dkim.DomainDkimRepository;

import reactor.core.publisher.Mono;

public class PostgresDomainDkimRepository implements DomainDkimRepository {
    private final PostgresExecutor postgresExecutor;

    @Inject
    public PostgresDomainDkimRepository(@Named(DEFAULT_INJECT) PostgresExecutor postgresExecutor) {
        this.postgresExecutor = postgresExecutor;
    }

    @Override
    public Mono<DomainDkimConfiguration> get(Domain domain) {
        return postgresExecutor.executeRow(dsl -> Mono.from(dsl.select(DKIM_SELECTOR, DKIM_PRIVATE_KEY, DKIM_PUBLIC_KEY)
                .from(TABLE_NAME)
                .where(DOMAIN.eq(domain.asString()))
                .and(DKIM_SELECTOR.isNotNull())
                .and(DKIM_PRIVATE_KEY.isNotNull())
                .and(DKIM_PUBLIC_KEY.isNotNull())))
            .map(record -> new DomainDkimConfiguration(record.get(DKIM_SELECTOR), record.get(DKIM_PRIVATE_KEY), record.get(DKIM_PUBLIC_KEY)));
    }

    @Override
    public Mono<Void> store(Domain domain, DomainDkimConfiguration configuration) {
        return postgresExecutor.executeVoid(dsl -> Mono.from(dsl.insertInto(TABLE_NAME, DOMAIN, DKIM_SELECTOR, DKIM_PRIVATE_KEY, DKIM_PUBLIC_KEY)
            .values(domain.asString(), configuration.selector(), configuration.privateKey(), configuration.publicKey())
            .onConflict(DOMAIN)
            .doUpdate()
            .set(DKIM_SELECTOR, configuration.selector())
            .set(DKIM_PRIVATE_KEY, configuration.privateKey())
            .set(DKIM_PUBLIC_KEY, configuration.publicKey())));
    }

    @Override
    public Mono<Void> delete(Domain domain) {
        return postgresExecutor.executeVoid(dsl -> Mono.from(dsl.update(TABLE_NAME)
            .setNull(DKIM_SELECTOR)
            .setNull(DKIM_PRIVATE_KEY)
            .setNull(DKIM_PUBLIC_KEY)
            .where(DOMAIN.eq(domain.asString()))));
    }
}
