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

package com.linagora.tmail.saas.filter;

import static com.linagora.tmail.saas.api.SaaSAccountRepositoryContract.BOB;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.saas.api.memory.MemorySaaSAccountRepository;
import com.linagora.tmail.saas.model.SaaSAccount;

import reactor.core.publisher.Mono;

class SaaSScribeEnabledTest {
    private MemorySaaSAccountRepository saaSAccountRepository;
    private SaaSScribeEnabled testee;

    @BeforeEach
    void setUp() {
        saaSAccountRepository = new MemorySaaSAccountRepository();
        testee = new SaaSScribeEnabled(saaSAccountRepository);
    }

    @Test
    void shouldReturnTrueWhenScribeIsEnabledForTheUser() {
        Mono.from(saaSAccountRepository.upsertSaasAccount(BOB, new SaaSAccount(false, true, Set.of(SaaSScribeEnabled.FEATURE)))).block();

        assertThat(testee.isEligible(BOB).block()).isTrue();
    }

    @Test
    void shouldReturnFalseWhenScribeIsDisabledForAPayingUser() {
        Mono.from(saaSAccountRepository.upsertSaasAccount(BOB, new SaaSAccount(false, true, Set.of("other.feature")))).block();

        assertThat(testee.isEligible(BOB).block()).isFalse();
    }

    @Test
    void shouldFallBackToTheDomainAccount() {
        Mono.from(saaSAccountRepository.upsertSaasAccount(BOB.getDomainPart().get(), new SaaSAccount(false, true, Set.of(SaaSScribeEnabled.FEATURE)))).block();

        assertThat(testee.isEligible(BOB).block()).isTrue();
    }

    @Test
    void shouldReturnFalseWhenNoSaaSAccountStored() {
        assertThat(testee.isEligible(BOB).block()).isFalse();
    }
}
