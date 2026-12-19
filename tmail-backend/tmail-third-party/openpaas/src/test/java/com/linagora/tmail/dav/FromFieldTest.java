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

package com.linagora.tmail.dav;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.apache.james.core.MailAddress;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FromFieldTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "bob@domain.tld",
        "Bob <bob@domain.tld>",
        "\"Bob, the (builder\" <bob@domain.tld>",
        "=?UTF-8?B?QsO2Yg==?= <bob@domain.tld>",
        "B\u00f6b <bob@domain.tld>",
        "Bob\r\n <bob@domain.tld>",
        "bob@domain.tld (Bob), alice@domain.tld",
        "Bob <bob@domain.tld>, Alice <alice@domain.tld>",
        "team: bob@domain.tld, alice@domain.tld;",
        "mailto:bob@domain.tld",
        "Bob <bob@domain.tld",
        "Bob <bob@domain.tld> (",
        "Bob [the builder <bob@domain.tld>"
    })
    void firstAddressShouldReadTheFirstMailbox(String from) throws Exception {
        assertThat(FromField.firstAddress(from)).contains(new MailAddress("bob@domain.tld"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "Bob",
        "undisclosed-recipients:;",
        "bob@domain.tld <bob@domain.tld>",
        "Bob (the builder <bob@domain.tld>",
        "Bob \"the builder <bob@domain.tld>"
    })
    void firstAddressShouldBeEmptyWhenTheFirstMailboxHasNoValidAddress(String from) {
        assertThat(FromField.firstAddress(from)).isEmpty();
    }

    @Test
    void firstAddressShouldReadTheFieldsOfTheMaximumLength() throws Exception {
        String mailbox = "Bob <bob@domain.tld>";
        String from = mailbox + "\r\n " + "(".repeat(FromField.MAX_LENGTH - mailbox.length() - 1);

        assertThat(FromField.firstAddress(from)).contains(new MailAddress("bob@domain.tld"));
    }

    @Test
    void firstAddressShouldBeEmptyWhenTheFieldIsTooLong() {
        String mailbox = "Bob <bob@domain.tld>";
        String from = mailbox + " ".repeat(FromField.MAX_LENGTH - mailbox.length() + 1);

        assertThat(FromField.firstAddress(from)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {FromField.MAX_LENGTH, 200_000})
    void firstAddressShouldReadUnclosedCommentsInABoundedTime(int length) {
        assertThat(Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2), () -> FromField.firstAddress("(".repeat(length))))
            .isEmpty();
    }
}
