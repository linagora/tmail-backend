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

import org.apache.james.imap.api.ImapCommand;
import org.apache.james.modules.protocols.ImapPackage;
import org.apache.james.utils.ClassName;

import com.google.common.collect.ImmutableList;
import com.google.inject.Inject;

/**
 * Exposes Twake Mail contact autocomplete over IMAP. Enable it with
 * {@code <imapPackages>com.linagora.tmail.imap.autocomplete.TMailAutocompleteImapPackage</imapPackages>}.
 */
public class TMailAutocompleteImapPackage extends ImapPackage.Impl {
    public static final String CAPABILITY = "X-TMAIL-AUTOCOMPLETE";
    public static final ImapCommand AUTOCOMPLETE = ImapCommand.authenticatedStateCommand(CAPABILITY);

    @Inject
    public TMailAutocompleteImapPackage() {
        super(ImmutableList.of(new ClassName(AutocompleteProcessor.class.getCanonicalName())),
            ImmutableList.of(new ClassName(AutocompleteCommandParser.class.getCanonicalName())),
            ImmutableList.of(new ClassName(AutocompleteResponseEncoder.class.getCanonicalName())));
    }
}
