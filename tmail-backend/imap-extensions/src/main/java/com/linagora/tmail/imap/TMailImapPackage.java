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

import java.util.Map;

import org.apache.james.imap.processor.DeleteACLProcessor;
import org.apache.james.imap.processor.SetACLProcessor;
import org.apache.james.modules.protocols.ImapPackage;
import org.apache.james.utils.ClassName;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.inject.Inject;
import com.linagora.tmail.imap.autocomplete.TMailAutocompleteImapPackage;
import com.linagora.tmail.imap.label.TMailLabelImapPackage;
import com.linagora.tmail.imap.settings.TMailSettingsImapPackage;

public class TMailImapPackage extends ImapPackage.Impl {

    // The Twake Mail extensions come with TMail IMAP: no imapPackages entry of their own.
    static final ImapPackage AGGREGATE = ImapPackage.and(ImmutableList.of(new DefaultNoAuth(), new TMailImapAuthPackage(),
        new TMailAutocompleteImapPackage(), new TMailLabelImapPackage(), new TMailSettingsImapPackage()));
    // Administrators keep changing the rights of the mailboxes they impersonate
    private static final Map<ClassName, ClassName> PROCESSOR_OVERRIDES = ImmutableMap.of(
        new ClassName(SetACLProcessor.class.getCanonicalName()), new ClassName(TMailSetACLProcessor.class.getCanonicalName()),
        new ClassName(DeleteACLProcessor.class.getCanonicalName()), new ClassName(TMailDeleteACLProcessor.class.getCanonicalName()));

    @Inject
    public TMailImapPackage() {
        super(AGGREGATE.processors()
                .stream()
                .map(processor -> PROCESSOR_OVERRIDES.getOrDefault(processor, processor))
                .collect(ImmutableList.toImmutableList()),
            AGGREGATE.decoders()
                .stream().collect(ImmutableList.toImmutableList()),
            AGGREGATE.encoders()
                .stream().collect(ImmutableList.toImmutableList()));
    }
}
