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

package com.linagora.tmail.imap.settings;

import static com.linagora.tmail.imap.TMailImapArguments.validate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.apache.james.imap.api.ImapMessage;
import org.apache.james.imap.api.Tag;
import org.apache.james.imap.api.display.HumanReadableText;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.decode.DecodingException;
import org.apache.james.imap.decode.ImapRequestLineReader;
import org.apache.james.imap.decode.base.AbstractImapCommandParser;

import com.google.inject.Inject;
import com.linagora.tmail.imap.TMailImapArguments;
import com.linagora.tmail.james.jmap.settings.JmapSettings;
import com.linagora.tmail.james.jmap.settings.JmapSettingsKey;
import com.linagora.tmail.james.jmap.settings.JmapSettingsValue;

/**
 * {@code X-TMAIL-SETTINGS-SET <astring key> <nastring value> *(SP <astring key> <nastring value>)}: NIL removes the setting.
 */
public class SettingsSetCommandParser extends AbstractImapCommandParser {
    @Inject
    public SettingsSetCommandParser(StatusResponseFactory statusResponseFactory) {
        super(TMailSettingsImapPackage.SET, statusResponseFactory);
    }

    @Override
    protected ImapMessage decode(ImapRequestLineReader request, Tag tag, ImapSession session) throws DecodingException {
        Map<JmapSettingsKey, Optional<JmapSettingsValue>> changes = new LinkedHashMap<>();
        do {
            JmapSettingsKey key = validate(JmapSettingsKey.validate(request.astring()));
            Optional<JmapSettingsValue> value = parseValue(TMailImapArguments.nastring(request));
            if (changes.put(key, value) != null) {
                throw new DecodingException(HumanReadableText.ILLEGAL_ARGUMENTS, "Duplicated setting " + key.asString());
            }
            // Bound what is buffered before the repository checks the settings count
            if (changes.size() > JmapSettings.MAX_SETTINGS_COUNT()) {
                throw new DecodingException(HumanReadableText.ILLEGAL_ARGUMENTS, "Too many settings: at most " + JmapSettings.MAX_SETTINGS_COUNT());
            }
        } while (request.nextWordCharLenient().isPresent());
        request.eol();
        return new SettingsRequests.SetRequest(tag, changes);
    }

    private Optional<JmapSettingsValue> parseValue(Optional<String> value) throws DecodingException {
        if (value.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(validate(JmapSettingsValue.validate(value.get())));
    }
}
