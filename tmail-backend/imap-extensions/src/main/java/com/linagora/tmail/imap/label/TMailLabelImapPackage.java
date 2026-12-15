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

import org.apache.james.imap.api.ImapCommand;
import org.apache.james.modules.protocols.ImapPackage;
import org.apache.james.utils.ClassName;

import com.google.common.collect.ImmutableList;
import com.google.inject.Inject;

/**
 * Exposes Twake Mail labels over IMAP. Enable it with
 * {@code <imapPackages>com.linagora.tmail.imap.label.TMailLabelImapPackage</imapPackages>}.
 */
public class TMailLabelImapPackage extends ImapPackage.Impl {
    public static final String CAPABILITY = "X-TMAIL-LABEL";
    public static final ImapCommand LIST = ImapCommand.authenticatedStateCommand(CAPABILITY + "-LIST");
    public static final ImapCommand CREATE = ImapCommand.authenticatedStateCommand(CAPABILITY + "-CREATE");
    public static final ImapCommand DELETE = ImapCommand.authenticatedStateCommand(CAPABILITY + "-DELETE");

    @Inject
    public TMailLabelImapPackage() {
        super(ImmutableList.of(
                new ClassName(LabelListProcessor.class.getCanonicalName()),
                new ClassName(LabelCreateProcessor.class.getCanonicalName()),
                new ClassName(LabelDeleteProcessor.class.getCanonicalName())),
            ImmutableList.of(
                new ClassName(LabelListCommandParser.class.getCanonicalName()),
                new ClassName(LabelCreateCommandParser.class.getCanonicalName()),
                new ClassName(LabelDeleteCommandParser.class.getCanonicalName())),
            ImmutableList.of(new ClassName(LabelResponseEncoder.class.getCanonicalName())));
    }
}
