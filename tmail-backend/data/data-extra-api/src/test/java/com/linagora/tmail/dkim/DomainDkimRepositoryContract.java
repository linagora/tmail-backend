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

package com.linagora.tmail.dkim;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.james.core.Domain;
import org.junit.jupiter.api.Test;

public interface DomainDkimRepositoryContract {
    Domain DOMAIN_A = Domain.of("a.com");
    Domain DOMAIN_B = Domain.of("b.com");
    DomainDkimConfiguration CONFIGURATION_1 = new DomainDkimConfiguration("s1", "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----", "PUBA");
    DomainDkimConfiguration CONFIGURATION_2 = new DomainDkimConfiguration("s2", "-----BEGIN PRIVATE KEY-----\nBBBB\n-----END PRIVATE KEY-----", "PUBB");

    DomainDkimRepository testee();

    @Test
    default void getShouldReturnEmptyByDefault() {
        assertThat(testee().get(DOMAIN_A).blockOptional()).isEmpty();
    }

    @Test
    default void getShouldReturnStoredConfiguration() {
        testee().store(DOMAIN_A, CONFIGURATION_1).block();

        assertThat(testee().get(DOMAIN_A).blockOptional()).contains(CONFIGURATION_1);
    }

    @Test
    default void storeShouldOverridePreviousConfiguration() {
        testee().store(DOMAIN_A, CONFIGURATION_1).block();
        testee().store(DOMAIN_A, CONFIGURATION_2).block();

        assertThat(testee().get(DOMAIN_A).blockOptional()).contains(CONFIGURATION_2);
    }

    @Test
    default void getShouldNotReturnConfigurationOfOtherDomains() {
        testee().store(DOMAIN_A, CONFIGURATION_1).block();

        assertThat(testee().get(DOMAIN_B).blockOptional()).isEmpty();
    }

    @Test
    default void deleteShouldRemoveConfiguration() {
        testee().store(DOMAIN_A, CONFIGURATION_1).block();
        testee().delete(DOMAIN_A).block();

        assertThat(testee().get(DOMAIN_A).blockOptional()).isEmpty();
    }

    @Test
    default void deleteShouldBeIdempotent() {
        testee().delete(DOMAIN_A).block();

        assertThat(testee().get(DOMAIN_A).blockOptional()).isEmpty();
    }

    @Test
    default void deleteShouldNotAffectOtherDomains() {
        testee().store(DOMAIN_A, CONFIGURATION_1).block();
        testee().store(DOMAIN_B, CONFIGURATION_2).block();

        testee().delete(DOMAIN_A).block();

        assertThat(testee().get(DOMAIN_B).blockOptional()).contains(CONFIGURATION_2);
    }

    @Test
    default void storeShouldWorkAfterDelete() {
        testee().store(DOMAIN_A, CONFIGURATION_1).block();
        testee().delete(DOMAIN_A).block();
        testee().store(DOMAIN_A, CONFIGURATION_2).block();

        assertThat(testee().get(DOMAIN_A).blockOptional()).contains(CONFIGURATION_2);
    }
}
