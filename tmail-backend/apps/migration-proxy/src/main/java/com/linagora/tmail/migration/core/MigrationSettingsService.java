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

import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.domainlist.api.DomainListException;
import org.apache.james.rrt.api.RecipientRewriteTableException;
import org.apache.james.webadmin.service.DomainAliasService;

/**
 * Keeps the domains managed by the proxy in line with their migration settings: a domain is managed as long as it
 * has some. Each write can be retried: the settings are the first thing saved and the last one deleted.
 */
public class MigrationSettingsService {
    private final SmtpRelayRepository smtpRelayRepository;
    private final DomainList domainList;
    private final DomainAliasService domainAliasService;

    @Inject
    public MigrationSettingsService(SmtpRelayRepository smtpRelayRepository, DomainList domainList, DomainAliasService domainAliasService) {
        this.smtpRelayRepository = smtpRelayRepository;
        this.domainList = domainList;
        this.domainAliasService = domainAliasService;
    }

    public Optional<SmtpRelay> findSmtpRelay(Domain domain) {
        return smtpRelayRepository.find(domain).blockOptional();
    }

    public void save(Domain domain, SmtpRelay smtpRelay) throws DomainListException {
        smtpRelayRepository.save(domain, smtpRelay).block();
        if (!isManaged(domain)) {
            domainList.addDomain(domain);
        }
    }

    public void delete(Domain domain) throws DomainListException, RecipientRewriteTableException {
        if (findSmtpRelay(domain).isEmpty()) {
            return;
        }
        if (isManaged(domain)) {
            domainList.removeDomain(domain);
        }
        domainAliasService.removeCorrespondingDomainAliases(domain);
        smtpRelayRepository.delete(domain).block();
    }

    // containsDomain may answer from the read cache of the domain list
    private boolean isManaged(Domain domain) throws DomainListException {
        return domainList.getDomains().contains(domain);
    }
}
