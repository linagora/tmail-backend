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

package com.linagora.tmail.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.commons.configuration2.BaseHierarchicalConfiguration;
import org.junit.jupiter.api.Test;

class QuotaStatesConfigurationTest {
    @Test
    void shouldDefaultWhenEmpty() {
        assertThat(QuotaStatesConfiguration.from(new BaseHierarchicalConfiguration()))
            .isEqualTo(QuotaStatesConfiguration.DEFAULT);
    }

    @Test
    void shouldReadEveryKey() {
        BaseHierarchicalConfiguration configuration = new BaseHierarchicalConfiguration();
        configuration.addProperty("exchange", "twake-quota");
        configuration.addProperty("queue", "states");
        configuration.addProperty("deadLetterQueue", "states-dead-letter");

        assertThat(QuotaStatesConfiguration.from(configuration))
            .isEqualTo(new QuotaStatesConfiguration("twake-quota", "states", "states-dead-letter"));
    }

    @Test
    void shouldRejectABlankExchange() {
        BaseHierarchicalConfiguration configuration = new BaseHierarchicalConfiguration();
        configuration.addProperty("exchange", " ");

        assertThatThrownBy(() -> QuotaStatesConfiguration.from(configuration))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
