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

package com.linagora.tmail.dkim;

import org.apache.james.core.Domain;

import reactor.core.publisher.Mono;

/**
 * Stores, for each domain, the DKIM material used to sign its outgoing emails.
 *
 * Distributed and Postgres implementations store it as extra columns of the {@code domains} table: removing a domain
 * thus also removes its DKIM configuration.
 */
public interface DomainDkimRepository {

    /**
     * @return the DKIM configuration of this domain, empty if none.
     */
    Mono<DomainDkimConfiguration> get(Domain domain);

    /**
     * Creates or replaces the DKIM configuration of this domain.
     */
    Mono<Void> store(Domain domain, DomainDkimConfiguration configuration);

    /**
     * Removes the DKIM configuration of this domain. Idempotent.
     */
    Mono<Void> delete(Domain domain);
}
