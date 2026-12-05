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
 *  WARRANTY OF MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package org.apache.james.events;

import java.util.List;

import reactor.core.publisher.Mono;

public interface TmailGroupEventDispatcher {
    void start();

    Mono<Void> dispatch(byte[] serializedEvent, Event event);

    Mono<Void> dispatch(byte[] serializedEvent, List<Event> events);

    /**
     * Dispatches again an event of the dispatching failure dead letters: when it still can not be dispatched, it fails
     * without being stored again, the original dead letter being kept.
     */
    Mono<Void> reDispatch(byte[] serializedEvent, Event event);

    /**
     * Stores an event that can not be dispatched to the remote groups into the dispatching failure dead letters.
     */
    Mono<Void> storeUndispatchable(Event event, Throwable error);
}
