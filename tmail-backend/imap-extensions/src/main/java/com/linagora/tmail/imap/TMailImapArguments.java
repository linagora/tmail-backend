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

import java.util.Optional;

import org.apache.james.imap.api.display.HumanReadableText;
import org.apache.james.imap.decode.DecodingException;
import org.apache.james.imap.decode.ImapRequestLineReader;

import scala.util.Either;

/**
 * Parsing rules shared by the TMail IMAP extensions: arguments are astrings, NIL standing for an absent optional value,
 * and an argument the domain refuses is a syntax error (BAD).
 */
public final class TMailImapArguments {
    private static final String NIL = "NIL";

    public static Optional<String> nastring(ImapRequestLineReader request) throws DecodingException {
        char next = request.nextWordChar();
        if (next == '"' || next == '{') {
            return Optional.of(request.astring());
        }
        String atom = request.atom();
        if (NIL.equalsIgnoreCase(atom)) {
            return Optional.empty();
        }
        return Optional.of(atom);
    }

    /**
     * An optional trailing argument: absent at the end of the line.
     */
    public static Optional<String> optionalTrailingNastring(ImapRequestLineReader request) throws DecodingException {
        if (request.nextWordCharLenient().isEmpty()) {
            return Optional.empty();
        }
        return nastring(request);
    }

    public static <T> T validate(Either<? extends IllegalArgumentException, T> validation) throws DecodingException {
        if (validation.isLeft()) {
            throw new DecodingException(HumanReadableText.ILLEGAL_ARGUMENTS, validation.left().get().getMessage());
        }
        return validation.right().get();
    }

    private TMailImapArguments() {
    }
}
