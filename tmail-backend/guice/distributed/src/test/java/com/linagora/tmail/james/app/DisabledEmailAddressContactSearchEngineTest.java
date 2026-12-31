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

package com.linagora.tmail.james.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.jmap.api.model.AccountId;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.james.jmap.contact.ContactFields;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class DisabledEmailAddressContactSearchEngineTest {
    private static final Domain DOMAIN = Domain.of("linagora.com");
    private static final AccountId ACCOUNT_ID = AccountId.fromUsername(Username.of("bob@linagora.com"));
    private static final String ADDRESS_BOOK_ID = "collected";

    private final DisabledEmailAddressContactSearchEngine testee = new DisabledEmailAddressContactSearchEngine();

    @Test
    void indexShouldBeIgnored() throws Exception {
        ContactFields fields = alice();

        assertThatCode(() -> Flux.concat(
                testee.index(ACCOUNT_ID, fields),
                testee.index(ACCOUNT_ID, fields, ADDRESS_BOOK_ID),
                testee.index(DOMAIN, fields))
            .blockLast())
            .doesNotThrowAnyException();
    }

    @Test
    void updateShouldBeIgnored() throws Exception {
        ContactFields fields = alice();

        assertThatCode(() -> Flux.concat(
                testee.update(ACCOUNT_ID, fields),
                testee.update(ACCOUNT_ID, fields, ADDRESS_BOOK_ID),
                testee.update(DOMAIN, fields))
            .blockLast())
            .doesNotThrowAnyException();
    }

    @Test
    void deleteShouldBeIgnored() throws Exception {
        MailAddress address = alice().address();

        assertThatCode(() -> Flux.concat(
                testee.delete(ACCOUNT_ID, address),
                testee.delete(ACCOUNT_ID, address, ADDRESS_BOOK_ID),
                testee.delete(DOMAIN, address))
            .blockLast())
            .doesNotThrowAnyException();
    }

    @Test
    void autoCompleteShouldReturnNothingAfterIndexing() throws Exception {
        Mono.from(testee.index(ACCOUNT_ID, alice())).block();

        assertThat(Flux.from(testee.autoComplete(ACCOUNT_ID, "alice", 10)).collectList().block())
            .isEmpty();
    }

    private static ContactFields alice() throws Exception {
        return new ContactFields(new MailAddress("alice@linagora.com"), "Alice", "");
    }
}
