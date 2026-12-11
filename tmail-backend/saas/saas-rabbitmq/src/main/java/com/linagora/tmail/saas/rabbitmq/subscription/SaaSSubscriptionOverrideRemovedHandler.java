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

package com.linagora.tmail.saas.rabbitmq.subscription;

import org.apache.james.core.Username;
import org.apache.james.mailbox.quota.MaxQuotaManager;
import org.apache.james.mailbox.quota.UserQuotaRootResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.rate.limiter.api.RateLimitingRepository;
import com.linagora.tmail.saas.api.SaaSAccountRepository;

import reactor.core.publisher.Mono;

// The member is back on their organization's plan: dropping the account and limits
// `subscription.changed` set for them lets the domain's apply again.
public class SaaSSubscriptionOverrideRemovedHandler implements SaaSMessageHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(SaaSSubscriptionOverrideRemovedHandler.class);

    private final SaaSAccountRepository saasAccountRepository;
    private final MaxQuotaManager maxQuotaManager;
    private final UserQuotaRootResolver userQuotaRootResolver;
    private final RateLimitingRepository rateLimitingRepository;

    public SaaSSubscriptionOverrideRemovedHandler(SaaSAccountRepository saasAccountRepository,
                                                  MaxQuotaManager maxQuotaManager,
                                                  UserQuotaRootResolver userQuotaRootResolver,
                                                  RateLimitingRepository rateLimitingRepository) {
        this.saasAccountRepository = saasAccountRepository;
        this.maxQuotaManager = maxQuotaManager;
        this.userQuotaRootResolver = userQuotaRootResolver;
        this.rateLimitingRepository = rateLimitingRepository;
    }

    @Override
    public Mono<Void> handleMessage(byte[] message) {
        return Mono.fromCallable(() -> SaaSSubscriptionDeserializer.parseAMQPOverrideRemovedMessage(message))
            .flatMap(this::handleMessage);
    }

    public Mono<Void> handleMessage(SaaSSubscriptionOverrideRemovedMessage message) {
        Username username = Username.of(message.internalEmail());
        return Mono.from(saasAccountRepository.deleteSaaSAccount(username))
            .then(Mono.from(maxQuotaManager.removeMaxStorageReactive(userQuotaRootResolver.forUser(username))))
            .then(Mono.from(rateLimitingRepository.revokeRateLimiting(username)))
            .doOnSuccess(any -> LOGGER.info("Removed the subscription override of user: {}", username));
    }
}
