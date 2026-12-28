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

package com.linagora.tmail.migration.postgres;

import static com.linagora.tmail.migration.postgres.SmtpRelaysDataDefinition.SmtpRelaysTable.DOMAIN;
import static com.linagora.tmail.migration.postgres.SmtpRelaysDataDefinition.SmtpRelaysTable.ENCRYPTED_PASSWORD;
import static com.linagora.tmail.migration.postgres.SmtpRelaysDataDefinition.SmtpRelaysTable.HOST;
import static com.linagora.tmail.migration.postgres.SmtpRelaysDataDefinition.SmtpRelaysTable.PORT;
import static com.linagora.tmail.migration.postgres.SmtpRelaysDataDefinition.SmtpRelaysTable.TABLE_NAME;
import static com.linagora.tmail.migration.postgres.SmtpRelaysDataDefinition.SmtpRelaysTable.TLS;
import static com.linagora.tmail.migration.postgres.SmtpRelaysDataDefinition.SmtpRelaysTable.USERNAME;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.backends.postgres.utils.PostgresExecutor;
import org.apache.james.core.Domain;
import org.apache.james.util.Host;
import org.jooq.Field;
import org.jooq.Record;

import com.linagora.tmail.migration.core.EncryptedPassword;
import com.linagora.tmail.migration.core.SmtpRelay;
import com.linagora.tmail.migration.core.SmtpRelay.Credentials;
import com.linagora.tmail.migration.core.SmtpRelay.Tls;
import com.linagora.tmail.migration.core.SmtpRelayRepository;

import reactor.core.publisher.Mono;

public class PostgresSmtpRelayRepository implements SmtpRelayRepository {
    private final PostgresExecutor postgresExecutor;

    @Inject
    public PostgresSmtpRelayRepository(PostgresExecutor.Factory executorFactory) {
        this.postgresExecutor = executorFactory.create();
    }

    @Override
    public Mono<Void> save(Domain domain, SmtpRelay relay) {
        Map<Field<?>, Object> columns = toColumns(relay);
        return postgresExecutor.executeVoid(dsl -> Mono.from(dsl.insertInto(TABLE_NAME)
            .set(DOMAIN, domain.asString())
            .set(columns)
            .onConflict(DOMAIN)
            .doUpdate()
            .set(columns)));
    }

    @Override
    public Mono<SmtpRelay> find(Domain domain) {
        return postgresExecutor.executeRow(dsl -> Mono.from(dsl.selectFrom(TABLE_NAME)
                .where(DOMAIN.eq(domain.asString()))))
            .map(PostgresSmtpRelayRepository::toSmtpRelay);
    }

    @Override
    public Mono<Void> delete(Domain domain) {
        return postgresExecutor.executeVoid(dsl -> Mono.from(dsl.deleteFrom(TABLE_NAME)
            .where(DOMAIN.eq(domain.asString()))));
    }

    private static Map<Field<?>, Object> toColumns(SmtpRelay relay) {
        Map<Field<?>, Object> columns = new HashMap<>();
        columns.put(HOST, relay.address().getHostName());
        columns.put(PORT, relay.address().getPort());
        columns.put(TLS, relay.tls().asString());
        columns.put(USERNAME, relay.credentials().map(Credentials::username).orElse(null));
        columns.put(ENCRYPTED_PASSWORD, relay.credentials().map(credentials -> credentials.password().envelope()).orElse(null));
        return columns;
    }

    private static SmtpRelay toSmtpRelay(Record record) {
        return new SmtpRelay(
            Host.from(record.get(HOST), record.get(PORT)),
            Tls.parse(record.get(TLS)),
            Optional.ofNullable(record.get(USERNAME))
                .map(username -> new Credentials(username, new EncryptedPassword(record.get(ENCRYPTED_PASSWORD)))));
    }
}
