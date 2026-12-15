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

package com.linagora.tmail.imap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import org.apache.james.imap.encode.ImapResponseComposer;
import org.apache.james.imap.message.BytesBackedLiteral;

import com.google.common.base.CharMatcher;

/**
 * Encoding rules shared by the TMail IMAP extensions: a value is a quoted string, or a literal when a quoted
 * string can not carry it (CR, LF), and an absent value is NIL.
 */
public final class TMailImapStrings {
    private static final CharMatcher NOT_QUOTABLE = CharMatcher.anyOf("\r\n");

    public static ImapResponseComposer string(ImapResponseComposer composer, String value) throws IOException {
        if (NOT_QUOTABLE.matchesAnyOf(value)) {
            return composer.literal(BytesBackedLiteral.of(value.replace('\0', ' ').getBytes(StandardCharsets.UTF_8)));
        }
        return composer.quote(value);
    }

    public static ImapResponseComposer nstring(ImapResponseComposer composer, Optional<String> value) throws IOException {
        if (value.isEmpty()) {
            return composer.nil();
        }
        return string(composer, value.get());
    }

    private TMailImapStrings() {
    }
}
