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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import com.google.common.annotations.VisibleForTesting;

/**
 * Extracts the URI valued <code>ATTACH</code> properties of an iCalendar stream, without parsing it as a whole:
 * the stream is read once, character by character, content lines being unfolded on the fly. Only the first
 * {@value #PREFIX_LENGTH} characters of a content line are buffered until it is known to be an <code>ATTACH</code>
 * property: <code>ATTACH</code> lines are then buffered up to {@value #MAX_ATTACH_LINE_LENGTH} characters (longer
 * ones, such as inline binary attachments, are skipped without being buffered), other lines are skipped.
 *
 * <p>Ignored: inline attachments (<code>VALUE=BINARY</code> or <code>ENCODING=BASE64</code>), and the
 * <code>ATTACH</code> properties of alarms (<code>VALARM</code> components, whose <code>ATTACH</code> is a sound or
 * a procedure, not a file shared with attendees).</p>
 */
public final class ICalendarAttachExtractor {
    public record CalendarAttach(String uri, Optional<String> formatType, Optional<String> filename) {
    }

    static final int MAX_ATTACH_LINE_LENGTH = 8192;
    // Long enough for "BEGIN:VALARM", "END:VALARM" and "ATTACH;"
    static final int PREFIX_LENGTH = 16;
    private static final String ATTACH = "ATTACH";
    private static final String BEGIN_ALARM = "BEGIN:VALARM";
    private static final String END_ALARM = "END:VALARM";
    private static final String FMTTYPE = "FMTTYPE";
    private static final String VALUE = "VALUE";
    private static final String ENCODING = "ENCODING";
    private static final String BINARY = "BINARY";
    private static final String BASE64 = "BASE64";
    // RFC 8607 FILENAME, then the vendor specific variants
    private static final String[] FILENAME_PARAMETERS = {"FILENAME", "X-FILENAME", "X-APPLE-FILENAME", "X-ORACLE-FILENAME"};

    private ICalendarAttachExtractor() {
    }

    public static void extract(InputStream calendar, Consumer<CalendarAttach> consumer) throws IOException {
        extract(new InputStreamReader(calendar, StandardCharsets.UTF_8), consumer);
    }

    @VisibleForTesting
    static void extract(Reader calendar, Consumer<CalendarAttach> consumer) throws IOException {
        BufferedReader reader = new BufferedReader(calendar);
        Unfolder unfolder = new Unfolder(new ContentLines(consumer));
        int read;
        while ((read = reader.read()) != -1) {
            unfolder.accept((char) read);
        }
        unfolder.end();
    }

    private enum UnfoldingState {
        IN_LINE,
        // A line break was read: the next character tells whether the content line goes on (folding) or ends
        AFTER_LINE_BREAK
    }

    /**
     * Unfolds the content lines on the fly: CR are dropped, and a line break followed by a space or a tab is removed.
     */
    private static final class Unfolder {
        private final ContentLines contentLines;
        private final LogicalLine line = new LogicalLine();
        private UnfoldingState state = UnfoldingState.IN_LINE;

        Unfolder(ContentLines contentLines) {
            this.contentLines = contentLines;
        }

        void accept(char c) {
            switch (c) {
                case '\r' -> {
                }
                case '\n' -> onLineBreak();
                default -> onCharacter(c);
            }
        }

        void end() {
            contentLines.accept(line.complete());
        }

        private void onLineBreak() {
            if (state == UnfoldingState.AFTER_LINE_BREAK) {
                // Empty line
                end();
            }
            state = UnfoldingState.AFTER_LINE_BREAK;
        }

        private void onCharacter(char c) {
            if (state == UnfoldingState.IN_LINE) {
                line.append(c);
                return;
            }
            state = UnfoldingState.IN_LINE;
            if (c != ' ' && c != '\t') {
                // Not folded: a new content line starts
                end();
                line.append(c);
            }
        }
    }

    /**
     * Handles the buffered content lines, ignoring the ones of alarms.
     */
    private static final class ContentLines {
        private final Consumer<CalendarAttach> consumer;
        private boolean inAlarm = false;

        ContentLines(Consumer<CalendarAttach> consumer) {
            this.consumer = consumer;
        }

        void accept(Optional<String> line) {
            line.ifPresent(this::accept);
        }

        private void accept(String line) {
            if (line.trim().equalsIgnoreCase(BEGIN_ALARM)) {
                inAlarm = true;
            } else if (line.trim().equalsIgnoreCase(END_ALARM)) {
                inAlarm = false;
            } else if (!inAlarm && isAttach(line)) {
                parse(line).ifPresent(consumer);
            }
        }
    }

    private enum LineKind {
        // Fewer than PREFIX_LENGTH characters read, not known to be an ATTACH property yet
        PREFIX,
        ATTACH,
        // Neither an ATTACH property (or a too long one) nor a component delimiter: skipped
        SKIPPED
    }

    /**
     * Buffers the current logical content line only while it may be a bounded ATTACH line or a component delimiter.
     */
    private static final class LogicalLine {
        private final StringBuilder buffer = new StringBuilder();
        private LineKind kind = LineKind.PREFIX;

        void append(char c) {
            switch (kind) {
                case PREFIX -> {
                    buffer.append(c);
                    if (isAttach(buffer)) {
                        kind = LineKind.ATTACH;
                    } else if (buffer.length() > PREFIX_LENGTH) {
                        skip();
                    }
                }
                case ATTACH -> {
                    if (buffer.length() >= MAX_ATTACH_LINE_LENGTH) {
                        skip();
                    } else {
                        buffer.append(c);
                    }
                }
                case SKIPPED -> {
                }
            }
        }

        private void skip() {
            kind = LineKind.SKIPPED;
            buffer.setLength(0);
        }

        /**
         * @return the line, unless skipped, and resets this buffer for the next line
         */
        Optional<String> complete() {
            Optional<String> line = kind == LineKind.SKIPPED || buffer.isEmpty() ? Optional.empty() : Optional.of(buffer.toString());
            buffer.setLength(0);
            kind = LineKind.PREFIX;
            return line;
        }
    }

    private static boolean isAttach(CharSequence line) {
        return line.length() > ATTACH.length()
            && line.subSequence(0, ATTACH.length()).toString().equalsIgnoreCase(ATTACH)
            && (line.charAt(ATTACH.length()) == ';' || line.charAt(ATTACH.length()) == ':');
    }

    /**
     * States of the RFC 5545 content line automaton: <code>name *(";" param-name "=" param-value *("," param-value))
     * ":" value</code>, a param-value being either a quoted string (which may contain ':', ';' and ',') or a sequence
     * of safe characters. Only the first value of multi-valued parameters is kept: the parameters used here are
     * single-valued. Each state tells whether a ':' read in it starts the value, and its transition for any other
     * character.
     */
    private enum State {
        NAME(true) {
            @Override
            State next(ContentLineParser parser, char c) {
                return c == ';' ? PARAMETER_NAME : NAME;
            }
        },
        PARAMETER_NAME(false) {
            @Override
            State next(ContentLineParser parser, char c) {
                return parser.onParameterName(c);
            }
        },
        PARAMETER_VALUE_START(true) {
            @Override
            State next(ContentLineParser parser, char c) {
                return c == '"' ? QUOTED_PARAMETER_VALUE : parser.onUnquotedParameterValue(c);
            }
        },
        UNQUOTED_PARAMETER_VALUE(true) {
            @Override
            State next(ContentLineParser parser, char c) {
                return parser.onUnquotedParameterValue(c);
            }
        },
        QUOTED_PARAMETER_VALUE(false) {
            @Override
            State next(ContentLineParser parser, char c) {
                return parser.onQuotedParameterValue(c);
            }
        },
        QUOTED_PARAMETER_VALUE_END(true) {
            @Override
            State next(ContentLineParser parser, char c) {
                return parser.onParameterValueEnd(c);
            }
        },
        NEXT_PARAMETER_VALUE_START(true) {
            @Override
            State next(ContentLineParser parser, char c) {
                return c == '"' ? NEXT_QUOTED_PARAMETER_VALUE : parser.onNextUnquotedParameterValue(c);
            }
        },
        NEXT_UNQUOTED_PARAMETER_VALUE(true) {
            @Override
            State next(ContentLineParser parser, char c) {
                return parser.onNextUnquotedParameterValue(c);
            }
        },
        NEXT_QUOTED_PARAMETER_VALUE(false) {
            @Override
            State next(ContentLineParser parser, char c) {
                return c == '"' ? QUOTED_PARAMETER_VALUE_END : NEXT_QUOTED_PARAMETER_VALUE;
            }
        },
        INVALID(false) {
            @Override
            State next(ContentLineParser parser, char c) {
                return INVALID;
            }
        };

        private final boolean parameterListEnd;

        State(boolean parameterListEnd) {
            this.parameterListEnd = parameterListEnd;
        }

        /**
         * Whether a ':' read in this state ends the parameter list, the value starting after it.
         */
        boolean isParameterListEnd() {
            return parameterListEnd;
        }

        abstract State next(ContentLineParser parser, char c);
    }

    private static final class ContentLineParser {
        private final Map<String, String> parameters = new HashMap<>();
        private final StringBuilder parameterName = new StringBuilder();
        private final StringBuilder parameterValue = new StringBuilder();
        private State state = State.NAME;

        Optional<CalendarAttach> parse(String line) {
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == ':' && state.isParameterListEnd()) {
                    endParameter();
                    return toAttach(line.substring(i + 1));
                }
                state = state.next(this, c);
                if (state == State.INVALID) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        }

        private State onParameterName(char c) {
            return switch (c) {
                case '=' -> parameterName.isEmpty() ? State.INVALID : State.PARAMETER_VALUE_START;
                case ';', ',', '"' -> State.INVALID;
                default -> {
                    parameterName.append(c);
                    yield State.PARAMETER_NAME;
                }
            };
        }

        private State onUnquotedParameterValue(char c) {
            if (c == '"') {
                return State.INVALID;
            }
            if (c == ';' || c == ',') {
                return onParameterValueEnd(c);
            }
            parameterValue.append(c);
            return State.UNQUOTED_PARAMETER_VALUE;
        }

        private State onQuotedParameterValue(char c) {
            if (c == '"') {
                return State.QUOTED_PARAMETER_VALUE_END;
            }
            parameterValue.append(c);
            return State.QUOTED_PARAMETER_VALUE;
        }

        private State onNextUnquotedParameterValue(char c) {
            if (c == '"') {
                return State.INVALID;
            }
            if (c == ';' || c == ',') {
                return onParameterValueEnd(c);
            }
            return State.NEXT_UNQUOTED_PARAMETER_VALUE;
        }

        private State onParameterValueEnd(char c) {
            return switch (c) {
                case ';' -> {
                    endParameter();
                    yield State.PARAMETER_NAME;
                }
                case ',' -> State.NEXT_PARAMETER_VALUE_START;
                default -> State.INVALID;
            };
        }

        private void endParameter() {
            if (!parameterName.isEmpty()) {
                parameters.putIfAbsent(parameterName.toString().toUpperCase(Locale.US), decodeParameterValue(parameterValue.toString()));
            }
            parameterName.setLength(0);
            parameterValue.setLength(0);
        }

        private Optional<CalendarAttach> toAttach(String value) {
            String uri = value.trim();
            if (uri.isEmpty() || isInline()) {
                return Optional.empty();
            }
            return Optional.of(new CalendarAttach(uri, parameter(FMTTYPE), filename()));
        }

        private boolean isInline() {
            return parameter(VALUE).filter(BINARY::equalsIgnoreCase).isPresent()
                || parameter(ENCODING).filter(BASE64::equalsIgnoreCase).isPresent();
        }

        private Optional<String> filename() {
            for (String name : FILENAME_PARAMETERS) {
                Optional<String> filename = parameter(name);
                if (filename.isPresent()) {
                    return filename;
                }
            }
            return Optional.empty();
        }

        private Optional<String> parameter(String name) {
            return Optional.ofNullable(parameters.get(name)).map(String::trim).filter(value -> !value.isEmpty());
        }
    }

    private static Optional<CalendarAttach> parse(String line) {
        return new ContentLineParser().parse(line);
    }

    /**
     * RFC 6868 parameter value encoding: ^n is a line break, ^' a double quote and ^^ a caret.
     */
    @VisibleForTesting
    static String decodeParameterValue(String value) {
        if (value.indexOf('^') < 0) {
            return value;
        }
        StringBuilder decoded = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '^' && i + 1 < value.length()) {
                char escaped = value.charAt(i + 1);
                switch (escaped) {
                    case 'n', 'N' -> {
                        decoded.append('\n');
                        i++;
                    }
                    case '\'' -> {
                        decoded.append('"');
                        i++;
                    }
                    case '^' -> {
                        decoded.append('^');
                        i++;
                    }
                    default -> decoded.append(c);
                }
            } else {
                decoded.append(c);
            }
        }
        return decoded.toString();
    }
}
