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

package com.linagora.tmail.vault.blob;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;

import org.apache.james.core.Username;
import org.apache.james.mailbox.inmemory.InMemoryMessageId;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.utils.UpdatableTickingClock;
import org.junit.jupiter.api.Test;

class BlobIdTimeGeneratorTest {
    private static final Instant NOW = Instant.parse("2007-07-03T10:15:30.00Z");
    private static final Clock CLOCK = new UpdatableTickingClock(NOW);

    private static final Username OWNER = Username.of("bob@domain.tld");
    private static final Username OTHER_OWNER = Username.of("alice@domain.tld");
    private static final MessageId MESSAGE_ID = InMemoryMessageId.of(42);
    private static final MessageId OTHER_MESSAGE_ID = InMemoryMessageId.of(43);

    @Test
    void blobIdShouldReturnBlobIdFormattedWithYearAndMonthPrefix() {
        String blobId = BlobIdTimeGenerator.blobId(CLOCK, OWNER, MESSAGE_ID).asString();

        assertThat(blobId).matches("2007/07/[0-9A-Za-z]/[0-9A-Za-z]/[0-9a-f-]{36}");
    }

    @Test
    void blobIdShouldBeTheSameForTheSameOwnerAndMessage() {
        assertThat(BlobIdTimeGenerator.blobId(CLOCK, OWNER, MESSAGE_ID))
            .isEqualTo(BlobIdTimeGenerator.blobId(CLOCK, OWNER, MESSAGE_ID));
    }

    @Test
    void blobIdShouldDifferForAnotherOwner() {
        assertThat(BlobIdTimeGenerator.blobId(CLOCK, OWNER, MESSAGE_ID))
            .isNotEqualTo(BlobIdTimeGenerator.blobId(CLOCK, OTHER_OWNER, MESSAGE_ID));
    }

    @Test
    void blobIdShouldDifferForAnotherMessage() {
        assertThat(BlobIdTimeGenerator.blobId(CLOCK, OWNER, MESSAGE_ID))
            .isNotEqualTo(BlobIdTimeGenerator.blobId(CLOCK, OWNER, OTHER_MESSAGE_ID));
    }
}
