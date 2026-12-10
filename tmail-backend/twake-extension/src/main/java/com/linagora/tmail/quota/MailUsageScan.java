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

package com.linagora.tmail.quota;

import jakarta.inject.Inject;

import org.apache.james.mailbox.model.QuotaRoot;
import org.apache.james.mailbox.quota.UserQuotaRootResolver;
import org.apache.james.user.api.UsersRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxRepository;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Reports the size usage of every user and team mailbox. */
public class MailUsageScan {
    private static final Logger LOGGER = LoggerFactory.getLogger(MailUsageScan.class);
    private static final int CONCURRENCY = 4;

    private final UsersRepository usersRepository;
    private final UserQuotaRootResolver quotaRootResolver;
    private final TeamMailboxRepository teamMailboxRepository;
    private final MailUsageReporter reporter;

    @Inject
    public MailUsageScan(UsersRepository usersRepository, UserQuotaRootResolver quotaRootResolver,
                         TeamMailboxRepository teamMailboxRepository, MailUsageReporter reporter) {
        this.usersRepository = usersRepository;
        this.quotaRootResolver = quotaRootResolver;
        this.teamMailboxRepository = teamMailboxRepository;
        this.reporter = reporter;
    }

    /**
     * Emits {@code true} for each mailbox reported, {@code false} for each one whose report failed. Fails at once when
     * RabbitMQ cannot be reached, instead of waiting for the timeout of each report.
     */
    public Flux<Boolean> reportAll() {
        return reporter.declareExchange()
            .thenMany(Flux.defer(this::quotaRoots))
            .filter(MailUsageReporter::isReported)
            .flatMap(this::report, CONCURRENCY);
    }

    private Flux<QuotaRoot> quotaRoots() {
        return Flux.concat(
            Flux.from(usersRepository.listReactive()).map(quotaRootResolver::forUser),
            Flux.from(teamMailboxRepository.listTeamMailboxes()).map(TeamMailbox::quotaRoot));
    }

    private Mono<Boolean> report(QuotaRoot quotaRoot) {
        return reporter.report(quotaRoot)
            .thenReturn(true)
            .onErrorResume(error -> {
                LOGGER.warn("Could not report the mail usage of {}", quotaRoot.getValue(), error);
                return Mono.just(false);
            });
    }
}
