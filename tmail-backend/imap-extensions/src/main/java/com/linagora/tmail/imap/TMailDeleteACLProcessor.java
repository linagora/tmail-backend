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

import java.util.List;

import jakarta.inject.Inject;

import org.apache.james.imap.api.ImapConfiguration;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.main.PathConverter;
import org.apache.james.imap.processor.DeleteACLProcessor;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.user.api.UsersRepository;

import com.google.common.collect.ImmutableList;

/**
 * Administrators keep changing mailbox rights when impersonating a user or a team mailbox.
 * See {@link DelegatedRightsAdministration}.
 */
public class TMailDeleteACLProcessor extends DeleteACLProcessor {
    private final UsersRepository usersRepository;
    private List<String> imapAdminUsers;

    @Inject
    public TMailDeleteACLProcessor(MailboxManager mailboxManager, StatusResponseFactory factory,
                                 MetricFactory metricFactory, PathConverter.Factory pathConverterFactory,
                                 UsersRepository usersRepository) {
        super(mailboxManager, factory, metricFactory, pathConverterFactory);
        this.usersRepository = usersRepository;
        this.imapAdminUsers = ImmutableList.of();
    }

    @Override
    public void configure(ImapConfiguration imapConfiguration) {
        super.configure(imapConfiguration);
        this.imapAdminUsers = imapConfiguration.getAdminUsers();
    }

    @Override
    protected boolean mayChangeRights(ImapSession session) {
        return super.mayChangeRights(session)
            || DelegatedRightsAdministration.isLoggedInAsAdministrator(session, usersRepository, imapAdminUsers);
    }
}
