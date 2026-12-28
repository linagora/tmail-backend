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

package com.linagora.tmail.migration.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.james.core.Domain;

import reactor.core.publisher.Mono;

public class MemorySmtpRelayRepository implements SmtpRelayRepository {
    private final Map<Domain, SmtpRelay> relays = new ConcurrentHashMap<>();

    @Override
    public Mono<Void> save(Domain domain, SmtpRelay relay) {
        return Mono.fromRunnable(() -> relays.put(domain, relay));
    }

    @Override
    public Mono<SmtpRelay> find(Domain domain) {
        return Mono.fromCallable(() -> relays.get(domain));
    }

    @Override
    public Mono<Void> delete(Domain domain) {
        return Mono.fromRunnable(() -> relays.remove(domain));
    }
}
