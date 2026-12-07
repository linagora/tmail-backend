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

package com.linagora.tmail.saas.model;

import java.util.Set;

/**
 * @param features names of the features the subscription grants, e.g. {@code ai.scribe}: gating a new feature needs
 *                 no schema change.
 */
public record SaaSAccount(boolean canUpgrade, boolean isPaying, Set<String> features) {
    public static SaaSAccount DEFAULT = new SaaSAccount(true, false, Set.of());

    public SaaSAccount {
        features = Set.copyOf(features);
    }

    public SaaSAccount(boolean canUpgrade, boolean isPaying) {
        this(canUpgrade, isPaying, Set.of());
    }

    public boolean hasFeature(String feature) {
        return features.contains(feature);
    }
}
