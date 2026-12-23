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

package com.linagora.tmail.webadmin.organisationtemplates;

import java.util.Comparator;
import java.util.List;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.exception.MailboxExistsException;
import org.apache.james.mailbox.model.MailboxACL;

import com.google.common.collect.ImmutableList;
import com.linagora.tmail.organisation.OrganisationFolders;

import reactor.core.publisher.Mono;

public class OrganisationTemplatesService {
    // Read, add and edit templates (an edit appends the new version, then removes the old one: i, t and e), keywords,
    // and \Seen: without s James strips \Seen on save, and \Seen is shared, so templates would show unread to everyone who reads them.
    // No k nor x: admins manage templates, not folders. No a: the ACL stays managed from webadmin.
    public static final MailboxACL.Rfc4314Rights ADMIN_RIGHTS = new MailboxACL.Rfc4314Rights(
        MailboxACL.Right.Lookup,
        MailboxACL.Right.Read,
        MailboxACL.Right.WriteSeenFlag,
        MailboxACL.Right.Write,
        MailboxACL.Right.Insert,
        MailboxACL.Right.DeleteMessages,
        MailboxACL.Right.PerformExpunge);

    private final MailboxManager mailboxManager;

    @Inject
    public OrganisationTemplatesService(MailboxManager mailboxManager) {
        this.mailboxManager = mailboxManager;
    }

    public Mono<Void> createTemplates(Domain domain) {
        return Mono.from(mailboxManager.createMailboxReactive(OrganisationFolders.templates(domain), ownerSession(domain)))
            .onErrorResume(MailboxExistsException.class, e -> Mono.empty())
            .then();
    }

    public Mono<Boolean> templatesExist(Domain domain) {
        return Mono.from(mailboxManager.mailboxExists(OrganisationFolders.templates(domain), ownerSession(domain)));
    }

    public Mono<List<Username>> listAdmins(Domain domain) {
        return Mono.from(mailboxManager.listRightsReactive(OrganisationFolders.templates(domain), ownerSession(domain)))
            .map(acl -> acl.getEntries().entrySet().stream()
                .filter(entry -> !entry.getKey().isNegative() && entry.getKey().getNameType() == MailboxACL.NameType.user)
                .filter(entry -> holdsAdminRights(entry.getValue()))
                .map(entry -> Username.of(entry.getKey().getName()))
                .filter(user -> !user.equals(OrganisationFolders.owner(domain)))
                .sorted(Comparator.comparing(Username::asString))
                .collect(ImmutableList.toImmutableList()));
    }

    public Mono<Void> grantAdmin(Domain domain, Username user) {
        return applyRights(domain, MailboxACL.command().forUser(user).rights(ADMIN_RIGHTS).asReplacement());
    }

    // Replacing with no rights removes the whole entry, rights granted outside webadmin included
    public Mono<Void> revokeAdmin(Domain domain, Username user) {
        return applyRights(domain, MailboxACL.command().forUser(user).noRights().asReplacement());
    }

    // An entry alone does not make an admin: James adds the lookup right here to the users granted rights on a sub-folder
    private boolean holdsAdminRights(MailboxACL.Rfc4314Rights rights) {
        return rights.list().containsAll(ADMIN_RIGHTS.list());
    }

    private Mono<Void> applyRights(Domain domain, MailboxACL.ACLCommand command) {
        return Mono.from(mailboxManager.applyRightsCommandReactive(OrganisationFolders.templates(domain), command, ownerSession(domain)));
    }

    private MailboxSession ownerSession(Domain domain) {
        return mailboxManager.createSystemSession(OrganisationFolders.owner(domain));
    }
}
