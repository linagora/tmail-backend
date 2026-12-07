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

import com.google.common.base.Preconditions;

/**
 * What the quota service decides when Mail asks whether a user may still consume.
 */
public sealed interface AdmissionDecision {
    /**
     * The work may go on.
     */
    record Admitted() implements AdmissionDecision {
    }

    /**
     * The user has used up a quota: the work must not start.
     */
    record Refused(QuotaRefusal refusal) implements AdmissionDecision {
        public Refused {
            Preconditions.checkNotNull(refusal);
        }
    }

    Admitted ADMITTED = new Admitted();
}
