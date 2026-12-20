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

import java.util.Optional;

import org.apache.james.core.MailAddress;
import org.apache.james.core.MaybeSender;
import org.apache.james.mime4j.dom.address.Mailbox;
import org.apache.james.mime4j.field.address.LenientAddressParser;
import org.apache.james.mime4j.stream.ParserCursor;
import org.apache.james.mime4j.util.ByteSequence;
import org.apache.james.mime4j.util.ContentUtil;
import org.apache.james.mime4j.util.MimeUtil;

import com.google.common.annotations.VisibleForTesting;

class FromField {
    @VisibleForTesting
    static final int MAX_LENGTH = 64 * 1024;

    /**
     * Reads the first address of a From field, without failing on a malformed one.
     *
     * @return empty when the first mailbox does not hold a valid address, or when the unfolded field is longer than 64K characters.
     */
    static Optional<MailAddress> firstAddress(String field) {
        String unfolded = MimeUtil.unfold(field);
        if (unfolded.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        // LenientAddressParser::parseAddressList(CharSequence) stops after field.length() bytes of the encoded field,
        // leaving the end of a field holding non-ASCII characters unread
        ByteSequence raw = ContentUtil.encode(unfolded);
        try {
            return LenientAddressParser.DEFAULT.parseAddressList(raw, new ParserCursor(0, raw.length()))
                .flatten()
                .stream()
                .findFirst()
                .map(Mailbox::getAddress)
                .flatMap(address -> MaybeSender.getMailSender(address).asOptional());
        } catch (RuntimeException e) {
            // As AddressFields of James: a field mime4j can not read holds no usable address
            return Optional.empty();
        }
    }
}
