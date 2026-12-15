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

import static com.linagora.tmail.imap.TMailImapArguments.validate;

import java.util.Optional;

import org.apache.james.imap.api.ImapMessage;
import org.apache.james.imap.api.Tag;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.decode.DecodingException;
import org.apache.james.imap.decode.ImapRequestLineReader;
import org.apache.james.imap.decode.base.AbstractImapCommandParser;

import com.google.inject.Inject;
import com.linagora.tmail.imap.TMailImapArguments;
import com.linagora.tmail.james.jmap.model.Color;
import com.linagora.tmail.james.jmap.model.DisplayName;
import com.linagora.tmail.james.jmap.model.LabelDescription;

/**
 * {@code X-TMAIL-LABEL-CREATE <astring displayName> [<nastring color> [<nastring keyword> [<nastring description>]]]}
 */
public class LabelCreateCommandParser extends AbstractImapCommandParser {
    @Inject
    public LabelCreateCommandParser(StatusResponseFactory statusResponseFactory) {
        super(TMailLabelImapPackage.CREATE, statusResponseFactory);
    }

    @Override
    protected ImapMessage decode(ImapRequestLineReader request, Tag tag, ImapSession session) throws DecodingException {
        DisplayName displayName = validate(DisplayName.validate(request.astring()));
        Optional<Color> color = parseColor(TMailImapArguments.optionalTrailingNastring(request));
        Optional<String> keyword = parseKeyword(TMailImapArguments.optionalTrailingNastring(request));
        Optional<String> description = parseDescription(TMailImapArguments.optionalTrailingNastring(request));
        request.eol();
        return new LabelRequests.CreateRequest(tag, displayName, color, keyword, description);
    }

    private Optional<Color> parseColor(Optional<String> value) throws DecodingException {
        if (value.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(validate(Color.validate(value.get())));
    }

    private Optional<String> parseKeyword(Optional<String> value) throws DecodingException {
        if (value.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(LabelKeywords.parse(value.get()));
    }

    private Optional<String> parseDescription(Optional<String> value) throws DecodingException {
        if (value.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(validate(LabelDescription.validate(value.get())));
    }
}
