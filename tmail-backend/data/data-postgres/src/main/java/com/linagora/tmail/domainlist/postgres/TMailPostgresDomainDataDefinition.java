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
 *                                                                  *
 *  This file was taken and adapted from the Apache James project.  *
 *                                                                  *
 *  https://james.apache.org                                        *
 *                                                                  *
 *  It was originally licensed under the Apache V2 license.         *
 *                                                                  *
 *  http://www.apache.org/licenses/LICENSE-2.0                      *
 ********************************************************************/

package com.linagora.tmail.domainlist.postgres;

import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.MAILS_RECEIVED_PER_DAYS;
import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.MAILS_RECEIVED_PER_HOURS;
import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.MAILS_RECEIVED_PER_MINUTE;
import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.MAILS_SENT_PER_DAYS;
import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.MAILS_SENT_PER_HOURS;
import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.MAILS_SENT_PER_MINUTE;
import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.RECIPIENTS_SENT_PER_DAYS;
import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.RECIPIENTS_SENT_PER_HOURS;
import static com.linagora.tmail.user.postgres.TMailPostgresUserDataDefinition.PostgresUserTable.RECIPIENTS_SENT_PER_MINUTE;

import org.apache.james.backends.postgres.PostgresDataDefinition;
import org.apache.james.backends.postgres.PostgresIndex;
import org.apache.james.backends.postgres.PostgresTable;
import org.apache.james.domainlist.postgres.PostgresDomainDataDefinition;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.jooq.impl.SQLDataType;

public interface TMailPostgresDomainDataDefinition {
    interface PostgresDomainTable {
        Table<Record> TABLE_NAME = PostgresDomainDataDefinition.PostgresDomainTable.TABLE_NAME;

        Field<String> DOMAIN = PostgresDomainDataDefinition.PostgresDomainTable.DOMAIN;
        Field<Boolean> MAIL_DNS_CONFIGURATION_VALIDATED = DSL.field("mail_dns_configuration_validated", SQLDataType.BOOLEAN);
        Field<Boolean> ACTIVATED = DSL.field("activated", SQLDataType.BOOLEAN);
        Field<Boolean> CAN_UPGRADE = DSL.field("can_upgrade", SQLDataType.BOOLEAN);
        Field<Boolean> IS_PAYING = DSL.field("is_paying", SQLDataType.BOOLEAN);
        Field<String[]> FEATURES = DSL.field("features", SQLDataType.VARCHAR.getArrayDataType());
        Field<JSONB> SIGNATURE_TEMPLATES = DSL.field("signature_templates", SQLDataType.JSONB);
        Field<String> DKIM_SELECTOR = DSL.field("dkim_selector", SQLDataType.VARCHAR);
        Field<String> DKIM_PRIVATE_KEY = DSL.field("dkim_private_key", SQLDataType.VARCHAR);
        Field<String> DKIM_PUBLIC_KEY = DSL.field("dkim_public_key", SQLDataType.VARCHAR);
        Field<Boolean> MIGRATION_PROXY = DSL.field("migration_proxy", SQLDataType.BOOLEAN);

        PostgresTable TABLE = PostgresTable.name(TABLE_NAME.getName())
            .createTableStep(((dsl, tableName) -> dsl.createTableIfNotExists(tableName)
                .column(DOMAIN)
                .column(MAILS_SENT_PER_MINUTE)
                .column(MAILS_SENT_PER_HOURS)
                .column(MAILS_SENT_PER_DAYS)
                .column(MAILS_RECEIVED_PER_MINUTE)
                .column(MAILS_RECEIVED_PER_HOURS)
                .column(MAILS_RECEIVED_PER_DAYS)
                .column(RECIPIENTS_SENT_PER_MINUTE)
                .column(RECIPIENTS_SENT_PER_HOURS)
                .column(RECIPIENTS_SENT_PER_DAYS)
                .column(ACTIVATED)
                .column(MAIL_DNS_CONFIGURATION_VALIDATED)
                .column(CAN_UPGRADE)
                .column(IS_PAYING)
                .column(FEATURES)
                .column(SIGNATURE_TEMPLATES)
                .column(DKIM_SELECTOR)
                .column(DKIM_PRIVATE_KEY)
                .column(DKIM_PUBLIC_KEY)
                .column(MIGRATION_PROXY)
                .primaryKey(DOMAIN)))
            .disableRowLevelSecurity()
            .build();

        PostgresIndex DOMAIN_ACTIVATED_INDEX = PostgresIndex.name("index_domain_activated")
            .createIndexStep((dslContext, indexName) -> dslContext.createIndexIfNotExists(indexName)
                .on(TABLE_NAME, ACTIVATED));
    }

    PostgresDataDefinition MODULE = PostgresDataDefinition.builder()
        .addTable(PostgresDomainTable.TABLE)
        .addIndex(PostgresDomainTable.DOMAIN_ACTIVATED_INDEX)
        .build();
}
