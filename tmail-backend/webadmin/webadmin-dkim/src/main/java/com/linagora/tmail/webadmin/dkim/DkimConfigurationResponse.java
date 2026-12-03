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
 *******************************************************************/

package com.linagora.tmail.webadmin.dkim;

import org.apache.james.core.Domain;

/**
 * The private key is write-only: it is never returned. Instead we expose the public key and the DNS record to publish.
 */
public record DkimConfigurationResponse(String selector, String publicKey, DnsRecord dnsRecord) {
    public record DnsRecord(String name, String type, String value) {
    }

    public static String dnsRecordName(Domain domain, String selector) {
        return selector + "._domainkey." + domain.asString();
    }

    public static DkimConfigurationResponse from(Domain domain, String selector, String publicKey) {
        return new DkimConfigurationResponse(selector, publicKey,
            new DnsRecord(dnsRecordName(domain, selector), "TXT", "v=DKIM1; k=rsa; p=" + publicKey));
    }
}
