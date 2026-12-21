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

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.UUID;

import org.apache.james.blob.api.BlobId;
import org.apache.james.blob.api.PlainBlobId;
import org.apache.james.core.Username;
import org.apache.james.mailbox.model.MessageId;

public class BlobIdTimeGenerator {
    public static final String BLOB_ID_GENERATING_FORMAT = "%d/%02d/%s/%s/%s";
    private static final String ALPHANUMERIC = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    // Derived from the owner and the message id: a second copy of the same message, or a retried one, overwrites the same blob
    static BlobId blobId(Clock clock, Username owner, MessageId messageId) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        UUID uuid = UUID.nameUUIDFromBytes((owner.asString() + "/" + messageId.serialize()).getBytes(StandardCharsets.UTF_8));

        return new PlainBlobId(String.format(BLOB_ID_GENERATING_FORMAT, now.getYear(), now.getMonthValue(),
            alphanumeric(uuid.getMostSignificantBits()), alphanumeric(uuid.getLeastSignificantBits()), uuid));
    }

    private static char alphanumeric(long bits) {
        return ALPHANUMERIC.charAt((int) Math.floorMod(bits, (long) ALPHANUMERIC.length()));
    }
}
