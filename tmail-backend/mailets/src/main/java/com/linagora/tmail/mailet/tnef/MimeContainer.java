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

package com.linagora.tmail.mailet.tnef;

import java.util.Optional;

import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMultipart;

/**
 * A multipart of the MIME tree, with the part owning it and its enclosing container ({@code null} for the root).
 * Hiding containers (<code>multipart/alternative</code>, <code>multipart/related</code>) are not displayed as a
 * list of attachments by mail clients.
 */
record MimeContainer(Part owner, MimeMultipart multipart, MimeContainer parent, boolean hiding, boolean mixed) {
    static MimeContainer of(Part owner, MimeMultipart multipart, MimeContainer parent) throws MessagingException {
        boolean hiding = owner.isMimeType("multipart/alternative") || owner.isMimeType("multipart/related");
        return new MimeContainer(owner, multipart, parent, hiding, owner.isMimeType("multipart/mixed"));
    }

    boolean hasMixedParent() {
        return parent != null && parent.mixed();
    }

    /**
     * @return the outermost hiding container among this one and all its ancestors (whatever the containers in
     * between, a multipart/mixed nested in an alternative being hidden too), if any
     */
    Optional<MimeContainer> outermostHidingContainer() {
        MimeContainer outermost = null;
        for (MimeContainer current = this; current != null; current = current.parent()) {
            if (current.hiding()) {
                outermost = current;
            }
        }
        return Optional.ofNullable(outermost);
    }
}
