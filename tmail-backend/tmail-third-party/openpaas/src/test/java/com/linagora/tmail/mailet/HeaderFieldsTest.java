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

package com.linagora.tmail.mailet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import java.util.stream.Collectors;

import jakarta.mail.internet.MimeUtility;

import org.junit.jupiter.api.Test;

class HeaderFieldsTest {
    @Test
    void unfoldShouldBehaveAsJakartaMail() {
        String[] tokens = {" ", "\t", "\r\n", "\r\n ", "\r", "\n", "\\", "a", "code:value"};
        Random random = new Random(42);

        for (int i = 0; i < 20_000; i++) {
            String field = random.ints(1 + random.nextInt(20), 0, tokens.length)
                .mapToObj(token -> tokens[token])
                .collect(Collectors.joining());

            assertThat(HeaderFields.unfold(field)).as(field).isEqualTo(MimeUtility.unfold(field));
        }
    }
}
