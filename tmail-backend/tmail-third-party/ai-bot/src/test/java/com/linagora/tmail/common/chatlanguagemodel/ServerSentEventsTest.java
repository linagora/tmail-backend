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

import static com.linagora.tmail.common.chatlanguagemodel.ServerSentEvents.MAX_EVENT_DATA_CHARS;
import static com.linagora.tmail.common.chatlanguagemodel.ServerSentEvents.MAX_LINE_BYTES;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ServerSentEventsTest {
    private static final String DATA_PREFIX = "data: ";

    static Stream<Arguments> streamsInOneChunk() {
        return Stream.of(
            arguments("an event ends with a blank line", "data: one\n\ndata: two\n\ndata: thr", List.of("one", "two")),
            arguments("the data lines of an event are joined with a line feed", "data: one\ndata: two\n\n", List.of("one\ntwo")),
            arguments("the comments and the fields other than data are dropped",
                ": keep-alive\nevent: message\nid: 7\nretry: 100\ndata: one\n:data: two\ndata-other: three\n\n", List.of("one")),
            arguments("only the first space after the colon is dropped", "data:one\n\ndata:  two\n\ndata: three:four\n\n", List.of("one", " two", "three:four")),
            arguments("a field without value has an empty data", "data:\n\ndata\n\n", List.of("", "")),
            arguments("an event without data is not returned", "event: ping\n\n\n\n", List.of()),
            arguments("a line ends with a line feed", "data: one\ndata: two\n\ndata: three\n\n", List.of("one\ntwo", "three")),
            arguments("a line ends with a carriage return and a line feed", "data: one\r\ndata: two\r\n\r\ndata: three\r\n\r\n", List.of("one\ntwo", "three")),
            arguments("a line ends with a carriage return", "data: one\rdata: two\r\rdata: three\r\r", List.of("one\ntwo", "three")),
            arguments("the lines end in different ways", "data: one\r\ndata: two\rdata: three\n\r\ndata: four\r\r\ndata: five\n\n",
                List.of("one\ntwo\nthree", "four", "five")),
            arguments("a line feed after a carriage return line feed is an empty line", "data: one\r\n\ndata: two\r\n\n", List.of("one", "two")));
    }

    static Stream<Arguments> streamsInSeveralChunks() {
        return Stream.of(
            arguments("an event is returned when its blank line comes", List.of("data: thr", "ee\n", "\n"), List.of(List.of(), List.of(), List.of("three"))),
            arguments("a carriage return line feed that is split between two chunks is one line end",
                List.of("data: one\r", "\ndata: two\r\n\r\n"), List.of(List.of(), List.of("one\ntwo"))),
            arguments("a carriage return that ends a chunk ends its line without waiting for the next bytes",
                List.of("data: one\r\r"), List.of(List.of("one"))),
            arguments("the first byte after a carriage return that ends a chunk is not lost",
                List.of("data: one\r", "data: two\r", "\r"), List.of(List.of(), List.of(), List.of("one\ntwo"))));
    }

    private final ServerSentEvents decoder = new ServerSentEvents();

    private List<String> decode(String chunk) {
        return decode(chunk.getBytes(UTF_8));
    }

    private List<String> decode(byte[] chunk) {
        return decoder.decode(ByteBuffer.wrap(chunk));
    }

    private void assertThatDecodingFails(ThrowingCallable decoding, String expectedMessage) {
        assertThatThrownBy(decoding)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(expectedMessage);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("streamsInOneChunk")
    void decodeShouldReturnTheDataOfTheEventsThatTheChunkCompletes(String description, String stream, List<String> expectedEvents) {
        assertThat(decode(stream)).isEqualTo(expectedEvents);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("streamsInSeveralChunks")
    void decodeShouldReturnTheEventsThatEachChunkCompletes(String description, List<String> chunks, List<List<String>> expectedEvents) {
        assertThat(chunks.stream().map(this::decode).toList()).isEqualTo(expectedEvents);
    }

    @Test
    void decodeShouldRebuildTheCharactersThatAreSplitBetweenChunks() {
        List<String> events = new ArrayList<>();
        for (byte next : "data: héllo wörld 😀\n\n".getBytes(UTF_8)) {
            events.addAll(decode(new byte[]{next}));
        }

        assertThat(events).containsExactly("héllo wörld 😀");
    }

    @Test
    void decodeShouldAcceptALineAndTheDataOfAnEventOfTheMaximumSize() {
        String line = "x".repeat(MAX_LINE_BYTES - DATA_PREFIX.length());
        String firstLineOfTheEvent = "x".repeat(MAX_EVENT_DATA_CHARS / 2 - 1);
        String secondLineOfTheEvent = "y".repeat(MAX_EVENT_DATA_CHARS / 2);

        assertThat(decode(DATA_PREFIX + line + "\n\n")).containsExactly(line);
        assertThat(decode(DATA_PREFIX + firstLineOfTheEvent + "\n" + DATA_PREFIX + secondLineOfTheEvent + "\n\n"))
            .containsExactly(firstLineOfTheEvent + "\n" + secondLineOfTheEvent);
    }

    @Test
    void decodeShouldFailWhenALineIsLongerThanTheMaximumSize() {
        String line = DATA_PREFIX + "x".repeat(MAX_LINE_BYTES - DATA_PREFIX.length() + 1) + "\n\n";

        assertThatDecodingFails(() -> decode(line), "a line of more than " + MAX_LINE_BYTES + " bytes");
    }

    @Test
    void decodeShouldCountTheBytesOfALineNotItsCharacters() {
        String lineOfTwoBytesCharacters = DATA_PREFIX + "é".repeat(MAX_LINE_BYTES / 2) + "\n";

        assertThatDecodingFails(() -> decode(lineOfTwoBytesCharacters), "a line of more than");
    }

    @Test
    void decodeShouldFailAsSoonAsTheLineThatNeverEndsIsLongerThanTheMaximumSize() {
        byte[] chunk = "x".repeat(64 * 1024).getBytes(UTF_8);

        for (int i = 0; i < MAX_LINE_BYTES / chunk.length; i++) {
            assertThat(decode(chunk)).isEmpty();
        }

        assertThatDecodingFails(() -> decode(chunk), "a line of more than");
    }

    @Test
    void decodeShouldFailWhenTheDataOfAnEventIsLongerThanTheMaximumSize() {
        String firstLineOfTheEvent = "x".repeat(MAX_EVENT_DATA_CHARS / 2 - 1);
        String secondLineOfTheEvent = "y".repeat(MAX_EVENT_DATA_CHARS / 2 + 1);
        String event = DATA_PREFIX + firstLineOfTheEvent + "\n" + DATA_PREFIX + secondLineOfTheEvent + "\n\n";

        assertThatDecodingFails(() -> decode(event), "an event of more than " + MAX_EVENT_DATA_CHARS + " characters");
    }

    @Test
    void decodeShouldFailAsSoonAsTheEventThatNeverEndsHasTooMuchData() {
        String lineOfTheEvent = DATA_PREFIX + "x".repeat(100_000) + "\n";

        assertThatDecodingFails(() -> {
            for (int i = 0; i < 30; i++) {
                decode(lineOfTheEvent);
            }
        }, "an event of more than");
    }

    @Test
    void decodeShouldForgetTheDataOfAnEventOnceItIsReturned() {
        String almostTooLong = "x".repeat(MAX_EVENT_DATA_CHARS - 10);

        for (int i = 0; i < 3; i++) {
            assertThat(decode(DATA_PREFIX + almostTooLong + "\n\n")).containsExactly(almostTooLong);
        }
    }
}
