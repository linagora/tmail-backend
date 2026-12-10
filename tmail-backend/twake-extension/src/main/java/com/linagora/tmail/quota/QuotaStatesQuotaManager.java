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

import org.apache.james.core.quota.QuotaCountLimit;
import org.apache.james.core.quota.QuotaCountUsage;
import org.apache.james.core.quota.QuotaSizeLimit;
import org.apache.james.core.quota.QuotaSizeUsage;
import org.apache.james.mailbox.exception.MailboxException;
import org.apache.james.mailbox.model.Quota;
import org.apache.james.mailbox.model.QuotaRoot;
import org.apache.james.mailbox.quota.QuotaManager;
import org.reactivestreams.Publisher;

import reactor.core.publisher.Mono;

/**
 * Reports the storage quota of a mailbox as full when its Twake Quota pool or member is exceeded, so that TMail
 * refuses new messages with its over quota errors: a bounce on delivery, {@code OVERQUOTA} on IMAP, {@code overQuota}
 * on JMAP.
 */
public class QuotaStatesQuotaManager implements QuotaManager {
    private final QuotaManager delegate;
    private final QuotaStates states;

    public QuotaStatesQuotaManager(QuotaManager delegate, QuotaStates states) {
        this.delegate = delegate;
        this.states = states;
    }

    @Override
    public Quota<QuotaCountLimit, QuotaCountUsage> getMessageQuota(QuotaRoot quotaRoot) throws MailboxException {
        return delegate.getMessageQuota(quotaRoot);
    }

    @Override
    public Quota<QuotaSizeLimit, QuotaSizeUsage> getStorageQuota(QuotaRoot quotaRoot) throws MailboxException {
        return enforce(delegate.getStorageQuota(quotaRoot), states.isExceeded(quotaRoot).block());
    }

    @Override
    public Quotas getQuotas(QuotaRoot quotaRoot) throws MailboxException {
        return enforce(delegate.getQuotas(quotaRoot), states.isExceeded(quotaRoot).block());
    }

    @Override
    public Publisher<Quotas> getQuotasReactive(QuotaRoot quotaRoot) {
        return Mono.zip(Mono.from(delegate.getQuotasReactive(quotaRoot)), states.isExceeded(quotaRoot))
            .map(tuple -> enforce(tuple.getT1(), tuple.getT2()));
    }

    private Quotas enforce(Quotas quotas, boolean exceeded) {
        return new Quotas(quotas.getMessageQuota(), enforce(quotas.getStorageQuota(), exceeded));
    }

    /** A limit at the current usage refuses any new byte. */
    private Quota<QuotaSizeLimit, QuotaSizeUsage> enforce(Quota<QuotaSizeLimit, QuotaSizeUsage> storageQuota, boolean exceeded) {
        if (!exceeded) {
            return storageQuota;
        }
        return Quota.<QuotaSizeLimit, QuotaSizeUsage>builder()
            .used(storageQuota.getUsed())
            .computedLimit(QuotaSizeLimit.size(storageQuota.getUsed().asLong()))
            .limitsByScope(storageQuota.getLimitByScope())
            .build();
    }
}
