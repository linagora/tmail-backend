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

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.james.core.MailAddress;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MailAddressOrderTest {
    @ParameterizedTest
    @CsvSource({
        "bob@domain.tld, bob@domain.tld",
        "bob@domain.tld, BOB@Domain.TLD",
        "bob@domain.tld, alice@domain.tld",
        "bob@domain.tld, bob@other.tld",
        "a~@domain.tld, b_@domain.tld",
        "\u017Fam@domain.tld, sam@domain.tld",
        "\u00C9ric@domain.tld, \u00E9ric@domain.tld",
        "\u0130da@domain.tld, ida@domain.tld"
    })
    void orderShouldBeConsistentWithEquals(String left, String right) throws Exception {
        MailAddress address = new MailAddress(left);
        MailAddress other = new MailAddress(right);

        assertThat(MailAddressOrder.CASE_INSENSITIVE.compare(address, other) == 0).isEqualTo(address.equals(other));
        assertThat(MailAddressOrder.CASE_INSENSITIVE.compare(other, address) == 0).isEqualTo(other.equals(address));
    }
}
