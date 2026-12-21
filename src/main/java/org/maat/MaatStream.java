package org.maat;

import java.util.Arrays;

/**
 * A stream of tokens as bytes, written a token at a time. doc/SPEC.md 3
 * defines the bytes of each token.
 */
public final class MaatStream {

    private final int[] input;
    private final int unit;
    private final int near;                     // the furthest offset of the one-byte form
    private final boolean jump;                 // version 4: the jump form of doc/SPEC.md 3.9
    private final MaatFormat.JumpCodes codes;
    private byte[] bytes = new byte[256];
    private int size;

    /**
     * A stream of the units {@code input} at unit size {@code unit}: a
     * literal run copies its units out of it.
     */
    public MaatStream(int[] input, int unit) {
        this(input, unit, MaatFormat.NEAR_MOST, false);
    }

    /**
     * A stream as {@link #MaatStream(int[], int)}, whose one-byte form
     * reaches {@code near} units, and where {@code jump} is set, in the jump
     * form of version 4.
     */
    MaatStream(int[] input, int unit, int near, boolean jump) {
        this.input = input;
        this.unit = unit;
        this.near = near;
        this.jump = jump;
        this.codes = jump ? MaatFormat.jumpAt(unit) : new MaatFormat.JumpCodes(0);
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
                int most = jump ? codes.runMost() : MaatFormat.runMost(unit);
                if (length < 1 || length > most) {
                    throw new IllegalArgumentException("a literal run of " + length);
                }
                if (jump) {
                    int code = codes.odd(length, false);
                    if (code > 0) {
                        put(code);
                    } else {
                        put(1);
                        put(256 - 2 * length);
                    }
                } else if (unit == 1) {
                    put(0x80 | (length - 1));
                } else {
                    put(0x80);
                    put(length);
                }
                for (int index = token.value(); index < token.value() + length; index++) {
                    putUnit(index);
                }
            }
            case REPEAT -> {
                if (jump && codes.repeats() > 0) {
                    int code = codes.odd(length, true);
                    if (code == 0) {
                        throw new IllegalArgumentException("a repeat of " + length
                                + " in the jump form");
                    }
                    put(code);
                } else if (jump) {
                    put(control(length));
                    put(1);
                } else if (unit != 1 || length < 1 || length > MaatFormat.RUN_MOST) {
                    throw new IllegalArgumentException("a repeat of " + length);
                } else {
                    put(0xC0 | (length - 1));
                }
            }
            case LITERAL_MATCH -> {
                if (!jump || length < 2 || length > MaatFormat.JUMP_MOST + 1 || token.value() < 1
                        || token.value() > near || token.value() * unit > 254) {
                    throw new IllegalArgumentException("a literal match of " + length + " units "
                            + token.value() + " back");
                }
                put(2 * (length - 1));
                put(offsetByte(token.value()));
                putUnit(token.span());
            }
            case MATCH -> {
                int offset = token.value();
                if (offset < 1 || offset * unit > MaatFormat.FAR_MOST) {
                    throw new IllegalArgumentException("a match " + offset + " units back");
                }
                put(control(length));
                if (offset <= near) {
                    put(offsetByte(offset));
                } else {
                    put(0);
                    putWord(65536 - offset * unit);
                }
            }
            case COPY -> {
                int back = start + 4 - token.value();
                if (back > MaatFormat.BACK_MOST || token.value() < 0
                        || token.value() + length * unit > start) {
                    throw new IllegalArgumentException("a copy " + back + " bytes back");
                }
                put(control(length));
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

    /**
     * The control byte of a match, copy or repeat of {@code n} units:
     * {@code n}, or in the jump form 256 - 2n, minus its moves.
     */
    private int control(int n) {
        checkLength(n);
        if (!jump) {
            return n;
        }
        if (n > MaatFormat.JUMP_MOST) {
            throw new IllegalArgumentException("a match, copy or repeat of " + n
                    + " in the jump form");
        }
        return 256 - 2 * n;
    }

    /** The one-byte form of an offset of {@code o} units: 256 - o, or in the jump form minus its bytes. */
    private int offsetByte(int o) {
        return jump ? 256 - unit * o : 256 - o;
    }

    /** The unit at index {@code at} of the input. */
    private void putUnit(int at) {
        int value = input[at];
        for (int shift = (unit - 1) * 8; shift >= 0; shift -= 8) {
            put(value >>> shift);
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
