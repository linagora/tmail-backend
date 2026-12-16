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

package com.linagora.tmail.rspamd;

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.apache.james.user.api.UsernameChangeTaskStep;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import reactor.core.publisher.Mono;

/**
 * Merges the per user Bayes Rspamd holds for the old name of a user into the one of its new name, so that the user
 * keeps what Rspamd learnt. Skipped, with a warning, only when Rspamd has no tmail plugin or no per user Bayes: the
 * rename carries on. Fails otherwise, for instance without the enable password or with the users on different Redis
 * shards.
 */
public class RspamdBayesUsernameChangeTaskStep implements UsernameChangeTaskStep {
    private static final Logger LOGGER = LoggerFactory.getLogger(RspamdBayesUsernameChangeTaskStep.class);

    private final RspamdPluginClient client;

    @Inject
    public RspamdBayesUsernameChangeTaskStep(RspamdPluginClient client) {
        this.client = client;
    }

    @Override
    public StepName name() {
        return new StepName("RspamdBayesUsernameChangeTaskStep");
    }

    @Override
    public int priority() {
        return 9;
    }

    @Override
    public Publisher<Void> changeUsername(Username oldUsername, Username newUsername) {
        if (!client.usesPerUserBayes()) {
            // James does not use per user Bayes: Rspamd holds no Bayes for the user, nor needs to be reachable
            return Mono.empty();
        }
        return client.renameBayes(oldUsername, newUsername)
            .onErrorResume(RspamdPluginClient.UnsupportedByRspamdException.class, e -> {
                LOGGER.warn("Rspamd Bayes of {} not moved to {}: {}", oldUsername.asString(), newUsername.asString(), e.getMessage());
                return Mono.empty();
            });
    }
}
