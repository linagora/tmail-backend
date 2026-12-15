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

import org.apache.james.imap.api.ImapCommand;
import org.apache.james.modules.protocols.ImapPackage;
import org.apache.james.utils.ClassName;

import com.google.common.collect.ImmutableList;
import com.google.inject.Inject;

/**
 * Exposes Twake Mail settings over IMAP. Enable it with
 * {@code <imapPackages>com.linagora.tmail.imap.settings.TMailSettingsImapPackage</imapPackages>}.
 */
public class TMailSettingsImapPackage extends ImapPackage.Impl {
    public static final String CAPABILITY = "X-TMAIL-SETTINGS";
    public static final ImapCommand GET = ImapCommand.authenticatedStateCommand(CAPABILITY + "-GET");
    public static final ImapCommand SET = ImapCommand.authenticatedStateCommand(CAPABILITY + "-SET");

    @Inject
    public TMailSettingsImapPackage() {
        super(ImmutableList.of(
                new ClassName(SettingsGetProcessor.class.getCanonicalName()),
                new ClassName(SettingsSetProcessor.class.getCanonicalName())),
            ImmutableList.of(
                new ClassName(SettingsGetCommandParser.class.getCanonicalName()),
                new ClassName(SettingsSetCommandParser.class.getCanonicalName())),
            ImmutableList.of(new ClassName(SettingResponseEncoder.class.getCanonicalName())));
    }
}
