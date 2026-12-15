package decaf4j.terminal;

/**
 * Splits what a program writes to a terminal into characters to show and the controls and escape sequences between
 * them, as the DEC terminals' parser does (Paul Williams' state machine, at vt100.net/emu/dec_ansi_parser), after
 * decoding UTF-8. A sequence or character cut between two reads is kept until the rest comes.
 *
 * <p>Not a value class: it keeps the state of the sequence it is in the middle of.
 */
final class Parser {

    /**
     * What the parser found, in order.
     */
    interface Handler {

        void print(int codePoint);

        /**
         * A C0 control character: BEL, BS, HT, LF, VT, FF, CR, SO or SI.
         */
        void execute(int control);

        /**
         * {@code ESC} with its intermediate characters and final character.
         */
        void escape(String intermediates, int finalChar);

        /**
         * A control sequence: {@code ESC [}, the private marker ({@code ? > = <}, or 0 for none), the parameters, the
         * intermediate characters and the final character.
         */
        void csi(int marker, Params params, String intermediates, int finalChar);

        /**
         * An operating system command, {@code ESC ]} to the string terminator or BEL: its text.
         */
        void osc(String text);

        /**
         * A device control string: its private marker, parameters, intermediates, final character and text.
         */
        void dcs(int marker, Params params, String intermediates, int finalChar, String text);
    }

    /**
     * A sequence's numeric parameters, with the sub-parameters a colon puts after one ({@code 38:2::255:0:0}).
     */
    static final class Params {

        private static final int MAX = 32;

        private final int[] values = new int[MAX];
        private final boolean[] sub = new boolean[MAX];
        private int count;

        void clear() {
            count = 0;
        }

        /**
         * How many parameters (sub-parameters included) there are.
         */
        int count() {
            return count;
        }

        /**
         * Parameter {@code index}, or {@code fallback} when it is missing or empty.
         */
        int get(int index, int fallback) {
            if (index >= count) {
                return fallback;
            }
            return (values[index] < 0) ? fallback : values[index];
        }

        /**
         * Like {@link #get}, with 0 counting as missing, as for a count or a position.
         */
        int atLeastOne(int index) {
            var value = get(index, 1);
            return (value == 0) ? 1 : value;
        }

        /**
         * Whether parameter {@code index} came after a colon, as part of the one before.
         */
        boolean isSub(int index) {
            return (index < count) && sub[index];
        }

        private void start(boolean afterColon) {
            if (count < MAX) {
                values[count] = -1;
                sub[count] = afterColon;
                count++;
            }
        }

        private void digit(int digit) {
            if (count == 0) {
                start(false);
            }
            var at = count - 1;
            var value = Math.max(values[at], 0);
            values[at] = (int) Math.min(65535, (value * 10L) + digit);
        }
    }

    private enum State {
        GROUND,
        ESCAPE,
        ESCAPE_INTERMEDIATE,
        CSI_ENTRY,
        CSI_PARAM,
        CSI_INTERMEDIATE,
        CSI_IGNORE,
        DCS_ENTRY,
        DCS_PARAM,
        DCS_INTERMEDIATE,
        DCS_PASSTHROUGH,
        DCS_IGNORE,
        OSC_STRING,
        IGNORED_STRING
    }

    /**
     * The longest OSC or DCS text kept; the rest is dropped.
     */
    private static final int MAX_STRING = 1 << 20;

    private final Handler handler;
    private final Params params = new Params();
    private final StringBuilder intermediates = new StringBuilder();
    private final StringBuilder string = new StringBuilder();
    private State state = State.GROUND;
    private int marker;
    private int dcsFinal;

    private int utf8Code;
    private int utf8Remaining;
    private int utf8Min;

    Parser(Handler handler) {
        this.handler = handler;
    }

    void feed(byte[] bytes, int offset, int length) {
        for (var i = offset; i < offset + length; i++) {
            decode(bytes[i] & 0xFF);
        }
    }

    private void decode(int b) {
        if (utf8Remaining > 0) {
            if ((b & 0xC0) == 0x80) {
                utf8Code = (utf8Code << 6) | (b & 0x3F);
                utf8Remaining--;
                if (utf8Remaining == 0) {
                    var valid = (utf8Code >= utf8Min) && (utf8Code <= 0x10FFFF) && ((utf8Code < 0xD800) || (utf8Code > 0xDFFF));
                    advance(valid ? utf8Code : 0xFFFD);
                }
                return;
            }
            utf8Remaining = 0;
            advance(0xFFFD);
        }
        if (b < 0x80) {
            advance(b);
        } else if ((b & 0xE0) == 0xC0) {
            start(b & 0x1F, 1, 0x80);
        } else if ((b & 0xF0) == 0xE0) {
            start(b & 0x0F, 2, 0x800);
        } else if ((b & 0xF8) == 0xF0) {
            start(b & 0x07, 3, 0x10000);
        } else {
            advance(0xFFFD);
        }
    }

    private void start(int bits, int remaining, int min) {
        utf8Code = bits;
        utf8Remaining = remaining;
        utf8Min = min;
    }

    private void advance(int c) {
        if ((c == 0x18) || (c == 0x1A)) {
            // CAN and SUB cancel a sequence.
            state = State.GROUND;
            return;
        }
        if (c == 0x1B) {
            if (state == State.OSC_STRING) {
                handler.osc(string.toString());
            } else if (state == State.DCS_PASSTHROUGH) {
                handler.dcs(marker, params, intermediates.toString(), dcsFinal, string.toString());
            }
            clear();
            state = State.ESCAPE;
            return;
        }
        switch (state) {
            case GROUND -> ground(c);
            case ESCAPE -> escape(c);
            case ESCAPE_INTERMEDIATE -> escapeIntermediate(c);
            case CSI_ENTRY, CSI_PARAM -> csiParam(c);
            case CSI_INTERMEDIATE -> csiIntermediate(c);
            case CSI_IGNORE -> csiIgnore(c);
            case DCS_ENTRY, DCS_PARAM -> dcsParam(c);
            case DCS_INTERMEDIATE -> dcsIntermediate(c);
            case DCS_PASSTHROUGH -> dcsPassthrough(c);
            case DCS_IGNORE, IGNORED_STRING -> {
                // Dropped up to the string terminator.
            }
            case OSC_STRING -> osc(c);
        }
    }

    private void clear() {
        params.clear();
        intermediates.setLength(0);
        string.setLength(0);
        marker = 0;
    }

    private void ground(int c) {
        if (c < 0x20) {
            handler.execute(c);
        } else if (c == 0x7F) {
            return;
        } else if ((c >= 0x80) && (c < 0xA0)) {
            // C1 controls are not taken as 8-bit codes in UTF-8.
            return;
        } else {
            handler.print(c);
        }
    }

    private void escape(int c) {
        if (c < 0x20) {
            handler.execute(c);
        } else if (c < 0x30) {
            intermediates.append((char) c);
            state = State.ESCAPE_INTERMEDIATE;
        } else if (c == '[') {
            clear();
            state = State.CSI_ENTRY;
        } else if (c == ']') {
            clear();
            state = State.OSC_STRING;
        } else if (c == 'P') {
            clear();
            state = State.DCS_ENTRY;
        } else if ((c == 'X') || (c == '^') || (c == '_')) {
            state = State.IGNORED_STRING;
        } else if (c < 0x7F) {
            handler.escape(intermediates.toString(), c);
            state = State.GROUND;
        }
    }

    private void escapeIntermediate(int c) {
        if (c < 0x20) {
            handler.execute(c);
        } else if (c < 0x30) {
            intermediates.append((char) c);
        } else if (c < 0x7F) {
            handler.escape(intermediates.toString(), c);
            state = State.GROUND;
        }
    }

    private void csiParam(int c) {
        if (c < 0x20) {
            handler.execute(c);
        } else if ((c >= '0') && (c <= '9')) {
            params.digit(c - '0');
            state = State.CSI_PARAM;
        } else if (c == ';' || c == ':') {
            if (params.count() == 0) {
                params.start(false);
            }
            params.start(c == ':');
            state = State.CSI_PARAM;
        } else if ((c >= 0x3C) && (c <= 0x3F)) {
            if ((state == State.CSI_ENTRY) && (marker == 0)) {
                marker = c;
            } else {
                state = State.CSI_IGNORE;
            }
        } else if (c < 0x30) {
            intermediates.append((char) c);
            state = State.CSI_INTERMEDIATE;
        } else if (c < 0x7F) {
            handler.csi(marker, params, intermediates.toString(), c);
            state = State.GROUND;
        }
    }

    private void csiIntermediate(int c) {
        if (c < 0x20) {
            handler.execute(c);
        } else if (c < 0x30) {
            intermediates.append((char) c);
        } else if (c < 0x40) {
            state = State.CSI_IGNORE;
        } else if (c < 0x7F) {
            handler.csi(marker, params, intermediates.toString(), c);
            state = State.GROUND;
        }
    }

    private void csiIgnore(int c) {
        if (c < 0x20) {
            handler.execute(c);
        } else if ((c >= 0x40) && (c < 0x7F)) {
            state = State.GROUND;
        }
    }

    private void dcsParam(int c) {
        if (c < 0x20) {
            return;
        }
        if ((c >= '0') && (c <= '9')) {
            params.digit(c - '0');
            state = State.DCS_PARAM;
        } else if (c == ';' || c == ':') {
            if (params.count() == 0) {
                params.start(false);
            }
            params.start(c == ':');
            state = State.DCS_PARAM;
        } else if ((c >= 0x3C) && (c <= 0x3F)) {
            if ((state == State.DCS_ENTRY) && (marker == 0)) {
                marker = c;
            } else {
                state = State.DCS_IGNORE;
            }
        } else if (c < 0x30) {
            intermediates.append((char) c);
            state = State.DCS_INTERMEDIATE;
        } else if (c < 0x7F) {
            dcsFinal = c;
            state = State.DCS_PASSTHROUGH;
        }
    }

    private void dcsIntermediate(int c) {
        if (c < 0x20) {
            return;
        }
        if (c < 0x30) {
            intermediates.append((char) c);
        } else if (c < 0x40) {
            state = State.DCS_IGNORE;
        } else if (c < 0x7F) {
            dcsFinal = c;
            state = State.DCS_PASSTHROUGH;
        }
    }

    private void dcsPassthrough(int c) {
        if (string.length() < MAX_STRING) {
            string.appendCodePoint(c);
        }
    }

    private void osc(int c) {
        if (c == 0x07) {
            handler.osc(string.toString());
            clear();
            state = State.GROUND;
        } else if (c >= 0x20 && (string.length() < MAX_STRING)) {
            string.appendCodePoint(c);
        }
    }
}
