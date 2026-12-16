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

import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.rrt.api.RecipientRewriteTable;
import org.apache.james.user.ldap.LDAPConnectionFactory;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;

import com.google.common.annotations.VisibleForTesting;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;

/**
 * Flags the display names of local users, searched in LDAP: see {@link LdapDisplayNameUsurpationDetector}.
 *
 * <pre><code>
 * &lt;!-- userBase from LdapRepositoryConfiguration, default stop words --&gt;
 * &lt;mailet match="LdapSuspiciousDisplayName" class="SetMimeHeader"&gt;
 *   &lt;name&gt;X-Suspicious-DisplayName&lt;/name&gt;&lt;value&gt;true&lt;/value&gt;
 * &lt;/mailet&gt;
 *
 * &lt;!-- explicit userBase, custom stop words and mail attribute --&gt;
 * &lt;mailet match="LdapSuspiciousDisplayName=ou=people,dc=james,dc=org?stopWords=Mr,Mme,Mrs,Dr&amp;mailAttribute=mailPrimaryAddress"
 *   class="SetMimeHeader"&gt; ... &lt;/mailet&gt;
 * </code></pre>
 */
public class LdapSuspiciousDisplayName extends AbstractSuspiciousDisplayName {
    private final LDAPConnectionPool ldapConnectionPool;
    private final LdapRepositoryConfiguration configuration;
    private final RecipientRewriteTable recipientRewriteTable;

    @Inject
    public LdapSuspiciousDisplayName(LDAPConnectionPool ldapConnectionPool,
                                 LdapRepositoryConfiguration configuration,
                                 RecipientRewriteTable recipientRewriteTable) {
        this.ldapConnectionPool = ldapConnectionPool;
        this.configuration = configuration;
        this.recipientRewriteTable = recipientRewriteTable;
    }

    @VisibleForTesting
    public LdapSuspiciousDisplayName(LdapRepositoryConfiguration configuration, RecipientRewriteTable recipientRewriteTable) throws LDAPException {
        this(new LDAPConnectionFactory(configuration).getLdapConnectionPool(), configuration, recipientRewriteTable);
    }

    @Override
    protected DisplayNameUsurpationDetector createDetector(String base, String queryString) {
        return new LdapDisplayNameUsurpationDetector(ldapConnectionPool, configuration, recipientRewriteTable,
            Optional.of(base).filter(value -> !value.isEmpty()),
            parseParameter(queryString, "mailAttribute"),
            getMailetContext()::isLocalServer);
    }
}
