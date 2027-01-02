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

package com.linagora.tmail.migration.modules;

import org.apache.james.backends.postgres.PostgresDataDefinition;
import org.apache.james.utils.PropertiesProvider;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.mdc.RequestLogger;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Scopes;
import com.google.inject.Singleton;
import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.migration.core.RelayPasswordCipher;
import com.linagora.tmail.migration.core.SmtpRelayRepository;
import com.linagora.tmail.migration.postgres.PostgresSmtpRelayRepository;
import com.linagora.tmail.migration.postgres.SmtpRelaysDataDefinition;
import com.linagora.tmail.migration.webadmin.BodylessRequestLogger;
import com.linagora.tmail.migration.webadmin.MigrationSettingsRoutes;

/**
 * Wires the migration settings of the domains: their PostgreSQL table and the
 * {@code /domains/{domain}/migrationSettings} webadmin endpoint.
 */
public class MigrationSettingsModule extends AbstractModule {
    @Override
    protected void configure() {
        bind(PostgresSmtpRelayRepository.class).in(Scopes.SINGLETON);
        bind(SmtpRelayRepository.class).to(PostgresSmtpRelayRepository.class);

        Multibinder.newSetBinder(binder(), PostgresDataDefinition.class)
            .addBinding().toInstance(SmtpRelaysDataDefinition.MODULE);

        Multibinder.newSetBinder(binder(), Routes.class)
            .addBinding().to(MigrationSettingsRoutes.class);
        Multibinder.newSetBinder(binder(), RequestLogger.class)
            .addBinding().to(BodylessRequestLogger.class);
    }

    @Provides
    @Singleton
    RelayPasswordCipher provideRelayPasswordCipher(PropertiesProvider propertiesProvider) throws Exception {
        return RelayPasswordCipher.from(propertiesProvider.getConfiguration("migrationproxy"));
    }
}
