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

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.dnsservice.api.InMemoryDNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.dkim.DomainDkimRepository;
import com.linagora.tmail.dkim.DomainDkimRepositoryContract;

class PostgresDomainDkimRepositoryTest implements DomainDkimRepositoryContract {
    @RegisterExtension
    static PostgresExtension postgresExtension = PostgresExtension.withoutRowLevelSecurity(TMailPostgresDomainDataDefinition.MODULE);

    private PostgresDomainDkimRepository testee;
    private TmailPostgresDomainList domainList;

    @BeforeEach
    void setUp() throws Exception {
        testee = new PostgresDomainDkimRepository(postgresExtension.getDefaultPostgresExecutor());
        domainList = new TmailPostgresDomainList(new InMemoryDNSService(), postgresExtension.getDefaultPostgresExecutor());
        domainList.configure(DomainListConfiguration.builder()
            .autoDetect(false)
            .autoDetectIp(false)
            .build());
    }

    @Override
    public DomainDkimRepository testee() {
        return testee;
    }

    @Test
    void storingDkimShouldNotCreateDomain() throws Exception {
        testee.store(DOMAIN_A, CONFIGURATION_1).block();

        assertThat(domainList.containsDomain(DOMAIN_A)).isFalse();
    }

    @Test
    void storingDkimShouldNotAlterDomain() throws Exception {
        domainList.addDomain(DOMAIN_A);

        testee.store(DOMAIN_A, CONFIGURATION_1).block();

        assertThat(domainList.containsDomain(DOMAIN_A)).isTrue();
    }

    @Test
    void removingDomainShouldRemoveDkim() throws Exception {
        domainList.addDomain(DOMAIN_A);
        testee.store(DOMAIN_A, CONFIGURATION_1).block();

        domainList.removeDomain(DOMAIN_A);

        assertThat(testee.get(DOMAIN_A).blockOptional()).isEmpty();
    }
}
