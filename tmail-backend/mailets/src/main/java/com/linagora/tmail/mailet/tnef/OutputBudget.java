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

/**
 * Lower bound of the size of the unwrapped message, used to reject cheaply mails which can not fit the maximum
 * output size: starts from the parts of the message which surely survive unwrapping (TNEF parts, and multiparts
 * which may end up empty and dropped, excluded), then adds back the TNEF parts that are kept in place and a lower
 * bound of the encoded size of the extracted files. Being monotonic, it can be checked after each TNEF part, so
 * that no further TNEF part is parsed once the budget is exceeded. Header rewriting upon saving aside, it never
 * exceeds the actual output size, which is measured exactly before the unwrapped message replaces the original.
 */
public class OutputBudget {
    public static final class OutputSizeExceeded extends Exception {
        private static final long serialVersionUID = 1L;

        private final long estimatedSize;

        OutputSizeExceeded(long estimatedSize) {
            super("Unwrapped message would exceed the maximum output size", null, false, false);
            this.estimatedSize = estimatedSize;
        }

        public long estimatedSize() {
            return estimatedSize;
        }
    }

    private final OutputSizeLimit limit;
    private long estimatedSize;

    public OutputBudget(TnefScan scan, OutputSizeLimit limit) throws MessagingException {
        this.limit = limit;
        this.estimatedSize = TnefScan.partSize(scan.message()) - scan.removableSize();
    }

    /**
     * @throws OutputSizeExceeded when the estimate, already a lower bound, exceeds the maximum output size
     */
    public void check() throws OutputSizeExceeded {
        if (estimatedSize > limit.maxSize()) {
            throw new OutputSizeExceeded(estimatedSize);
        }
    }

    public void account(TnefCandidate candidate, Optional<Extraction> extraction) throws MessagingException, OutputSizeExceeded {
        boolean tnefPartRemoved = extraction.map(value -> !value.keepOriginal()).orElse(false);
        // A kept TNEF message content is re-encoded in a new part: not counted
        if (!tnefPartRemoved && candidate.container() != null) {
            estimatedSize += TnefScan.partSize(candidate.part());
        }
        estimatedSize += extraction.map(Extraction::encodedSize).orElse(0L);
        check();
    }
}
