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

package com.linagora.tmail.imap.label;

import java.util.Optional;

import org.apache.james.imap.api.Tag;
import org.apache.james.imap.message.request.AbstractImapRequest;

import com.google.common.base.MoreObjects;
import com.linagora.tmail.james.jmap.model.Color;
import com.linagora.tmail.james.jmap.model.DisplayName;
import com.linagora.tmail.james.jmap.model.LabelId;

public interface LabelRequests {
    class ListRequest extends AbstractImapRequest {
        public ListRequest(Tag tag) {
            super(tag, TMailLabelImapPackage.LIST);
        }
    }

    class CreateRequest extends AbstractImapRequest {
        private final DisplayName displayName;
        private final Optional<Color> color;
        private final Optional<String> keyword;
        private final Optional<String> description;

        public CreateRequest(Tag tag, DisplayName displayName, Optional<Color> color, Optional<String> keyword, Optional<String> description) {
            super(tag, TMailLabelImapPackage.CREATE);
            this.displayName = displayName;
            this.color = color;
            this.keyword = keyword;
            this.description = description;
        }

        public DisplayName getDisplayName() {
            return displayName;
        }

        public Optional<Color> getColor() {
            return color;
        }

        public Optional<String> getKeyword() {
            return keyword;
        }

        public Optional<String> getDescription() {
            return description;
        }

        @Override
        public String toString() {
            return MoreObjects.toStringHelper(this)
                .add("displayName", displayName)
                .add("color", color)
                .add("keyword", keyword)
                .toString();
        }
    }

    class DeleteRequest extends AbstractImapRequest {
        private final LabelId labelId;

        public DeleteRequest(Tag tag, LabelId labelId) {
            super(tag, TMailLabelImapPackage.DELETE);
            this.labelId = labelId;
        }

        public LabelId getLabelId() {
            return labelId;
        }

        @Override
        public String toString() {
            return MoreObjects.toStringHelper(this)
                .add("labelId", labelId)
                .toString();
        }
    }
}
