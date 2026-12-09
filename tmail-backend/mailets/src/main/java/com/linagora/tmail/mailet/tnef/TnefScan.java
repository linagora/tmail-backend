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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimePart;

/**
 * Result of the walk of the MIME tree: TNEF candidates and multiparts (children first), recorded without parsing
 * any TNEF content. Aborted scans (signed or encrypted part, excessive depth) must leave the mail untouched.
 */
public final class TnefScan {
    private final MimeMessage message;
    private final List<TnefCandidate> candidates = new ArrayList<>();
    private final List<MimeContainer> containers = new ArrayList<>();
    // TNEF parts, and multiparts made of removable parts only: unwrapping may remove them entirely
    private final Set<Part> removableParts = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean aborted = false;

    TnefScan(MimeMessage message) {
        this.message = message;
    }

    MimeMessage message() {
        return message;
    }

    void add(TnefCandidate candidate) {
        candidates.add(candidate);
        removableParts.add(candidate.part());
    }

    void markRemovable(Part part) {
        removableParts.add(part);
    }

    boolean isRemovable(Part part) {
        return removableParts.contains(part);
    }

    /**
     * Size of the outermost removable parts: what unwrapping may remove from the message at most (headers of the
     * message itself excepted, unless it is a TNEF part).
     */
    long removableSize() throws MessagingException {
        if (isRemovable(message)) {
            return message.isMimeType("multipart/*") ? Math.max(message.getSize(), 0) : partSize(message);
        }
        long size = 0;
        for (TnefCandidate candidate : candidates) {
            size += outermostRemovableSize(candidate.part(), candidate.container());
        }
        for (MimeContainer container : containers) {
            size += outermostRemovableSize(container.owner(), container.parent());
        }
        return size;
    }

    private long outermostRemovableSize(Part part, MimeContainer parent) throws MessagingException {
        if (isOutermostRemovable(part, parent)) {
            return partSize(part);
        }
        return 0;
    }

    /**
     * @return whether the part, enclosed in the given container, is removable while its container is not
     */
    private boolean isOutermostRemovable(Part part, MimeContainer parent) {
        if (parent == null) {
            return false;
        }
        return isRemovable(part) && !isRemovable(parent.owner());
    }

    void add(MimeContainer container) {
        containers.add(container);
    }

    public List<TnefCandidate> candidates() {
        return candidates;
    }

    List<MimeContainer> containers() {
        return containers;
    }

    void abort() {
        aborted = true;
    }

    boolean isAborted() {
        return aborted;
    }

    public boolean hasCandidates() {
        return !aborted && !candidates.isEmpty();
    }

    /**
     * Size of the content of a part (as encoded), plus its headers.
     */
    static long partSize(Part part) throws MessagingException {
        long size = Math.max(part.getSize(), 0);
        if (part instanceof MimePart mimePart) {
            Enumeration<String> headerLines = mimePart.getAllHeaderLines();
            while (headerLines.hasMoreElements()) {
                size += headerLines.nextElement().length() + 2;
            }
        }
        return size;
    }
}
