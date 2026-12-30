package org.maat;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * The reference decoder of a column of version 5. It writes through a ring
 * of N bytes as 68k/MAAT_rows.S does, and checks every rule of doc/SPEC.md
 * 9.6 that a stream can break.
 */
public final class RowDecoder {

    /** An open call: where its span ends, and where the stream goes on behind it. */
    private record Frame(int end, int back) {}

    private final RowFile file;
    private final byte[] bytes;
    private final int unit;
    private final byte[] ring;
    private final Deque<Frame> frames = new ArrayDeque<>();
    private int write;      // where the next unit is written, in the ring
    private long written;   // the bytes written so far
    private int at;         // the next byte of the file
    private int deepest;
    private boolean added;  // whether an added match was read
    private boolean moved;  // whether a go to was read behind the last unit
    private long turned;    // the bytes written before the last go to, 0 without one
    private int turn;       // the byte of the file to which it leads

    // the token in hand
    private int left;       // its units left
    private boolean literal;
    private int offset;     // of a match in bytes, 0 for a skip
    private int add;        // the constant of an added match
    private int then;       // the units of the match behind the unit of a literal match
    private int thenFrom;   // its offset

    /** A decoder of column {@code j} of a file, from its first byte. */
    public RowDecoder(RowFile file, int j) {
        this.file = file;
        bytes = file.bytes();
        unit = file.unit();
        ring = new byte[file.ring()];
        at = file.starts()[j];
    }

    /** The most frames open at once so far. */
    public int deepest() {
        return deepest;
    }

    /**
     * The columns of a file for {@code passes} passes: the output of each
     * column, and then its loop from the loop point on {@code passes} - 1
     * times.
     *
     * @throws IllegalArgumentException where {@code passes} is not 1 and the
     *     file does not loop
     * @throws IllegalStateException where a stream breaks a rule
     */
    public static byte[][] decode(RowFile file, int passes) {
        if (passes < 1 || (passes > 1 && file.loop() < 0)) {
            throw new IllegalArgumentException(passes
                    + " passes of a file, and only a loop has more than 1");
        }
        MaatDecoder.fits(passes, (long) file.columns() * file.size(),
                (long) file.columns() * (file.size() - file.loop()));
        byte[][] out = new byte[file.columns()][];
        for (int j = 0; j < out.length; j++) {
            try {
                out[j] = new RowDecoder(file, j).played(passes);
            } catch (IllegalStateException e) {
                throw new IllegalStateException("column " + j + ": " + e.getMessage(), e);
            }
        }
        return out;
    }

    /**
     * Whether a column of the file has an added match. A file without one
     * plays on the reader's build of MAAT_ADDED = 0.
     *
     * @throws IllegalStateException where a stream breaks a rule
     */
    public static boolean added(RowFile file) {
        for (int j = 0; j < file.columns(); j++) {
            RowDecoder decoder = new RowDecoder(file, j);
            try {
                decoder.played(1);
            } catch (IllegalStateException e) {
                throw new IllegalStateException("column " + j + ": " + e.getMessage(), e);
            }
            if (decoder.added) {
                return true;
            }
        }
        return false;
    }

    /**
     * The output of the column and {@code passes} - 1 repeats of its loop.
     * Every pass behind them has to be the same. The check ends at a go to
     * at byte O + N or later that leads to the same byte of the file, at the
     * same byte of the loop, as one before it: from O + N on the ring has
     * bytes of the loop alone. The bytes of a loop that repeats a part count
     * from the start of that part, so a stream whose loop has another length
     * ends too.
     */
    private byte[] played(int passes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // in parts, so that a damaged size does not reserve the whole output
        for (int rest = file.size(); rest > 0; rest -= PART) {
            out.writeBytes(next(Math.min(rest, PART)));
        }
        if (file.loop() < 0) {
            return out.toByteArray();
        }
        byte[] first = out.toByteArray();
        int length = file.size() - file.loop();
        int part = 1;
        while (length % part != 0 || !Arrays.equals(first, file.loop() + part, first.length,
                first, file.loop(), first.length - part)) {
            part++;
        }
        Set<Long> seen = new HashSet<>();
        while (true) {
            long before = written;
            int at = (int) ((before - file.size()) % length);
            byte[] next = next(unit);
            if (turned == before && before >= (long) file.size() + ring.length
                    && !seen.add((long) turn << 32 | at % part)) {
                break;
            }
            if (!Arrays.equals(next, 0, unit, first, file.loop() + at, file.loop() + at + unit)) {
                throw bad("byte " + before + " of the output is not the byte " + length
                        + " before it");
            }
        }
        for (int pass = 1; pass < passes; pass++) {
            out.write(first, file.loop(), length);
        }
        return out.toByteArray();
    }

    /** The bytes of a column that {@link #played} decodes at a time. */
    private static final int PART = 65536;

    /** The next {@code count} bytes of the column, a whole number of units. */
    public byte[] next(int count) {
        byte[] out = new byte[count];
        for (int to = 0; to < count; to += unit) {
            if (left == 0) {
                token();
            }
            left--;
            int from = unit();
            System.arraycopy(ring, from, out, to, unit);
        }
        return out;
    }

    /** Writes a unit of the token in hand, and returns where it is in the ring. */
    private int unit() {
        int to = write;
        if (literal) {
            for (int i = 0; i < unit; i++) {
                ring[to + i] = (byte) read();
            }
        } else if (offset > 0) {
            if (offset > written) {
                throw bad("a match " + offset + " bytes back at byte " + written
                        + " of the output");
            }
            int from = Math.floorMod(to - offset, ring.length);
            if (unit == 1) {
                int value = (ring[from] & 0xFF) + add;
                if (value < 0 || value > 255) {
                    throw bad("a sum of " + value + " in an added match");
                }
                ring[to] = (byte) value;
            } else {
                int value = (ring[from] & 0xFF) << 8 | (ring[from + 1] & 0xFF);
                value += add;
                ring[to] = (byte) (value >> 8);
                ring[to + 1] = (byte) value;
            }
        } else if (written < ring.length) {
            throw bad("a skip at byte " + written + " of the output");
        }
        write = (to + unit) % ring.length;
        written += unit;
        moved = false;
        if (left == 0 && then > 0) {
            left = then;
            then = 0;
            literal = false;
            offset = thenFrom;
            add = 0;
        }
        return to;
    }

    /** The next byte of the stream. */
    private int read() {
        if (at >= bytes.length) {
            throw bad("the stream goes on past the end of the file");
        }
        return bytes[at++] & 0xFF;
    }

    private int readWord() {
        int high = read();
        return high << 8 | read();
    }

    /** Puts a match of n units in hand, whose offset byte is b: 0 is a skip. */
    private void match(int n, int b, int sum) {
        left = n;
        literal = false;
        offset = back(b);
        add = sum;
    }

    private void literals(int n) {
        left = n;
        literal = true;
    }

    /** The offset in bytes of an offset byte, 0 for a skip. */
    private int back(int b) {
        if (b == 0) {
            return 0;
        }
        int back = 256 - b;
        if (back >= ring.length || back % unit != 0) {
            throw bad("an offset of " + back + " bytes in a ring of " + ring.length);
        }
        return back;
    }

    /** A place in the stream so many bytes before the read position, up to
     *  the 4,294,967,295 of an unsigned long. */
    private int target(long back) {
        long to = at - back;
        if (to < RowFile.HEADER + 4 * file.columns() || to % unit != 0) {
            throw bad("a token that goes " + back + " bytes back, to byte " + to
                    + " of the file");
        }
        return (int) to;
    }

    /** Reads tokens up to one that writes units, and puts it in hand. */
    private void token() {
        RowFile.Codes codes = RowFile.Codes.at(unit);
        while (left == 0) {
            for (Frame open = frames.peek(); open != null && at == open.end();
                    open = frames.peek()) {
                at = open.back();
                frames.pop();
            }
            int c = read();
            if (c == 0) {
                move();
                continue;
            }
            int n = (c + 1) / 2;
            if (c > 128 && c % 2 == 1) {
                throw bad(String.format("a control byte of $%02X", c));
            } else if (c == 128) {
                int b = read();
                int w = 65536 - readWord();
                if (w % 2 != 0 || w / 2 > RowFile.LONG_MOST) {
                    throw bad(String.format("a long form of $%04X", 65536 - w));
                }
                match(w / 2, b, 0);
            } else if (c > 128) {
                match((256 - c) / 2, read(), 0);
            } else if (c % 2 == 0) {
                literals(1);
                then = c / 2;
                thenFrom = back(read());
            } else if (unit == 2) {
                int b = read();
                if (b == 0) {
                    literals(n);
                } else {
                    match(n, b, readWord());
                    added = true;
                }
            } else if (c > 96) {
                literals(n - 48);
            } else if (n <= codes.repeats()) {
                match(n, 255, 0);
            } else {
                int b = read();
                if (b == 0) {
                    throw bad("an added match with an offset byte of 0");
                }
                match(n - codes.repeats() + 1, b, (byte) read());
                added = true;
            }
            Frame open = frames.peek();
            // the units of a literal run and of a literal match are in the span
            if (open != null && at + (literal ? left * unit : 0) > open.end()) {
                throw bad("a token that runs past the end of a span");
            }
        }
    }

    /**
     * Reads the rest of a token whose control byte is 0: a call, a go to or
     * the end token.
     */
    private void move() {
        int m = read();
        Frame open = frames.peek();
        if (m == 0) {
            long back = ((long) readWord() << 16) + readWord();
            if (back == 0) {
                throw bad("the end token at byte " + written + " of the output");
            }
            if (open != null) {
                throw bad("a go to in the span of a call");
            }
            if (moved) {
                throw bad("a go to that leads to a go to");
            }
            moved = true;
            at = target(back);
            turned = written;
            turn = at;
            return;
        }
        int w = readWord();
        if (open != null && at > open.end()) {
            throw bad("a token that runs past the end of a span");
        }
        int from = target(w);
        if (from + m > at - 4) {
            throw bad("a call of " + m + " bytes from " + w + " bytes back");
        }
        if (open != null && at == open.end()) {
            // the last token of a span: its frame goes on
            frames.pop();
            frames.push(new Frame(from + m, open.back()));
        } else {
            if (frames.size() == file.depth()) {
                throw bad("a call with " + frames.size() + " frames open, and D is "
                        + file.depth());
            }
            frames.push(new Frame(from + m, at));
            deepest = Math.max(deepest, frames.size());
        }
        at = from;
    }

    private static IllegalStateException bad(String message) {
        return new IllegalStateException(message);
    }
}
