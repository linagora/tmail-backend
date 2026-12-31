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

import jakarta.inject.Inject;

import org.apache.james.core.Username;

import com.linagora.tmail.migration.core.MigrationProxyConfiguration.Target;

import reactor.core.publisher.Mono;

/**
 * Picks the side a given user should be routed to: new when the user has been migrated, old otherwise.
 * Each proxied protocol keeps its own old/new {@link Backend} pair.
 */
public class BackendResolver {
    private final MigratedUsersRepository migratedUsersRepository;

    @Inject
    public BackendResolver(MigratedUsersRepository migratedUsersRepository) {
        this.migratedUsersRepository = migratedUsersRepository;
    }

    public Mono<Target> resolveTarget(Username username) {
        return migratedUsersRepository.isMigrated(username)
            .map(migrated -> migrated ? Target.NEW : Target.OLD);
    }
}
