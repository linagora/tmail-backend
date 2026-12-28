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

package com.linagora.tmail.saas.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.james.core.Domain;
import org.junit.jupiter.api.Test;

public interface DomainMigrationProxyRepositoryContract {
    Domain DOMAIN_A = Domain.of("a.com");
    Domain DOMAIN_B = Domain.of("b.com");

    DomainMigrationProxyRepository testee();

    @Test
    default void isEnabledShouldBeFalseByDefault() {
        assertThat(testee().isEnabled(DOMAIN_A).block()).isFalse();
    }

    @Test
    default void isEnabledShouldBeTrueWhenTurnedOn() {
        testee().setEnabled(DOMAIN_A, true).block();

        assertThat(testee().isEnabled(DOMAIN_A).block()).isTrue();
    }

    @Test
    default void isEnabledShouldBeFalseWhenTurnedOff() {
        testee().setEnabled(DOMAIN_A, true).block();
        testee().setEnabled(DOMAIN_A, false).block();

        assertThat(testee().isEnabled(DOMAIN_A).block()).isFalse();
    }

    @Test
    default void setEnabledShouldNotAffectOtherDomains() {
        testee().setEnabled(DOMAIN_A, true).block();

        assertThat(testee().isEnabled(DOMAIN_B).block()).isFalse();
    }
}
