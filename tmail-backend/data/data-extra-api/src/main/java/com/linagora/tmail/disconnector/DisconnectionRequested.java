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

package com.linagora.tmail.disconnector;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.apache.james.core.Username;
import org.apache.james.events.Event;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;

public record DisconnectionRequested(EventId eventId, Set<Username> usernames) implements Event {
    public static DisconnectionRequested of(Set<Username> usernames) {
        return new DisconnectionRequested(EventId.random(), usernames);
    }

    private static final Username USERNAME = Username.of("disconnector");

    public boolean targetsAllUsers() {
        return usernames.isEmpty();
    }

    @Override
    public Username getUsername() {
        return USERNAME;
    }

    @Override
    public boolean isNoop() {
        return false;
    }

    @Override
    public EventId getEventId() {
        return eventId;
    }

    // An empty set targets all users: only a set of at least two users is split, into two non empty halves
    @Override
    public Optional<List<Event>> splitInHalf() {
        if (usernames.size() < 2) {
            return Optional.empty();
        }
        List<Username> users = ImmutableList.copyOf(usernames);
        int half = users.size() / 2;
        return Optional.of(ImmutableList.of(
            of(ImmutableSet.copyOf(users.subList(0, half))),
            of(ImmutableSet.copyOf(users.subList(half, users.size())))));
    }
}
