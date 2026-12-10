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

package com.linagora.tmail.rag.deletion;

import java.util.concurrent.atomic.AtomicLong;

public class RagPurgeContext {
    public record Snapshot(long purgedUserCount, long purgedMessageCount, long failedMessageCount) {
        public boolean hasFailures() {
            return failedMessageCount > 0;
        }
    }

    private final AtomicLong purgedUserCount = new AtomicLong();
    private final AtomicLong purgedMessageCount = new AtomicLong();
    private final AtomicLong failedMessageCount = new AtomicLong();

    public void incrementPurgedUsers() {
        purgedUserCount.incrementAndGet();
    }

    public void incrementPurgedMessages() {
        purgedMessageCount.incrementAndGet();
    }

    public void incrementFailedMessages() {
        failedMessageCount.incrementAndGet();
    }

    public Snapshot snapshot() {
        return new Snapshot(purgedUserCount.get(), purgedMessageCount.get(), failedMessageCount.get());
    }
}
