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

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.james.backends.cassandra.CassandraCluster;
import org.apache.james.backends.cassandra.CassandraClusterExtension;
import org.apache.james.dnsservice.api.InMemoryDNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.dkim.DomainDkimRepository;
import com.linagora.tmail.dkim.DomainDkimRepositoryContract;

class CassandraDomainDkimRepositoryTest implements DomainDkimRepositoryContract {
    @RegisterExtension
    static CassandraClusterExtension cassandraCluster = new CassandraClusterExtension(TMailCassandraDomainListDataDefinition.MODULE);

    private CassandraDomainDkimRepository testee;
    private TmailCassandraDomainList domainList;

    @BeforeEach
    void setUp(CassandraCluster cassandra) throws Exception {
        testee = new CassandraDomainDkimRepository(cassandra.getConf());
        domainList = new TmailCassandraDomainList(new InMemoryDNSService(), cassandra.getConf());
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
