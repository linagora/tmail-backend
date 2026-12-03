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

package com.linagora.tmail.mailet.utils;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.google.common.base.Strings;
import com.linagora.tmail.mailet.utils.ICalendarAttachExtractor.CalendarAttach;

class ICalendarAttachExtractorTest {
    private static List<CalendarAttach> extract(String calendar) throws IOException {
        List<CalendarAttach> attaches = new ArrayList<>();
        ICalendarAttachExtractor.extract(new StringReader(calendar), attaches::add);
        return attaches;
    }

    private static String event(String... lines) {
        return "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:1\r\nSUMMARY:Meeting\r\n"
            + String.join("\r\n", lines) + "\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
    }

    @Test
    void shouldExtractUriAttach() throws IOException {
        assertThat(extract(event("ATTACH:https://alice-drive.example.com/file.pdf")))
            .containsExactly(new CalendarAttach("https://alice-drive.example.com/file.pdf", Optional.empty(), Optional.empty()));
    }

    @Test
    void shouldExtractParameters() throws IOException {
        assertThat(extract(event("ATTACH;FMTTYPE=application/pdf;FILENAME=report.pdf:https://alice-drive.example.com/a")))
            .containsExactly(new CalendarAttach("https://alice-drive.example.com/a", Optional.of("application/pdf"), Optional.of("report.pdf")));
    }

    @Test
    void shouldSupportVendorFilenameParameters() throws IOException {
        assertThat(extract(event("ATTACH;X-FILENAME=report.pdf:https://alice-drive.example.com/a")))
            .extracting(CalendarAttach::filename)
            .containsExactly(Optional.of("report.pdf"));
    }

    @Test
    void shouldPreferFilenameParameter() throws IOException {
        assertThat(extract(event("ATTACH;X-FILENAME=other.pdf;FILENAME=report.pdf:https://alice-drive.example.com/a")))
            .extracting(CalendarAttach::filename)
            .containsExactly(Optional.of("report.pdf"));
    }

    @Test
    void shouldSupportQuotedParametersContainingDelimiters() throws IOException {
        assertThat(extract(event("ATTACH;FILENAME=\"a:b;c,d.pdf\";FMTTYPE=application/pdf:https://alice-drive.example.com/a")))
            .containsExactly(new CalendarAttach("https://alice-drive.example.com/a", Optional.of("application/pdf"), Optional.of("a:b;c,d.pdf")));
    }

    @Test
    void shouldKeepFirstValueOfMultiValuedParameters() throws IOException {
        assertThat(extract(event("ATTACH;FILENAME=\"a.pdf\",\"b:c.pdf\",d.pdf;FMTTYPE=text/plain:https://alice-drive.example.com/a")))
            .containsExactly(new CalendarAttach("https://alice-drive.example.com/a", Optional.of("text/plain"), Optional.of("a.pdf")));
    }

    @Test
    void shouldDecodeRfc6868ParameterValues() throws IOException {
        assertThat(extract(event("ATTACH;FILENAME=\"my ^'report^' ^^.pdf\":https://alice-drive.example.com/a")))
            .extracting(CalendarAttach::filename)
            .containsExactly(Optional.of("my \"report\" ^.pdf"));
    }

    @Test
    void shouldUnfoldLines() throws IOException {
        assertThat(extract(event("ATTACH;FILENAME=rep", " ort.pdf:https://alice-drive.", "\texample.com/a")))
            .containsExactly(new CalendarAttach("https://alice-drive.example.com/a", Optional.empty(), Optional.of("report.pdf")));
    }

    @Test
    void shouldUnfoldPropertyNames() throws IOException {
        assertThat(extract(event("ATTA", " CH", " ;FMTTYPE=application/pdf:https://alice-drive.example.com/a")))
            .containsExactly(new CalendarAttach("https://alice-drive.example.com/a", Optional.of("application/pdf"), Optional.empty()));
    }

    @Test
    void shouldIgnoreAlarmAttaches() throws IOException {
        assertThat(extract(event("BEGIN:VALARM", "ACTION:AUDIO", "ATTACH;FMTTYPE=audio/basic:https://alice-drive.example.com/ding.wav",
            "END:VALARM", "ATTACH:https://alice-drive.example.com/a")))
            .extracting(CalendarAttach::uri)
            .containsExactly("https://alice-drive.example.com/a");
    }

    @Test
    void shouldIgnoreLongLinesWithoutBufferingThem() throws IOException {
        String longLine = "DESCRIPTION:" + Strings.repeat("a", 10 * ICalendarAttachExtractor.MAX_ATTACH_LINE_LENGTH);

        assertThat(extract(event(longLine, "ATTACH:https://alice-drive.example.com/a")))
            .extracting(CalendarAttach::uri)
            .containsExactly("https://alice-drive.example.com/a");
    }

    @Test
    void shouldBeCaseInsensitive() throws IOException {
        assertThat(extract(event("attach;fmttype=application/pdf:https://alice-drive.example.com/a")))
            .containsExactly(new CalendarAttach("https://alice-drive.example.com/a", Optional.of("application/pdf"), Optional.empty()));
    }

    @Test
    void shouldSupportLfLineEndings() throws IOException {
        assertThat(extract("BEGIN:VEVENT\nATTACH:https://alice-drive.example.com/a\n ok\nEND:VEVENT\n"))
            .extracting(CalendarAttach::uri)
            .containsExactly("https://alice-drive.example.com/aok");
    }

    @Test
    void shouldExtractSeveralAttaches() throws IOException {
        assertThat(extract(event("ATTACH:https://alice-drive.example.com/a", "DESCRIPTION:x", "ATTACH:https://alice-drive.example.com/b")))
            .extracting(CalendarAttach::uri)
            .containsExactly("https://alice-drive.example.com/a", "https://alice-drive.example.com/b");
    }

    @Test
    void shouldExtractLastLineWithoutLineBreak() throws IOException {
        assertThat(extract("ATTACH:https://alice-drive.example.com/a"))
            .extracting(CalendarAttach::uri)
            .containsExactly("https://alice-drive.example.com/a");
    }

    @Test
    void shouldIgnoreBinaryAttaches() throws IOException {
        assertThat(extract(event("ATTACH;VALUE=BINARY;ENCODING=BASE64;FMTTYPE=text/plain:aGVsbG8=",
            "ATTACH;ENCODING=BASE64:aGVsbG8=")))
            .isEmpty();
    }

    @Test
    void shouldIgnoreOtherProperties() throws IOException {
        assertThat(extract(event("ATTACHMENT:https://alice-drive.example.com/a",
            "X-ATTACH:https://alice-drive.example.com/b",
            "DESCRIPTION:ATTACH:https://alice-drive.example.com/c",
            "DESCRIPTION:line",
            " ATTACH:https://alice-drive.example.com/d",
            "URL:https://alice-drive.example.com/e")))
            .isEmpty();
    }

    @Test
    void shouldIgnoreAttachWithoutValue() throws IOException {
        assertThat(extract(event("ATTACH:", "ATTACH;FILENAME=a.pdf", "ATTACH;FILENAME=\"a.pdf:https://alice-drive.example.com/a")))
            .isEmpty();
    }

    @Test
    void shouldIgnoreMalformedParameters() throws IOException {
        assertThat(extract(event("ATTACH;=a:https://alice-drive.example.com/a",
            "ATTACH;FILENAME=a\"b:https://alice-drive.example.com/b",
            "ATTACH;FILENAME=\"a\"b:https://alice-drive.example.com/c",
            "ATTACH;FILENAME:https://alice-drive.example.com/d")))
            .isEmpty();
    }

    @Test
    void shouldIgnoreTooLongAttachLines() throws IOException {
        String longUri = "https://alice-drive.example.com/" + Strings.repeat("a", ICalendarAttachExtractor.MAX_ATTACH_LINE_LENGTH);

        assertThat(extract(event("ATTACH:" + longUri.substring(0, 100), " " + longUri.substring(100), "ATTACH:https://alice-drive.example.com/b")))
            .extracting(CalendarAttach::uri)
            .containsExactly("https://alice-drive.example.com/b");
    }

    @Test
    void shouldIgnoreEmptyLines() throws IOException {
        assertThat(extract("\r\n\r\nATTACH:https://alice-drive.example.com/a\r\n\r\n"))
            .extracting(CalendarAttach::uri)
            .containsExactly("https://alice-drive.example.com/a");
    }
}
