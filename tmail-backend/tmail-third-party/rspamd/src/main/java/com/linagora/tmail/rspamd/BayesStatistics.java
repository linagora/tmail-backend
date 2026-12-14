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

import java.util.Optional;

/**
 * The messages Rspamd learnt for the per user Bayes of a user. Rspamd classifies with it once both counts reach
 * min_learns.
 */
public record BayesStatistics(long learnedSpam, long learnedHam, Optional<Integer> minLearns) {
    public boolean active() {
        int threshold = minLearns.orElse(0);
        return learnedSpam >= threshold && learnedHam >= threshold;
    }
}
