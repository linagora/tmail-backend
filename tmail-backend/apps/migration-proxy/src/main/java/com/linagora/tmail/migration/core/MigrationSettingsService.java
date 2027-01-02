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
import java.util.function.Function;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.domainlist.api.DomainListException;
import org.apache.james.rrt.api.RecipientRewriteTableException;
import org.apache.james.webadmin.service.DomainAliasService;

/**
 * Saving the migration settings of a domain makes the proxy manage it, deleting them makes it stop.
 * Each write can be retried: the settings are the first thing saved and the last one deleted.
 */
public class MigrationSettingsService {
    @FunctionalInterface
    private interface DomainListUpdate {
        void apply(Domain domain) throws DomainListException;
    }

    private static final boolean MANAGED = true;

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

    /**
     * @param relayFactory builds the relay to save, given the stored password
     */
    public synchronized void save(Domain domain, Function<Optional<EncryptedPassword>, SmtpRelay> relayFactory) throws DomainListException {
        smtpRelayRepository.save(domain, relayFactory.apply(storedPassword(domain))).block();
        startManaging(domain);
    }

    public synchronized void delete(Domain domain) throws DomainListException, RecipientRewriteTableException {
        if (findSmtpRelay(domain).isEmpty()) {
            return;
        }
        stopManaging(domain);
        domainAliasService.removeCorrespondingDomainAliases(domain);
        smtpRelayRepository.delete(domain).block();
    }

    private void startManaging(Domain domain) throws DomainListException {
        if (!isManaged(domain)) {
            updateDomainList(domain, domainList::addDomain, MANAGED);
        }
    }

    private void stopManaging(Domain domain) throws DomainListException {
        updateDomainList(domain, domainList::removeDomain, !MANAGED);
    }

    private void updateDomainList(Domain domain, DomainListUpdate update, boolean expectedState) throws DomainListException {
        try {
            update.apply(domain);
        } catch (DomainListException e) {
            if (isManaged(domain) != expectedState) {
                throw e;
            }
        }
    }

    private Optional<EncryptedPassword> storedPassword(Domain domain) {
        return findSmtpRelay(domain)
            .flatMap(SmtpRelay::credentials)
            .map(SmtpRelay.Credentials::password);
    }

    // containsDomain may answer from the read cache of the domain list
    private boolean isManaged(Domain domain) throws DomainListException {
        return domainList.getDomains().contains(domain);
    }
}
