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

package com.linagora.tmail.saas.api.memory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.james.core.Domain;

import com.linagora.tmail.saas.api.DomainMigrationProxyRepository;

import reactor.core.publisher.Mono;

public class MemoryDomainMigrationProxyRepository implements DomainMigrationProxyRepository {
    private final Map<Domain, Boolean> store = new ConcurrentHashMap<>();

    @Override
    public Mono<Boolean> isMigrationProxyEnabled(Domain domain) {
        return Mono.fromCallable(() -> store.getOrDefault(domain, false));
    }

    @Override
    public Mono<Void> setMigrationProxyEnabled(Domain domain, boolean enabled) {
        return Mono.fromRunnable(() -> store.put(domain, enabled));
    }
}
