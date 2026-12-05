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

import java.util.Collection;

import org.apache.james.core.Username;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.user.api.UsersRepository;
import org.apache.james.user.api.UsersRepositoryException;

/**
 * James refuses ACL changes from a delegated session. Administrators, of the users repository
 * ({@code usersrepository.xml}) or of the IMAP server ({@code auth.adminUsers.adminUser} of {@code imapserver.xml}),
 * keep changing the rights of the mailboxes of the user or of the team mailbox they impersonate: migrations rely on it.
 */
final class DelegatedRightsAdministration {
    private DelegatedRightsAdministration() {
    }

    static boolean isLoggedInAsAdministrator(ImapSession session, UsersRepository usersRepository, Collection<String> imapAdminUsers) {
        MailboxSession mailboxSession = session.getMailboxSession();
        return mailboxSession != null && mailboxSession.getLoggedInUser()
            .map(loggedInUser -> isAdministrator(loggedInUser, usersRepository, imapAdminUsers))
            .orElse(false);
    }

    private static boolean isAdministrator(Username user, UsersRepository usersRepository, Collection<String> imapAdminUsers) {
        if (imapAdminUsers.contains(user.asString())) {
            return true;
        }
        try {
            return usersRepository.isAdministrator(user);
        } catch (UsersRepositoryException e) {
            return false;
        }
    }
}
