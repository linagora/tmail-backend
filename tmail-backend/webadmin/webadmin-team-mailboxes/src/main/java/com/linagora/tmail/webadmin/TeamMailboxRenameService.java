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

package com.linagora.tmail.webadmin;

import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.core.quota.QuotaCountLimit;
import org.apache.james.core.quota.QuotaSizeLimit;
import org.apache.james.mailbox.exception.MailboxException;
import org.apache.james.mailbox.model.CurrentQuotas;
import org.apache.james.mailbox.model.Quota;
import org.apache.james.mailbox.model.QuotaOperation;
import org.apache.james.mailbox.model.QuotaRoot;
import org.apache.james.mailbox.quota.CurrentQuotaManager;
import org.apache.james.mailbox.quota.MaxQuotaManager;
import org.apache.james.task.Task;
import org.apache.james.util.ReactorUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.james.jmap.team.mailboxes.TeamMailboxIdentityRenamer;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxRepository;
import com.linagora.tmail.webadmin.quota.recompute.RecomputeQuotaTeamMailboxesService;

import reactor.core.publisher.Mono;

// Renames the team mailbox, then what is named after it and not handled by the repository: the JMAP identities and the quota.
public class TeamMailboxRenameService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TeamMailboxRenameService.class);

    private final TeamMailboxRepository teamMailboxRepository;
    private final MaxQuotaManager maxQuotaManager;
    private final CurrentQuotaManager currentQuotaManager;
    private final RecomputeQuotaTeamMailboxesService recomputeQuotaService;
    private final TeamMailboxIdentityRenamer identityRenamer;

    @Inject
    public TeamMailboxRenameService(TeamMailboxRepository teamMailboxRepository,
                                    MaxQuotaManager maxQuotaManager,
                                    CurrentQuotaManager currentQuotaManager,
                                    RecomputeQuotaTeamMailboxesService recomputeQuotaService,
                                    TeamMailboxIdentityRenamer identityRenamer) {
        this.teamMailboxRepository = teamMailboxRepository;
        this.maxQuotaManager = maxQuotaManager;
        this.currentQuotaManager = currentQuotaManager;
        this.recomputeQuotaService = recomputeQuotaService;
        this.identityRenamer = identityRenamer;
    }

    public Mono<Void> rename(TeamMailbox from, TeamMailbox to) {
        return Mono.from(teamMailboxRepository.renameTeamMailbox(from, to))
            .then(Mono.defer(() -> Mono.from(identityRenamer.rename(from, to))))
            .then(moveMaxQuotas(from.quotaRoot(), to.quotaRoot()))
            .then(Mono.defer(() -> fixCurrentQuotas(from, to)));
    }

    // The folder renaming already moves the usage between the quota roots: this is a safety net, the quota recomputation
    // task can repair the usage, so that a failure there does not fail the renaming.
    private Mono<Void> fixCurrentQuotas(TeamMailbox from, TeamMailbox to) {
        return Mono.defer(() -> recomputeCurrentQuotas(to))
            .onErrorResume(e -> {
                LOGGER.warn("Failed to recompute the current quotas of {} after renaming {}: run the team mailbox quota recomputation task",
                    to.asString(), from.asString(), e);
                return Mono.empty();
            })
            .then(Mono.defer(() -> resetCurrentQuotas(from.quotaRoot())))
            .onErrorResume(e -> {
                LOGGER.warn("Failed to release the current quotas of the former {} quota root after renaming it into {}: no team mailbox " +
                        "uses it anymore, the team mailbox quota recomputation task repairs it once a team mailbox is created with this name",
                    from.asString(), to.asString(), e);
                return Mono.empty();
            });
    }

    private Mono<Void> moveMaxQuotas(QuotaRoot from, QuotaRoot to) {
        return Mono.<Void>fromRunnable(() -> {
            try {
                moveMaxMessage(from, to);
                moveMaxStorage(from, to);
            } catch (MailboxException e) {
                throw new RuntimeException(e);
            }
        }).subscribeOn(ReactorUtils.BLOCKING_CALL_WRAPPER);
    }

    // A limit left on the destination quota root, by a team mailbox formerly holding the new name, is not inherited
    private void moveMaxMessage(QuotaRoot from, QuotaRoot to) throws MailboxException {
        Optional<QuotaCountLimit> maxMessage = Optional.ofNullable(maxQuotaManager.listMaxMessagesDetails(from).get(Quota.Scope.User));
        if (maxMessage.isPresent()) {
            maxQuotaManager.setMaxMessage(to, maxMessage.get());
            maxQuotaManager.removeMaxMessage(from);
        } else {
            maxQuotaManager.removeMaxMessage(to);
        }
    }

    private void moveMaxStorage(QuotaRoot from, QuotaRoot to) throws MailboxException {
        Optional<QuotaSizeLimit> maxStorage = Optional.ofNullable(maxQuotaManager.listMaxStorageDetails(from).get(Quota.Scope.User));
        if (maxStorage.isPresent()) {
            maxQuotaManager.setMaxStorage(to, maxStorage.get());
            maxQuotaManager.removeMaxStorage(from);
        } else {
            maxQuotaManager.removeMaxStorage(to);
        }
    }

    // No folder is left under the old quota root: its usage is released
    private Mono<Void> resetCurrentQuotas(QuotaRoot quotaRoot) {
        return Mono.from(currentQuotaManager.getCurrentQuotas(quotaRoot))
            .filter(currentQuotas -> !currentQuotas.equals(CurrentQuotas.emptyQuotas()))
            .flatMap(currentQuotas -> Mono.from(currentQuotaManager.decrease(new QuotaOperation(quotaRoot, currentQuotas.count(), currentQuotas.size()))));
    }

    private Mono<Void> recomputeCurrentQuotas(TeamMailbox teamMailbox) {
        return recomputeQuotaService.recompute(teamMailbox, new RecomputeQuotaTeamMailboxesService.Context())
            .filter(Task.Result.COMPLETED::equals)
            .switchIfEmpty(Mono.error(() -> new RuntimeException("Failed to recompute the current quotas of " + teamMailbox.asString())))
            .then();
    }
}
