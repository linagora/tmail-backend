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

import org.apache.commons.lang3.StringUtils;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.imap.api.display.ModifiedUtf7;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.main.PathConverter;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.model.MailboxConstants;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.search.MailboxQuery;
import org.apache.james.mailbox.model.search.PrefixedRegex;
import org.apache.james.mailbox.model.search.Wildcard;

import com.google.common.base.Joiner;
import com.google.common.base.Splitter;
import com.google.common.collect.Iterables;
import com.google.common.escape.Escaper;
import com.google.common.escape.Escapers;
import com.linagora.tmail.organisation.OrganisationFolders;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxNameSpace;

public class TMailPathConverter implements PathConverter {
    private static final String TEAM_DOMAIN_SEPARATOR = "@";

    protected final MailboxSession mailboxSession;
    protected final PathConverter defaultpathConverter;
    protected final Escaper domainEscaper;

    protected TMailPathConverter(MailboxSession mailboxSession) {
        this.mailboxSession = mailboxSession;
        this.defaultpathConverter = PathConverter.Factory.DEFAULT.forSession(mailboxSession);
        this.domainEscaper = Escapers.builder()
            .addEscape(mailboxSession.getPathDelimiter(), "__")
            .addEscape('_', "_-")
            .build();
    }

    public MailboxPath buildFullPath(String mailboxName) {
        return domainScopedPath(mailboxName)
            .orElseGet(() -> defaultpathConverter.buildFullPath(mailboxName));
    }

    public Optional<String> mailboxName(boolean relative, MailboxPath path, MailboxSession session) {
        if (isDomainScopedNamespace(path.getNamespace())) {
            return domainScopedName(path, session);
        } else {
            return defaultpathConverter.mailboxName(relative, path, session);
        }
    }

    // The team mailboxes and the organisation folders belong to a system user of a domain: they are named the same way
    private static boolean isDomainScopedNamespace(String namespace) {
        return namespace.equalsIgnoreCase(TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE())
            || namespace.equalsIgnoreCase(OrganisationFolders.NAMESPACE());
    }

    private Optional<MailboxPath> domainScopedPath(String mailboxName) {
        if (isInTeamMailboxNamespace(mailboxName)) {
            return Optional.of(getTeamMailboxPath(mailboxName));
        }
        if (isInOrganisationFoldersNamespace(mailboxName)) {
            return Optional.of(getOrganisationFolderPath(mailboxName));
        }
        return Optional.empty();
    }

    // Team mailboxes of the session domain keep the short '#TeamMailbox.<team>' form. Team mailboxes of
    // another domain are qualified with their domain: '#TeamMailbox.<team>@<escaped domain>.<folder>'.
    // Organisation folders likewise: '#OrganisationFolders.<folder>', '#OrganisationFolders.<folder>@<escaped domain>.<sub folder>'.
    private Optional<String> domainScopedName(MailboxPath scopedPath, MailboxSession session) {
        if (belongsToSessionDomain(scopedPath, session)) {
            return Optional.of(scopedPath.getNamespace() + session.getPathDelimiter() + scopedPath.getName());
        }
        return scopedPath.getUser().getDomainPart()
            .map(domain -> domainQualifiedName(scopedPath, domain, session));
    }

    private boolean belongsToSessionDomain(MailboxPath scopedPath, MailboxSession session) {
        return scopedPath.getUser().getDomainPart().equals(session.getUser().getDomainPart());
    }

    protected String domainQualifiedName(MailboxPath scopedPath, Domain domain, MailboxSession session) {
        List<String> mailboxNameParts = Splitter.on(session.getPathDelimiter()).splitToList(scopedPath.getName());
        String team = mailboxNameParts.getFirst();
        String folder = Joiner.on(session.getPathDelimiter()).join(Iterables.skip(mailboxNameParts, 1));

        String qualifiedTeam = scopedPath.getNamespace() + session.getPathDelimiter() + team + TEAM_DOMAIN_SEPARATOR + domainEscaper.escape(domain.asString());
        if (folder.isEmpty()) {
            return qualifiedTeam;
        }
        return qualifiedTeam + session.getPathDelimiter() + folder;
    }

    protected String unescapeDomain(String escapedDomain) {
        return escapedDomain.replace("__", String.valueOf(MailboxConstants.FOLDER_DELIMITER))
            .replace("_-", "_");
    }

    @Override
    public MailboxQuery mailboxQuery(String finalReferencename, String mailboxName, ImapSession session) {
        MailboxSession mailboxSession = session.getMailboxSession();
        // The parser already decodes the reference name, not the pattern
        String decodedMailboxName = ModifiedUtf7.decodeModifiedUTF7(mailboxName);

        Optional<MailboxPath> referencePath = domainScopedPath(finalReferencename);
        if (referencePath.isPresent()) {
            MailboxPath scopedPath = referencePath.get();

            return MailboxQuery.builder()
                .userAndNamespaceFrom(scopedPath)
                .expression(new PrefixedRegex(
                    scopedPath.getName(),
                    decodedMailboxName,
                    mailboxSession.getPathDelimiter()))
                .build();
        }

        Optional<MailboxPath> namePath = StringUtils.isEmpty(finalReferencename) ? domainScopedPath(decodedMailboxName) : Optional.empty();
        if (namePath.isPresent()) {
            MailboxPath scopedPath = namePath.get();

            if (StringUtils.equals(scopedPath.getName(), "*")) {
                return MailboxQuery.builder()
                    .userAndNamespaceFrom(scopedPath)
                    .expression(Wildcard.INSTANCE)
                    .build();
            }
            return MailboxQuery.builder()
                .userAndNamespaceFrom(scopedPath)
                .expression(new PrefixedRegex("", scopedPath.getName(), mailboxSession.getPathDelimiter()))
                .build();
        }

        return defaultpathConverter.mailboxQuery(finalReferencename, mailboxName, session);
    }

    private boolean isInTeamMailboxNamespace(String mailboxName) {
        return startsWithNamespace(mailboxName, TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE(), mailboxSession.getPathDelimiter());
    }

    private boolean isInOrganisationFoldersNamespace(String mailboxName) {
        return startsWithNamespace(mailboxName, OrganisationFolders.NAMESPACE(), mailboxSession.getPathDelimiter());
    }

    // A name belongs to a namespace only when its first segment is that namespace: "#TeamMailboxes" is a personal folder.
    static boolean startsWithNamespace(String mailboxName, String namespace, char delimiter) {
        return StringUtils.equalsIgnoreCase(mailboxName, namespace)
            || StringUtils.startsWithIgnoreCase(mailboxName, namespace + delimiter);
    }

    protected MailboxPath getTeamMailboxPath(String absolutePath) {
        return domainScopedPath(absolutePath, TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE(), TeamMailbox.TEAM_MAILBOX_LOCAL_PART());
    }

    protected MailboxPath getOrganisationFolderPath(String absolutePath) {
        return domainScopedPath(absolutePath, OrganisationFolders.NAMESPACE(), OrganisationFolders.OWNER_LOCAL_PART());
    }

    private MailboxPath domainScopedPath(String absolutePath, String namespace, String ownerLocalPart) {
        List<String> mailboxPathParts = Splitter.on(mailboxSession.getPathDelimiter()).splitToList(absolutePath);
        List<String> teamAndDomain = Splitter.on(TEAM_DOMAIN_SEPARATOR).limit(2)
            .splitToList(Iterables.get(mailboxPathParts, 1, ""));
        if (teamAndDomain.size() == 2) {
            return domainQualifiedPath(namespace, ownerLocalPart, teamAndDomain.getFirst(), teamAndDomain.get(1), Iterables.skip(mailboxPathParts, 2));
        }
        String mailboxName = Joiner.on(mailboxSession.getPathDelimiter()).join(Iterables.skip(mailboxPathParts, 1));
        return new MailboxPath(namespace, Username.from(ownerLocalPart, mailboxSession.getUser().getDomainPart().map(Domain::asString)), mailboxName);
    }

    // Team names, and organisation folder names, can not contain '@': a first segment carrying one is qualified with the domain.
    private MailboxPath domainQualifiedPath(String namespace, String ownerLocalPart, String team, String escapedDomain, Iterable<String> folderParts) {
        String mailboxName = Joiner.on(mailboxSession.getPathDelimiter()).join(Iterables.concat(List.of(team), folderParts));
        Username owner = Username.from(ownerLocalPart, Optional.of(unescapeDomain(escapedDomain)));
        return new MailboxPath(namespace, owner, mailboxName);
    }
}
