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

import org.apache.mailet.Experimental;

import com.linagora.tmail.james.jmap.contact.EmailAddressContactSearchEngine;

/**
 * Flags, for each recipient, the display names of its contacts: see {@link ContactDisplayNameUsurpationDetector}.
 * A drop-in replacement of {@link LdapSuspiciousDisplayName}, not relying on LDAP.
 *
 * <p>Experimental: a new implementation, to be proven on real contact books. A name the contact index can not search
 * (eg: Chinese ideographs, which the autocompletion drops as single characters) is not protected.</p>
 *
 * <pre><code>
 * &lt;mailet match="ContactSuspiciousDisplayName" class="SetMimeHeader"&gt;
 *   &lt;name&gt;X-Suspicious-DisplayName&lt;/name&gt;&lt;value&gt;true&lt;/value&gt;
 * &lt;/mailet&gt;
 *
 * &lt;!-- custom stop words --&gt;
 * &lt;mailet match="ContactSuspiciousDisplayName=?stopWords=Mr,Mme,Mrs,Dr" class="SetMimeHeader"&gt; ... &lt;/mailet&gt;
 * </code></pre>
 */
@Experimental
public class ContactSuspiciousDisplayName extends AbstractSuspiciousDisplayName {
    private final EmailAddressContactSearchEngine contactSearchEngine;

    @Inject
    public ContactSuspiciousDisplayName(EmailAddressContactSearchEngine contactSearchEngine) {
        this.contactSearchEngine = contactSearchEngine;
    }

    @Override
    protected DisplayNameUsurpationDetector createDetector(MatcherCondition condition) {
        return new ContactDisplayNameUsurpationDetector(contactSearchEngine);
    }
}
