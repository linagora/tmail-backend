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

package com.linagora.tmail.common.quota;

import com.linagora.tmail.common.chatlanguagemodel.AiCall;

import reactor.core.publisher.Mono;

/**
 * Asks whether background work may consume the AI quota of its user before starting it: the AI gateway never refuses
 * work that nobody is waiting for.
 *
 * <p>Implementations never fail: when the decision can not be had, the work is admitted.</p>
 */
@FunctionalInterface
public interface AiAdmission {
    AiAdmission ADMIT_ALL = call -> Mono.just(Admission.ADMITTED);

    Mono<Admission> admit(AiCall call);
}
