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

package com.linagora.tmail.imap.autocomplete;

import java.io.IOException;

import org.apache.james.imap.encode.ImapResponseComposer;
import org.apache.james.imap.encode.ImapResponseEncoder;

import com.linagora.tmail.imap.TMailImapStrings;

/**
 * {@code * X-TMAIL-AUTOCOMPLETE <nstring name> <string address>}
 */
public class AutocompleteResponseEncoder implements ImapResponseEncoder<AutocompleteResponse> {
    @Override
    public Class<AutocompleteResponse> acceptableMessages() {
        return AutocompleteResponse.class;
    }

    @Override
    public void encode(AutocompleteResponse response, ImapResponseComposer composer) throws IOException {
        composer.untagged();
        composer.message(TMailAutocompleteImapPackage.CAPABILITY);
        TMailImapStrings.nstring(composer, response.name());
        TMailImapStrings.string(composer, response.address().asString());
        composer.end();
    }
}
