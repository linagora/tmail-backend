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

package com.linagora.tmail.james.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.linagora.tmail.james.app.PostgresTmailConfiguration.EventBusImpl;
import com.linagora.tmail.james.jmap.contact.InMemoryEmailAddressContactSearchEngineModule;

class PostgresTmailServerContactSearchEngineTest {
    @Test
    void inMemoryEventBusShouldUseTheInMemoryContactSearchEngine() {
        assertThat(PostgresTmailServer.chooseNonOpenSearchContactSearchEngineModule(EventBusImpl.IN_MEMORY))
            .isInstanceOf(InMemoryEmailAddressContactSearchEngineModule.class);
    }

    @ParameterizedTest
    @EnumSource(value = EventBusImpl.class, names = {"RABBITMQ", "RABBITMQ_AND_REDIS"})
    void distributedEventBusShouldNotUseTheNodeLocalContactSearchEngine(EventBusImpl eventBusImpl) {
        assertThat(PostgresTmailServer.chooseNonOpenSearchContactSearchEngineModule(eventBusImpl))
            .isInstanceOf(DisabledEmailAddressContactSearchEngineModule.class);
    }
}
