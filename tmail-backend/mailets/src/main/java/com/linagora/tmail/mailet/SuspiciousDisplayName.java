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

package com.linagora.tmail.mailet;

import jakarta.inject.Inject;

import org.apache.james.rrt.api.RecipientRewriteTable;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;

import com.unboundid.ldap.sdk.LDAPConnectionPool;

/**
 * The former name of {@link LdapSuspiciousDisplayName}, kept so that existing mailet container configurations go on
 * working.
 */
public class SuspiciousDisplayName extends LdapSuspiciousDisplayName {
    @Inject
    public SuspiciousDisplayName(LDAPConnectionPool ldapConnectionPool,
                                 LdapRepositoryConfiguration configuration,
                                 RecipientRewriteTable recipientRewriteTable) {
        super(ldapConnectionPool, configuration, recipientRewriteTable);
    }
}
