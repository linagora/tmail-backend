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

package com.linagora.tmail.common.chatlanguagemodel;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.apache.james.core.Username;
import org.junit.jupiter.api.Test;

class AiCallTest {
    private static final Username BOB = Username.of("bob@domain.tld");

    @Test
    void customerIdShouldBeTheEmailOfTheUser() {
        assertThat(AiCall.scribe(BOB).customerId()).isEqualTo("email:bob@domain.tld");
    }

    @Test
    void mailClassifierShouldBeASystemCall() {
        assertThat(AiCall.mailClassifier(BOB).metadata())
            .isEqualTo(Map.of("service_detail", "mail.classifier", "initiator", "system"));
    }

    @Test
    void replySuggestionShouldBeAUserCall() {
        assertThat(AiCall.replySuggestion(BOB).metadata())
            .isEqualTo(Map.of("service_detail", "mail.suggestion", "initiator", "user"));
    }

    @Test
    void scribeShouldBeAUserCall() {
        assertThat(AiCall.scribe(BOB).metadata())
            .isEqualTo(Map.of("service_detail", "mail.scribe", "initiator", "user"));
    }

    @Test
    void botShouldBeAUserCall() {
        assertThat(AiCall.bot(BOB).metadata())
            .isEqualTo(Map.of("service_detail", "mail.bot", "initiator", "user"));
    }

    @Test
    void headersShouldNameTheUserAndTheCall() {
        assertThat(AiCall.mailClassifier(BOB).headers())
            .isEqualTo(Map.of(
                "x-litellm-customer-id", "email:bob@domain.tld",
                "x-twake-service-detail", "mail.classifier",
                "x-twake-initiator", "system"));
    }

    @Test
    void headersShouldNotNameAUserWhoseAddressIsNotAscii() {
        assertThat(AiCall.bot(Username.of("bob@grå.example")).headers())
            .isEqualTo(Map.of(
                "x-twake-service-detail", "mail.bot",
                "x-twake-initiator", "user"));
    }
}
