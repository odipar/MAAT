package org.maat;

import java.util.Arrays;

/**
 * A stream of tokens as bytes, written a token at a time. doc/SPEC.md 3
 * defines the bytes of each token.
 */
public final class MaatStream {

    private final int[] input;
    private final int unit;
    private byte[] bytes = new byte[256];
    private int size;

    /**
     * A stream of the units {@code input} at unit size {@code unit}: a
     * literal run copies its units out of it.
     */
    public MaatStream(int[] input, int unit) {
        this.input = input;
        this.unit = unit;
    }

    /** The bytes written so far. */
    public int size() {
        return size;
    }

    /** The byte at {@code at}, 0 to 255. */
    public int at(int at) {
        return bytes[at] & 0xFF;
    }

    /** The bytes written so far, as an array. */
    public byte[] toArray() {
        return Arrays.copyOf(bytes, size);
    }

    /** One token more; returns where it begins. */
    public int write(Token token) {
        int start = size;
        int length = token.length();
        switch (token.kind()) {
            case LITERALS -> {
                if (length < 1 || length > MaatFormat.runMost(unit)) {
                    throw new IllegalArgumentException("a literal run of " + length);
                }
                if (unit == 1) {
                    put(0x80 | (length - 1));
                } else {
                    put(0x80);
                    put(length);
                }
                for (int index = token.value(); index < token.value() + length; index++) {
                    int value = input[index];
                    for (int shift = (unit - 1) * 8; shift >= 0; shift -= 8) {
                        put(value >>> shift);
                    }
                }
            }
            case REPEAT -> {
                if (unit != 1 || length < 1 || length > MaatFormat.RUN_MOST) {
                    throw new IllegalArgumentException("a repeat of " + length);
                }
                put(0xC0 | (length - 1));
            }
            case MATCH -> {
                checkLength(length);
                int offset = token.value();
                if (offset < 1 || offset * unit > MaatFormat.FAR_MOST) {
                    throw new IllegalArgumentException("a match " + offset + " units back");
                }
                put(length);
                if (offset <= MaatFormat.NEAR_MOST) {
                    put(256 - offset);
                } else {
                    put(0);
                    putWord(65536 - offset * unit);
                }
            }
            case COPY -> {
                checkLength(length);
                int back = start + 4 - token.value();
                if (back > MaatFormat.BACK_MOST || token.value() < 0
                        || token.value() + length * unit > start) {
                    throw new IllegalArgumentException("a copy " + back + " bytes back");
                }
                put(length);
                put(0);
                putWord(back);
            }
            case CALL -> {
                int back = start + 4 - token.value();
                if (back < 1 || back > MaatFormat.BACK_MOST
                        || token.span() < 1 || token.span() > MaatFormat.SPAN_MOST) {
                    throw new IllegalArgumentException("a call " + back + " bytes back");
                }
                put(0);
                put(token.span());
                putWord(back);
            }
            case LOOP -> {
                int offset = token.value() * unit;
                if (offset < 1 || offset > MaatFormat.FAR_MOST) {
                    throw new IllegalArgumentException("a loop " + offset + " bytes back");
                }
                put(0);
                put(0);
                putWord(65536 - offset);
            }
            case END -> {
                put(0);
                put(0);
                put(0);
                put(0);
            }
        }
        return start;
    }

    private static void checkLength(int length) {
        if (length < 1 || length > MaatFormat.MATCH_MOST) {
            throw new IllegalArgumentException("a match or a copy of " + length);
        }
    }

    private void putWord(int value) {
        put(value >>> 8);
        put(value);
    }

    private void put(int value) {
        if (size == bytes.length) {
            bytes = Arrays.copyOf(bytes, size * 2);
        }
        bytes[size++] = (byte) value;
    }
}
