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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.apache.james.backends.postgres.PostgresDataDefinition;
import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.dnsservice.api.InMemoryDNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.domainlist.postgres.TMailPostgresDomainDataDefinition;
import com.linagora.tmail.domainlist.postgres.TmailPostgresDomainList;
import com.linagora.tmail.saas.api.DomainMigrationProxyRepository;
import com.linagora.tmail.saas.api.DomainMigrationProxyRepositoryContract;
import com.linagora.tmail.saas.model.SaaSAccount;

import reactor.core.publisher.Mono;

class PostgresDomainMigrationProxyRepositoryTest implements DomainMigrationProxyRepositoryContract {
    @RegisterExtension
    static PostgresExtension postgresExtension = PostgresExtension.withoutRowLevelSecurity(
        PostgresDataDefinition.aggregateModules(PostgresSaaSDataDefinition.MODULE, TMailPostgresDomainDataDefinition.MODULE));

    private PostgresDomainMigrationProxyRepository testee;
    private PostgresSaaSAccountRepository saaSAccountRepository;
    private TmailPostgresDomainList domainList;

    @BeforeEach
    void setUp() throws Exception {
        testee = new PostgresDomainMigrationProxyRepository(postgresExtension.getDefaultPostgresExecutor());
        saaSAccountRepository = new PostgresSaaSAccountRepository(postgresExtension.getDefaultPostgresExecutor());
        domainList = new TmailPostgresDomainList(new InMemoryDNSService(), postgresExtension.getDefaultPostgresExecutor());
        domainList.configure(DomainListConfiguration.builder()
            .autoDetect(false)
            .autoDetectIp(false)
            .build());
    }

    @Override
    public DomainMigrationProxyRepository testee() {
        return testee;
    }

    @Test
    void isMigrationProxyEnabledShouldBeFalseWhenExistingDomain() throws Exception {
        domainList.addDomain(DOMAIN_A);

        assertThat(testee.isMigrationProxyEnabled(DOMAIN_A).block()).isFalse();
    }

    @Test
    void setMigrationProxyEnabledShouldNotCreateDomain() throws Exception {
        testee.setMigrationProxyEnabled(DOMAIN_A, true).block();

        assertThat(domainList.containsDomain(DOMAIN_A)).isFalse();
    }

    @Test
    void setMigrationProxyEnabledShouldNotAlterDomain() throws Exception {
        domainList.addDomain(DOMAIN_A);

        testee.setMigrationProxyEnabled(DOMAIN_A, true).block();

        assertThat(domainList.containsDomain(DOMAIN_A)).isTrue();
    }

    @Test
    void removingDomainShouldRemoveFlag() throws Exception {
        domainList.addDomain(DOMAIN_A);
        testee.setMigrationProxyEnabled(DOMAIN_A, true).block();

        domainList.removeDomain(DOMAIN_A);

        assertThat(testee.isMigrationProxyEnabled(DOMAIN_A).block()).isFalse();
    }

    @Test
    void updatingSaaSAccountShouldKeepFlag() {
        testee.setMigrationProxyEnabled(DOMAIN_A, true).block();

        Mono.from(saaSAccountRepository.setMailDnsConfigurationValidated(DOMAIN_A, true)).block();
        Mono.from(saaSAccountRepository.upsertSaasAccount(DOMAIN_A, new SaaSAccount(true, true, Set.of("ai.scribe")))).block();

        assertThat(testee.isMigrationProxyEnabled(DOMAIN_A).block()).isTrue();
    }
}
