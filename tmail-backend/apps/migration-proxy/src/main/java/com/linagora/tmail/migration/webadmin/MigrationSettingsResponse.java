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

package com.linagora.tmail.migration.webadmin;

import java.util.Optional;

import com.linagora.tmail.migration.core.SmtpRelay;
import com.linagora.tmail.migration.core.SmtpRelay.Credentials;

record MigrationSettingsResponse(SmtpRelayResponse smtpRelay) {
    record SmtpRelayResponse(String host, int port, String tls, Optional<String> username, boolean passwordSet) {
    }

    static MigrationSettingsResponse from(SmtpRelay relay) {
        return new MigrationSettingsResponse(new SmtpRelayResponse(
            relay.address().getHostName(),
            relay.address().getPort(),
            relay.tls().asString(),
            relay.credentials().map(Credentials::username),
            relay.credentials().isPresent()));
    }
}
