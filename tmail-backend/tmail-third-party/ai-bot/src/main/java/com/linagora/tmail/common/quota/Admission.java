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

import java.util.Optional;

import com.google.common.base.Preconditions;

/**
 * The decision of the deployment's AI quota service about a piece of work: admitted, or refused with the window that
 * blocks it.
 */
public record Admission(Optional<QuotaRefusal> refusal) {
    public static final Admission ADMITTED = new Admission(Optional.empty());

    public static Admission refused(QuotaRefusal refusal) {
        return new Admission(Optional.of(refusal));
    }

    public Admission {
        Preconditions.checkNotNull(refusal, "'refusal' is mandatory");
    }

    public boolean admitted() {
        return refusal.isEmpty();
    }
}
