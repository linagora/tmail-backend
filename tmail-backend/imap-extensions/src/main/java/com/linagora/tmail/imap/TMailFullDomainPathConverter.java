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
import java.util.Optional;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.imap.main.PathConverter;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.model.MailboxPath;

import com.google.common.base.Joiner;
import com.google.common.base.Splitter;
import com.google.common.collect.Iterables;
import com.linagora.tmail.organisation.OrganisationFolders;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxNameSpace;

public class TMailFullDomainPathConverter extends TMailPathConverter implements PathConverter {
    protected TMailFullDomainPathConverter(MailboxSession mailboxSession) {
        super(mailboxSession);
    }

    public Optional<String> mailboxName(boolean relative, MailboxPath path, MailboxSession session) {
        if (path.getNamespace().equalsIgnoreCase(TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE())
            || path.getNamespace().equalsIgnoreCase(OrganisationFolders.NAMESPACE())) {
            // Because internal and external representations of a team mailbox, or an organisation folder, differ, we need to convert
            // the local path like MailboxPath(namespace="#Teammailbox", user="team-mailbox@<domain>", name="<teamXXX>/<folder>")
            // to the external representation '#TeamMailbox/<teamXXX>@<domain>/<folder>'.
            Domain domain = path.getUser().getDomainPart()
                .orElseThrow(() -> new IllegalArgumentException("The full domain version of the path converter does not allow missing domains!"));
            return Optional.of(domainQualifiedName(path, domain, session));
        } else {
            return defaultpathConverter.mailboxName(relative, path, session);
        }
    }

    /// Convert external representation like {@code '#TeamMailbox/<teamXXX>@<domain>/<folder>'} to local path
    /// {@code MailboxPath(namespace="#Teammailbox", user="team-mailbox@<domain>", name="<teamXXX>/<folder>")}.
    /// This is essentially the reverse option to {@link #mailboxName(boolean, MailboxPath, MailboxSession)}, but
    /// for external TeamMailbox representations specifically.
    protected MailboxPath getTeamMailboxPath(String externalMailboxName) {
        return fullDomainPath(externalMailboxName, TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE(), TeamMailbox.TEAM_MAILBOX_LOCAL_PART());
    }

    /// The organisation folders are named as the team mailboxes: {@code '#OrganisationFolders/<folder>@<domain>/<sub folder>'}.
    @Override
    protected MailboxPath getOrganisationFolderPath(String externalMailboxName) {
        return fullDomainPath(externalMailboxName, OrganisationFolders.NAMESPACE(), OrganisationFolders.OWNER_LOCAL_PART());
    }

    private MailboxPath fullDomainPath(String externalMailboxName, String namespace, String ownerLocalPart) {
        List<String> externalMailboxNameParts = Splitter.on(mailboxSession.getPathDelimiter())
                .splitToList(externalMailboxName);
        if (externalMailboxNameParts.size() < 2) {
            throw new IllegalArgumentException("Invalid single part external mailbox name.");
        }

        List<String> usernameDomain = Splitter.on("@").splitToList(externalMailboxNameParts.get(1));
        if (!externalMailboxNameParts.getFirst().equalsIgnoreCase(namespace)) {
            throw new IllegalArgumentException("Cannot get internal path in " + namespace + " for something that is not in it!");
        }
        if (usernameDomain.size() < 2) {
            throw new IllegalArgumentException("The full domain version of the path converter does not allow missing domains!");
        }

        String escapedDomain = usernameDomain.get(1);
        String domain = unescapeDomain(escapedDomain);
        String team = usernameDomain.getFirst();
        String folder = Joiner.on(mailboxSession.getPathDelimiter()).join(Iterables.skip(externalMailboxNameParts, 2));

        return new MailboxPath(
                namespace,
                Username.from(ownerLocalPart, Optional.of(domain)),
                team + (folder.isEmpty() ? "" : mailboxSession.getPathDelimiter() + folder)
        );
    }
}
