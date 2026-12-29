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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.james.core.Domain;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.domainlist.api.DomainListException;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.rrt.api.RecipientRewriteTable;
import org.apache.james.rrt.lib.Mapping;
import org.apache.james.rrt.lib.MappingSource;
import org.apache.james.rrt.memory.MemoryRecipientRewriteTable;
import org.apache.james.util.Host;
import org.apache.james.webadmin.service.DomainAliasService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.fge.lambdas.Throwing;
import com.linagora.tmail.migration.core.SmtpRelay.Tls;

import reactor.core.publisher.Mono;

class MigrationSettingsServiceTest {
    private static class SlowDomainList extends MemoryDomainList {
        private final CountDownLatch additionStarted = new CountDownLatch(1);

        private SlowDomainList() {
            super(mock(DNSService.class));
        }

        @Override
        public void addDomain(Domain domain) throws DomainListException {
            if (domain.equals(CUSTOMER)) {
                additionStarted.countDown();
                Throwing.runnable(() -> Thread.sleep(ADDITION_DURATION_MS)).run();
            }
            super.addDomain(domain);
        }

        private void addDomainRightAway(Domain domain) throws DomainListException {
            super.addDomain(domain);
        }
    }

    private static final Domain CUSTOMER = Domain.of("customer.tld");
    private static final SmtpRelay RELAY = new SmtpRelay(Host.from("192.0.2.10", 25), Tls.NONE, Optional.empty());
    private static final int ADDITION_DURATION_MS = 500;

    private SlowDomainList domainList;
    private MigrationSettingsService service;

    @BeforeEach
    void setUp() throws Exception {
        domainList = new SlowDomainList();
        domainList.configure(DomainListConfiguration.builder().cacheEnabled(true).build());
        service = service(new MemorySmtpRelayRepository(), new MemoryRecipientRewriteTable());
    }

    private MigrationSettingsService service(SmtpRelayRepository repository, RecipientRewriteTable recipientRewriteTable) {
        return new MigrationSettingsService(repository, domainList, new DomainAliasService(recipientRewriteTable, domainList));
    }

    @Test
    void domainShouldNotStayManagedWithoutSettingsWhenDeletedDuringASave() throws Exception {
        CompletableFuture<Void> save = CompletableFuture.runAsync(Throwing.runnable(() -> service.save(CUSTOMER, storedPassword -> RELAY)));
        domainList.additionStarted.await();
        service.delete(CUSTOMER);
        save.join();

        assertThat(service.findSmtpRelay(CUSTOMER)).isEmpty();
        assertThat(domainList.getDomains()).doesNotContain(CUSTOMER);
    }

    @Test
    void saveShouldSucceedWhenTheDomainIsAddedByAnotherRequestMeanwhile() throws Exception {
        domainList.configure(DomainListConfiguration.DEFAULT);
        CompletableFuture<Void> save = CompletableFuture.runAsync(Throwing.runnable(() -> service.save(CUSTOMER, storedPassword -> RELAY)));
        domainList.additionStarted.await();
        domainList.addDomainRightAway(CUSTOMER);

        assertThatCode(save::join).doesNotThrowAnyException();
        assertThat(service.findSmtpRelay(CUSTOMER)).contains(RELAY);
        assertThat(domainList.getDomains()).contains(CUSTOMER);
    }

    @Test
    void saveShouldFailWhenTheDomainCouldNotBeAdded() throws Exception {
        MemoryDomainList failingDomainList = new MemoryDomainList(mock(DNSService.class)) {
            @Override
            public void addDomain(Domain domain) throws DomainListException {
                if (domain.equals(CUSTOMER)) {
                    throw new DomainListException("addition failure");
                }
                super.addDomain(domain);
            }
        };
        failingDomainList.configure(DomainListConfiguration.DEFAULT);
        MigrationSettingsService failingService = new MigrationSettingsService(new MemorySmtpRelayRepository(), failingDomainList,
            new DomainAliasService(new MemoryRecipientRewriteTable(), failingDomainList));

        assertThatThrownBy(() -> failingService.save(CUSTOMER, storedPassword -> RELAY)).hasMessage("addition failure");
    }

    @Test
    void domainShouldNotBeManagedWhenItsSettingsCouldNotBeSaved() throws Exception {
        MigrationSettingsService failingService = service(new MemorySmtpRelayRepository() {
            @Override
            public Mono<Void> save(Domain domain, SmtpRelay relay) {
                return Mono.error(new RuntimeException("save failure"));
            }
        }, new MemoryRecipientRewriteTable());

        assertThatThrownBy(() -> failingService.save(CUSTOMER, storedPassword -> RELAY)).hasMessage("save failure");

        assertThat(domainList.getDomains()).doesNotContain(CUSTOMER);
    }

    @Test
    void deleteShouldBeRetriedWhenTheAliasesCouldNotBeRemoved() throws Exception {
        AtomicBoolean failing = new AtomicBoolean(true);
        MemoryRecipientRewriteTable recipientRewriteTable = new MemoryRecipientRewriteTable() {
            @Override
            public void removeMapping(MappingSource source, Mapping mapping) {
                if (failing.get()) {
                    throw new RuntimeException("alias failure");
                }
                super.removeMapping(source, mapping);
            }
        };
        MappingSource source = MappingSource.fromDomain(CUSTOMER);
        recipientRewriteTable.addMapping(source, Mapping.domainAlias(Domain.of("other.tld")));
        MigrationSettingsService failingService = service(new MemorySmtpRelayRepository(), recipientRewriteTable);
        failingService.save(CUSTOMER, storedPassword -> RELAY);
        assertThatThrownBy(() -> failingService.delete(CUSTOMER)).hasMessage("alias failure");

        failing.set(false);
        failingService.delete(CUSTOMER);

        assertThat(recipientRewriteTable.getStoredMappings(source).asStream()).isEmpty();
        assertThat(failingService.findSmtpRelay(CUSTOMER)).isEmpty();
    }

    @Test
    void deleteShouldApplyRightAwayWithTheReadCacheOfTheDomainList() throws Exception {
        service.save(CUSTOMER, storedPassword -> RELAY);

        service.delete(CUSTOMER);

        assertThat(domainList.containsDomain(CUSTOMER)).isFalse();
        assertThat(domainList.getDomains()).doesNotContain(CUSTOMER);
    }
}
