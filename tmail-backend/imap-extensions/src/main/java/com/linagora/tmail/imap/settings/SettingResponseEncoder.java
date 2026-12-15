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

import java.io.IOException;

import org.apache.james.imap.encode.ImapResponseComposer;
import org.apache.james.imap.encode.ImapResponseEncoder;

import com.linagora.tmail.imap.TMailImapStrings;

/**
 * {@code * X-TMAIL-SETTINGS <string key> <nstring value> <READ-ONLY / READ-WRITE>}
 */
public class SettingResponseEncoder implements ImapResponseEncoder<SettingResponse> {
    public static final String READ_ONLY = "READ-ONLY";
    public static final String READ_WRITE = "READ-WRITE";

    @Override
    public Class<SettingResponse> acceptableMessages() {
        return SettingResponse.class;
    }

    @Override
    public void encode(SettingResponse response, ImapResponseComposer composer) throws IOException {
        composer.untagged();
        composer.message(TMailSettingsImapPackage.CAPABILITY);
        TMailImapStrings.string(composer, response.key());
        TMailImapStrings.nstring(composer, response.value());
        composer.message(response.readOnly() ? READ_ONLY : READ_WRITE);
        composer.end();
    }
}
