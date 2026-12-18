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

package com.linagora.tmail.james.jmap;

import java.util.Comparator;

import org.apache.james.core.MailAddress;

public class MailAddressOrder {
    /**
     * Consistent with {@link MailAddress#equals}, which ignores case: sorted collections of addresses hold the same elements
     * as hashed ones.
     */
    public static final Comparator<MailAddress> CASE_INSENSITIVE = Comparator
        .comparing(MailAddress::getLocalPart, String.CASE_INSENSITIVE_ORDER)
        .thenComparing(address -> address.getDomain().asString());

    private MailAddressOrder() {
    }
}
