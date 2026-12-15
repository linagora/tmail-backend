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

package com.linagora.tmail.imap.label;

import org.apache.james.imap.api.display.HumanReadableText;
import org.apache.james.imap.decode.DecodingException;
import org.apache.james.jmap.core.Id;
import org.apache.james.jmap.mail.Keyword;

import scala.util.Either;

final class LabelKeywords {
    // The id of a label derives from its keyword (LabelId.fromKeyword): a keyword must be a valid JMAP id too.
    // Returns the flag name of the keyword: Keyword being a Scala value class, Java APIs take it as a String.
    static String parse(String value) throws DecodingException {
        Either<String, Keyword> keyword = Keyword.parse(value);
        if (keyword.isLeft()) {
            throw new DecodingException(HumanReadableText.ILLEGAL_ARGUMENTS, keyword.left().get());
        }
        if (Id.validate(keyword.right().get().flagName()).isLeft()) {
            throw new DecodingException(HumanReadableText.ILLEGAL_ARGUMENTS,
                "Invalid label keyword or id '" + value + "': it should only contain [#a-zA-Z0-9-_] and be no longer than 255 chars");
        }
        return keyword.right().get().flagName();
    }

    private LabelKeywords() {
    }
}
