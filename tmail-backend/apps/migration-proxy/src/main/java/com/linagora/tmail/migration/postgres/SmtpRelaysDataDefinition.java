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

import org.apache.james.backends.postgres.PostgresDataDefinition;
import org.apache.james.backends.postgres.PostgresTable;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.jooq.impl.SQLDataType;

public interface SmtpRelaysDataDefinition {
    interface SmtpRelaysTable {
        Table<Record> TABLE_NAME = DSL.table("smtp_relays");

        Field<String> DOMAIN = DSL.field("domain", SQLDataType.VARCHAR.notNull());
        Field<String> HOST = DSL.field("host", SQLDataType.VARCHAR.notNull());
        Field<Integer> PORT = DSL.field("port", SQLDataType.INTEGER.notNull());
        Field<String> TLS = DSL.field("tls", SQLDataType.VARCHAR.notNull());
        Field<String> USERNAME = DSL.field("username", SQLDataType.VARCHAR);
        Field<String> ENCRYPTED_PASSWORD = DSL.field("encrypted_password", SQLDataType.VARCHAR);

        PostgresTable TABLE = PostgresTable.name(TABLE_NAME.getName())
            .createTableStep(((dsl, tableName) -> dsl.createTableIfNotExists(tableName)
                .column(DOMAIN)
                .column(HOST)
                .column(PORT)
                .column(TLS)
                .column(USERNAME)
                .column(ENCRYPTED_PASSWORD)
                .constraint(DSL.primaryKey(DOMAIN))
                .comment("Hold the SMTP relay of the old system of each domain")))
            .disableRowLevelSecurity()
            .build();
    }

    PostgresDataDefinition MODULE = PostgresDataDefinition.builder()
        .addTable(SmtpRelaysTable.TABLE)
        .build();
}
