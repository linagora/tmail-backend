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

package com.linagora.tmail.imap;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.events.EventBus;
import org.apache.james.events.EventListener;
import org.apache.james.jmap.InjectionKeys;
import org.apache.james.jmap.change.AccountIdRegistrationKey;
import org.apache.james.utils.GuiceProbe;

import reactor.core.publisher.Mono;

public class JmapEventBusProbe implements GuiceProbe {
    private final EventBus jmapEventBus;

    @Inject
    public JmapEventBusProbe(@Named(InjectionKeys.JMAP) EventBus jmapEventBus) {
        this.jmapEventBus = jmapEventBus;
    }

    /**
     * Collects the JMAP events of an account, as JMAP push does.
     */
    public List<Event> listen(Username username) {
        List<Event> events = new CopyOnWriteArrayList<>();
        Mono.from(jmapEventBus.register(
                (EventListener.ReactiveEventListener) event -> Mono.fromRunnable(() -> events.add(event)),
                AccountIdRegistrationKey.of(username)))
            .block();
        return events;
    }
}
