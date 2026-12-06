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

package com.linagora.tmail.common.chatlanguagemodel;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads the {@code data} of the events of a server-sent events stream, which comes in arbitrary chunks of bytes.
 *
 * <p>A line ends with a line feed, with a carriage return, or with a carriage return followed by a line feed, the two
 * bytes of which may come in two chunks. Only the complete lines are decoded to text, so a character that is split between
 * two chunks is never cut.</p>
 *
 * <p>The server is not trusted to end its lines and its events: a line, and the data of an event, have a maximum size,
 * and the decoding fails when one of them is exceeded. Otherwise a stream that never ends a line, or an event, would
 * fill the memory.</p>
 */
final class ServerSentEvents {
    static final int MAX_LINE_BYTES = 1024 * 1024;
    static final int MAX_EVENT_DATA_CHARS = 1024 * 1024;

    private final Lines lines = new Lines();
    private final StringBuilder eventData = new StringBuilder();
    private boolean hasData = false;

    /**
     * Reads all the bytes of the chunk.
     *
     * @return the data of the events that the chunk completes
     * @throws IllegalStateException when a line, or the data of an event, is longer than its maximum size
     */
    List<String> decode(ByteBuffer chunk) {
        List<String> events = new ArrayList<>();
        lines.read(chunk).forEach(line -> readLine(line, events));
        return events;
    }

    /**
     * A blank line ends the event, a {@code data} field adds to it. The comments (the lines that start with a colon) and
     * the fields other than {@code data} ({@code event}, {@code id}, {@code retry}) are dropped.
     */
    private void readLine(Line line, List<String> events) {
        if (line.isBlank()) {
            dispatchEvent(events);
        } else if (line.isDataField()) {
            appendData(line);
        }
    }

    private void dispatchEvent(List<String> events) {
        if (hasData) {
            events.add(eventData.toString());
            eventData.setLength(0);
            hasData = false;
        }
    }

    private void appendData(Line line) {
        if (hasData) {
            eventData.append('\n');
        }
        eventData.append(line.value());
        hasData = true;
        checkEventSize();
    }

    private void checkEventSize() {
        if (eventData.length() > MAX_EVENT_DATA_CHARS) {
            throw new IllegalStateException("The model API sent an event of more than " + MAX_EVENT_DATA_CHARS + " characters");
        }
    }

    /**
     * Cuts the bytes of the stream into lines.
     */
    private static class Lines {
        private final ByteArrayOutputStream unfinishedLine = new ByteArrayOutputStream();
        private boolean afterCarriageReturn = false;

        List<Line> read(ByteBuffer chunk) {
            List<Line> finishedLines = new ArrayList<>();
            while (chunk.hasRemaining()) {
                readByte(chunk).ifPresent(finishedLines::add);
            }
            return finishedLines;
        }

        /**
         * A carriage return ends its line at once, without waiting for the byte after it: a line feed that comes next is
         * the second half of the same line end, and does not end another, empty, line.
         */
        private Optional<Line> readByte(ByteBuffer chunk) {
            byte next = chunk.get();
            boolean endsACarriageReturnLineFeed = next == '\n' && afterCarriageReturn;
            afterCarriageReturn = next == '\r';

            if (endsACarriageReturnLineFeed) {
                return Optional.empty();
            }
            if (next == '\r' || next == '\n') {
                return Optional.of(finishLine());
            }
            unfinishedLine.write(next);
            checkLineSize();
            return Optional.empty();
        }

        private Line finishLine() {
            Line line = new Line(unfinishedLine.toString(UTF_8));
            unfinishedLine.reset();
            return line;
        }

        private void checkLineSize() {
            if (unfinishedLine.size() > MAX_LINE_BYTES) {
                throw new IllegalStateException("The model API sent a line of more than " + MAX_LINE_BYTES + " bytes");
            }
        }
    }

    /**
     * A line of the stream: blank, a comment, or a field and its value.
     */
    private record Line(String text) {
        boolean isBlank() {
            return text.isEmpty();
        }

        boolean isDataField() {
            return text.equals("data") || text.startsWith("data:");
        }

        /**
         * What follows the first colon, without the one space that may come after it. Nothing when the line has no colon.
         */
        String value() {
            int colon = text.indexOf(':');
            String value = colon < 0 ? "" : text.substring(colon + 1);
            return value.startsWith(" ") ? value.substring(1) : value;
        }
    }
}
