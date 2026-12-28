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

package com.linagora.tmail.james.app;

import static com.linagora.tmail.modules.data.TMailPostgresUsersRepositoryModule.TMAIL_POSTGRES_USER;

import jakarta.inject.Named;

import org.apache.james.backends.postgres.PostgresTable;
import org.apache.james.user.api.UsernameChangeTaskStep;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Scopes;
import com.google.inject.Singleton;
import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.james.jmap.saas.SaaSCapabilitiesModule;
import com.linagora.tmail.saas.api.DomainMigrationProxyRepository;
import com.linagora.tmail.saas.api.SaaSAccountRepository;
import com.linagora.tmail.saas.api.SaaSAccountUsernameChangeTaskStep;
import com.linagora.tmail.saas.api.postgres.PostgresDomainMigrationProxyRepository;
import com.linagora.tmail.saas.api.postgres.PostgresSaaSAccountRepository;
import com.linagora.tmail.saas.api.postgres.PostgresSaaSDataDefinition;
import com.linagora.tmail.saas.rabbitmq.subscription.SaaSSubscriptionModule;
import com.linagora.tmail.webadmin.migrationproxy.DomainMigrationProxyRoutesModule;

public class PostgresSaaSModule extends AbstractModule {
    @Override
    protected void configure() {
        install(new SaaSCapabilitiesModule());
        install(new SaaSSubscriptionModule());
        install(new DomainMigrationProxyRoutesModule());

        bind(SaaSAccountRepository.class).to(PostgresSaaSAccountRepository.class)
            .in(Scopes.SINGLETON);
        bind(DomainMigrationProxyRepository.class).to(PostgresDomainMigrationProxyRepository.class)
            .in(Scopes.SINGLETON);

        Multibinder.newSetBinder(binder(), UsernameChangeTaskStep.class)
            .addBinding()
            .to(SaaSAccountUsernameChangeTaskStep.class);
    }

    @Provides
    @Singleton
    @Named(TMAIL_POSTGRES_USER)
    public PostgresTable.CreateTableFunction overrideCreateUserTableFunction() {
        return PostgresSaaSDataDefinition.userTableWithSaaSSupport();
    }
}
