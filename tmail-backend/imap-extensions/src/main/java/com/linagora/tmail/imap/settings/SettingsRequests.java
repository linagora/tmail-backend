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

package com.linagora.tmail.imap.settings;

import java.util.Map;
import java.util.Optional;

import org.apache.james.imap.api.Tag;
import org.apache.james.imap.message.request.AbstractImapRequest;

import com.google.common.base.MoreObjects;
import com.google.common.collect.ImmutableMap;
import com.linagora.tmail.james.jmap.settings.JmapSettingsKey;
import com.linagora.tmail.james.jmap.settings.JmapSettingsValue;

public interface SettingsRequests {
    class GetRequest extends AbstractImapRequest {
        public GetRequest(Tag tag) {
            super(tag, TMailSettingsImapPackage.GET);
        }
    }

    class SetRequest extends AbstractImapRequest {
        // An empty value removes the setting
        private final ImmutableMap<JmapSettingsKey, Optional<JmapSettingsValue>> changes;

        public SetRequest(Tag tag, Map<JmapSettingsKey, Optional<JmapSettingsValue>> changes) {
            super(tag, TMailSettingsImapPackage.SET);
            this.changes = ImmutableMap.copyOf(changes);
        }

        public ImmutableMap<JmapSettingsKey, Optional<JmapSettingsValue>> getChanges() {
            return changes;
        }

        @Override
        public String toString() {
            return MoreObjects.toStringHelper(this)
                .add("keys", changes.keySet())
                .toString();
        }
    }
}
