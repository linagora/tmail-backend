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

package com.linagora.tmail.modules.data;

import org.apache.james.backends.postgres.PostgresDataDefinition;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.utils.InitializationOperation;
import org.apache.james.utils.InitilizationOperationBuilder;

import com.google.inject.AbstractModule;
import com.google.inject.Scopes;
import com.google.inject.multibindings.Multibinder;
import com.google.inject.multibindings.ProvidesIntoSet;
import com.linagora.tmail.dkim.DomainDkimRepository;
import com.linagora.tmail.domainlist.postgres.PostgresDomainDkimRepository;
import com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition;
import com.linagora.tmail.domainlist.postgres.TmailPostgresDomainList;

public class TMailPostgresDomainListModule extends AbstractModule {
    @Override
    public void configure() {
        bind(TmailPostgresDomainList.class).in(Scopes.SINGLETON);
        bind(DomainList.class).to(TmailPostgresDomainList.class);

        bind(PostgresDomainDkimRepository.class).in(Scopes.SINGLETON);
        bind(DomainDkimRepository.class).to(PostgresDomainDkimRepository.class);
        Multibinder.newSetBinder(binder(), PostgresDataDefinition.class).addBinding().toInstance(TMailPostgresDomainDataDefinition.MODULE);
    }

    @ProvidesIntoSet
    InitializationOperation configureDomainList(DomainListConfiguration configuration, TmailPostgresDomainList postgresDomainList) {
        return InitilizationOperationBuilder
            .forClass(TmailPostgresDomainList.class)
            .init(() -> postgresDomainList.configure(configuration));
    }
}
