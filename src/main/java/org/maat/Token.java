package org.maat;

/**
 * One token of a parse, before it is bytes. Lengths and offsets count
 * units; a place in the stream counts bytes.
 *
 * <ul>
 *   <li>{@code LITERALS}: {@code length} units of the input from unit
 *       {@code value} on, which follow the token in the stream.
 *   <li>{@code REPEAT}: the unit before the write pointer, {@code length}
 *       times; k = 1 only.
 *   <li>{@code MATCH}: {@code length} units from {@code value} units back.
 *   <li>{@code COPY}: {@code length} units of the stream from byte
 *       {@code value} on.
 *   <li>{@code CALL}: the {@code span} stream bytes from byte {@code value}
 *       on, replayed as tokens; they write {@code length} units.
 *   <li>{@code LOOP}: an endless match {@code value} units back.
 *   <li>{@code END}: the end code.
 * </ul>
 */
public record Token(Kind kind, int length, int value, int span) {

    /** The kinds of token. */
    public enum Kind { LITERALS, REPEAT, MATCH, COPY, CALL, LOOP, END }

    public static Token literals(int length, int start) {
        return new Token(Kind.LITERALS, length, start, 0);
    }

    public static Token repeat(int length) {
        return new Token(Kind.REPEAT, length, 1, 0);
    }

    public static Token match(int length, int offset) {
        return new Token(Kind.MATCH, length, offset, 0);
    }

    public static Token copy(int length, int source) {
        return new Token(Kind.COPY, length, source, 0);
    }

    public static Token call(int length, int start, int span) {
        return new Token(Kind.CALL, length, start, span);
    }

    public static Token loop(int offset) {
        return new Token(Kind.LOOP, 0, offset, 0);
    }

    public static Token end() {
        return new Token(Kind.END, 0, 0, 0);
    }

    /**
     * The bytes of a token of this kind, length and offset at unit size
     * {@code unit}, before its literals; a copy, a call, a loop and the end
     * code are four.
     */
    public static int cost(Kind kind, int length, int offset, int unit) {
        return switch (kind) {
            case LITERALS -> MaatFormat.runHead(unit) + length * unit;
            case REPEAT -> 1;
            case MATCH -> offset <= MaatFormat.NEAR_MOST ? 2 : 4;
            default -> 4;
        };
    }
}
