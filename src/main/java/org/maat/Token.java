package org.maat;

/**
 * One token of a parse, before it is bytes. Lengths and offsets count
 * units; a place in the stream counts bytes.
 *
 * <ul>
 *   <li>{@code LITERALS}: {@code length} units of the input from unit
 *       {@code value} on, which follow the token in the stream.
 *   <li>{@code REPEAT}: the unit before the write pointer, {@code length}
 *       times; at k = 1, and at version 4 at every k.
 *   <li>{@code MATCH}: {@code length} units from {@code value} units back.
 *   <li>{@code COPY}: {@code length} units of the stream from byte
 *       {@code value} on.
 *   <li>{@code CALL}: the {@code span} stream bytes from byte {@code value}
 *       on, replayed as tokens; they write {@code length} units.
 *   <li>{@code LOOP}: an endless match {@code value} units back.
 *   <li>{@code END}: the end code.
 *   <li>{@code LITERAL_MATCH}: at version 4, the unit {@code span} of the
 *       input, then a match of {@code length} - 1 units from {@code value}
 *       units back.
 * </ul>
 */
public record Token(Kind kind, int length, int value, int span) {

    /** The kinds of token. */
    public enum Kind { LITERALS, REPEAT, MATCH, COPY, CALL, LOOP, END, LITERAL_MATCH }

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

    /** The unit at {@code literal}, then a match of {@code length} - 1 units {@code offset} back. */
    public static Token literalMatch(int length, int offset, int literal) {
        return new Token(Kind.LITERAL_MATCH, length, offset, literal);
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
        return cost(kind, length, offset, unit, MaatFormat.NEAR_MOST);
    }

    /** {@link #cost} where the one-byte form reaches {@code near} units. */
    static int cost(Kind kind, int length, int offset, int unit, int near) {
        return switch (kind) {
            case LITERALS -> MaatFormat.runHead(unit) + length * unit;
            case REPEAT -> unit == 1 ? 1 : 2;
            case MATCH -> offset <= near ? 2 : 4;
            default -> 4;
        };
    }
}
