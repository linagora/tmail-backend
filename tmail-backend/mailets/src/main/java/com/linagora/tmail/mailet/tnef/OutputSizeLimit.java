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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

/**
 * Maximum size of the unwrapped messages.
 */
public record OutputSizeLimit(long maxSize) {
    /**
     * Counts the bytes written to it, failing as soon as they exceed the maximum size, without buffering them.
     */
    private static final class SizeLimitedChannel implements WritableByteChannel {
        private final OutputSizeLimit limit;
        private long size = 0;

        SizeLimitedChannel(OutputSizeLimit limit) {
            this.limit = limit;
        }

        @Override
        public int write(ByteBuffer bytes) throws IOException {
            int length = bytes.remaining();
            bytes.position(bytes.limit());
            size += length;
            if (isLimitExceeded()) {
                throw new IOException("Maximum size exceeded");
            }
            return length;
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public void close() {
            // Nothing to release
        }

        boolean isLimitExceeded() {
            return size > limit.maxSize();
        }
    }

    /**
     * Exact check of the size of the unwrapped message, the {@link OutputBudget} being only a lower bound: serializes
     * it, without buffering, until the maximum output size is exceeded.
     */
    public void check(MimeMessage message) throws IOException, MessagingException, OutputBudget.OutputSizeExceeded {
        SizeLimitedChannel channel = new SizeLimitedChannel(this);
        try {
            message.writeTo(Channels.newOutputStream(channel));
        } catch (IOException e) {
            // jakarta.mail may wrap the exception thrown by the stream: rely on the channel state
            if (!channel.isLimitExceeded()) {
                throw e;
            }
            throw new OutputBudget.OutputSizeExceeded(channel.size);
        }
    }
}
