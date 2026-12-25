package org.maat;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * The reference decoder, a refill at a time, in the steps the 68000
 * decoders make: the output goes through a ring of N bytes, a match reads
 * the ring at its offset, and a call replays the tokens of a span. A refill
 * reads a token only where its budget is left and the token in hand has
 * ended, as MAAT_wrap.S does, so the tokens a refill reads are the tokens
 * that begin in its units, and the calls among them. A call opens with its
 * span and the position behind it, and closes where the stream reaches the
 * end of its span; at most D calls are open at once. At version 4 the
 * tokens are in the jump form of doc/SPEC.md 3.9.
 *
 * <p>Every rule of doc/SPEC.md a stream can break is checked, and a broken
 * one is an {@link IllegalStateException} with the reason.
 */
public final class MaatDecoder {

    /**
     * The registers of the decoder but the write pointer, and the open calls,
     * outermost first: a rewind saves these. At version 4 {@code pending} is
     * the units of the match of a literal match, and {@code pendingAt} its
     * offset in bytes.
     */
    public record Saved(int at, int left, int pending, int pendingAt, boolean ring, int source,
                        int offset, int[] spanEnds, int[] backs, boolean ended) {}

    private final byte[] stream;
    private final int unit;
    private final byte[] ring;
    private int write;              // the next byte of the ring
    private long written;           // bytes written since the first
    private int at;                 // the next byte of the stream
    private int left;               // units left of the token in hand
    private int pending;            // version 4: the units of the match of a literal match
    private int pendingAt;          // and its offset in bytes
    private boolean fromRing;       // the source is the ring, at offset
    private int source;             // or the stream, from this byte on
    private int offset;             // bytes back from the write pointer
    private final int[] spanEnds;   // where the span of each frame ends
    private final int[] backs;      // where the stream goes on behind each
    private int open;               // the frames, the innermost last
    private int deepest;            // the most frames open at once so far
    private final boolean fold;     // version 3: a span's last call shares a frame
    private final boolean jump;     // version 4: the jump form
    private final int repeats;      // version 4: the repeats of one control byte
    private boolean ended;
    private int reads;              // tokens the last refill read
    private boolean loop;           // whether a loop token was read

    /** A decoder of {@code stream} at unit size {@code unit} through a ring of {@code ringSize} bytes, D = 1. */
    public MaatDecoder(byte[] stream, int unit, int ringSize) {
        this(stream, unit, ringSize, 1);
    }

    /**
     * A decoder of {@code stream} at unit size {@code unit} through a ring
     * of {@code ringSize} bytes, with at most {@code depth} frames open, of
     * the version {@link MaatFormat#version(int)}.
     */
    public MaatDecoder(byte[] stream, int unit, int ringSize, int depth) {
        this(stream, unit, ringSize, depth, MaatFormat.version(depth));
    }

    /**
     * A decoder of a stream of format version {@code version} at unit size
     * {@code unit} through a ring of {@code ringSize} bytes, with at most
     * {@code depth} frames open. At version 3 a call that is the last token
     * of a span goes on in the frame of the call around it. Version 4 is
     * version 3 in the jump form of doc/SPEC.md 3.9.
     */
    public MaatDecoder(byte[] stream, int unit, int ringSize, int depth, int version) {
        if (version < MaatFormat.FLAT_VERSION || version > MaatFormat.JUMP_VERSION) {
            throw new IllegalArgumentException("a version of " + version);
        }
        this.fold = version >= MaatFormat.VERSION;
        this.jump = version == MaatFormat.JUMP_VERSION;
        this.repeats = jump ? MaatFormat.jumpAt(unit).repeats() : 0;
        if (ringSize < unit || ringSize % unit != 0) {
            throw new IllegalArgumentException("a ring of " + ringSize + " bytes at k = " + unit);
        }
        if (depth < 1 || depth > MaatFormat.DEPTH_MOST) {
            throw new IllegalArgumentException("a D of " + depth);
        }
        this.stream = stream;
        this.unit = unit;
        this.ring = new byte[ringSize];
        this.spanEnds = new int[depth];
        this.backs = new int[depth];
    }

    /** The most frames open at once since the first refill. */
    public int deepest() {
        return deepest;
    }

    /** The tokens the last refill read, calls among them. */
    public int reads() {
        return reads;
    }

    /** Whether the decoder has read the end code. */
    public boolean ended() {
        return ended;
    }

    /** The registers a rewind saves. */
    public Saved save() {
        return new Saved(at, left, pending, pendingAt, fromRing, source, offset,
                Arrays.copyOf(spanEnds, open), Arrays.copyOf(backs, open), ended);
    }

    /** The registers a rewind restores; the write pointer is left as it is. */
    public void restore(Saved saved) {
        at = saved.at();
        left = saved.left();
        pending = saved.pending();
        pendingAt = saved.pendingAt();
        fromRing = saved.ring();
        source = saved.source();
        offset = saved.offset();
        open = saved.spanEnds().length;
        System.arraycopy(saved.spanEnds(), 0, spanEnds, 0, open);
        System.arraycopy(saved.backs(), 0, backs, 0, open);
        ended = saved.ended();
    }

    /**
     * Up to {@code budget} units more of the output: fewer only where the
     * stream ends.
     */
    public byte[] refill(int budget) {
        byte[] out = new byte[budget * unit];
        int n = 0;
        reads = 0;
        while (budget > 0) {
            if (left == 0 && !token()) {
                break;
            }
            int count = Math.min(left, budget);
            for (int i = 0; i < count * unit; i++) {
                byte b;
                if (fromRing) {
                    b = ring[Math.floorMod(write - offset, ring.length)];
                } else {
                    b = stream[source++];
                }
                ring[write] = b;
                write = write + 1 == ring.length ? 0 : write + 1;
                out[n++] = b;
            }
            written += count * unit;
            left -= count;
            budget -= count;
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    /** Reads tokens up to one with units; false at the end code. */
    private boolean token() {
        if (pending > 0) {
            left = pending;
            pending = 0;
            ring(pendingAt);
            return true;
        }
        while (true) {
            while (open > 0 && at == spanEnds[open - 1]) {
                open--;
                at = backs[open];
            }
            if (unit > 1 && at % 2 != 0) {
                throw bad("a token at the odd byte " + at);
            }
            need(at, 1);
            int start = at;
            int control = u8(at++);
            if (control == 0) {
                need(at, 3);
                int span = u8(at);
                int word = u16(at + 1);
                at += 3;
                if (span == 0) {
                    if (open > 0) {
                        throw bad("a loop or the end code inside the span of a call, at " + start);
                    }
                    at = start;
                    if (word == 0) {
                        ended = true;
                        return false;
                    }
                    if (word < 0x8000) {
                        throw bad("a reserved token at " + start);
                    }
                    reads++;
                    loop = true;
                    ring(65536 - word);
                    left = 65535;
                    return true;
                }
                if (word < 1 || word > MaatFormat.BACK_MOST || at - word < 0) {
                    throw bad("a call before the stream, at " + start);
                }
                if (at - word + span > start) {
                    throw bad("the span of the call at " + start + " runs past it");
                }
                // A call that is the last token of a span: the call around it
                // goes on behind the span this one calls, in the same frame.
                if (fold && open > 0 && at == spanEnds[open - 1]) {
                    if (backs[open - 1] - (at - word + span) > MaatFormat.BACK_MOST) {
                        throw bad("the stream goes on more than " + MaatFormat.BACK_MOST
                                + " bytes past the span of the call at " + start);
                    }
                    reads++;
                    at -= word;
                    spanEnds[open - 1] = at + span;
                    continue;
                }
                if (open == spanEnds.length) {
                    throw bad(open == 1 ? "a call inside the span of a call, at " + start
                            : "a call while " + open + " calls are open, at " + start);
                }
                reads++;
                backs[open] = at;
                at -= word;
                spanEnds[open++] = at + span;
                deepest = Math.max(deepest, open);
                continue;
            }
            if (jump) {
                jumpForm(start, control);
            } else if (control < 0x80) {
                left = control;
                need(at, 1);
                int b = u8(at++);
                if (b != 0) {
                    ring((256 - b) * unit);
                } else {
                    longForm(start);
                }
            } else if (unit > 1) {
                if (control != 0x80) {
                    throw bad("the control byte " + control + " at k = " + unit + ", at " + start);
                }
                need(at, 1);
                left = u8(at++);
                if (left == 0) {
                    throw bad("a literal run of no units, at " + start);
                }
                fromRing = false;
                source = at;
                at += left * unit;
                need(source, left * unit);
            } else if (control < 0xC0) {
                left = control - 0x7F;
                fromRing = false;
                source = at;
                at += left;
                need(source, left);
            } else {
                left = control - 0xBF;
                ring(1);
            }
            if (open > 0 && at > spanEnds[open - 1]) {
                throw bad("the token at " + start + " runs past the end of its span");
            }
            reads++;
            return true;
        }
    }

    /** Reads the word of a match or a copy in the long form. */
    private void longForm(int start) {
        need(at, 2);
        int word = u16(at);
        at += 2;
        if (word == 0) {
            throw bad("a reserved token at " + start);
        }
        if (word >= 0x8000) {
            ring(65536 - word);
            return;
        }
        fromRing = false;
        source = at - word;
        if (source < 0 || (unit > 1 && source % 2 != 0)) {
            throw bad("a copy from the byte " + source + ", at " + start);
        }
        need(source, left * unit);
    }

    /**
     * Reads a token of version 4 whose control byte is not 0: a literal
     * run, $01 and minus its moves, or 2j - 1 for a literal run or a repeat
     * where the unit size has codes of one byte; a literal match, twice the
     * units of its match, then minus the bytes of the offset, then the
     * unit; and a match, copy or repeat, minus its moves, then minus the
     * bytes of the offset, 0 and the word of the long form, or 1 for a
     * repeat. A move is two bytes of code, one a unit.
     */
    private void jumpForm(int start, int control) {
        if (repeats > 0 && control < 0x80 && control % 2 != 0) {
            int j = (control + 1) / 2;
            if (j <= repeats) {
                left = j;
                ring(unit);
            } else {
                literals(j - repeats);
            }
            return;
        }
        if (control > 1 && control < 0x80 && control % 2 != 0) {
            throw bad("the control byte " + control + ", at " + start);
        }
        need(at, 1);
        int b = u8(at++);
        if (control == 1) {
            if (b == 0 || b % 2 != 0) {
                throw bad("a literal run of " + (256 - b) + " moves, at " + start);
            }
            literals((256 - b) / 2);
        } else if (control < 0x80) {
            if (b < 2 || (256 - b) % unit != 0) {
                throw bad("the control byte " + control + " and offset byte " + b
                        + ", at " + start);
            }
            need(at, unit);
            fromRing = false;
            source = at;
            at += unit;
            left = 1;
            pending = control / 2;
            pendingAt = 256 - b;
        } else {
            if (control % 2 != 0 || control == 0x80) {
                throw bad("the control byte " + control + ", at " + start);
            }
            left = (256 - control) / 2;
            if (b == 0) {
                longForm(start);
            } else if (b == 1 && repeats == 0) {
                ring(unit);
            } else if (b == 1 || (256 - b) % unit != 0) {
                throw bad("an offset byte of " + b + ", at " + start);
            } else {
                ring(256 - b);
            }
        }
    }

    /** Reads a literal run of {@code n} units. */
    private void literals(int n) {
        left = n;
        fromRing = false;
        source = at;
        at += n * unit;
        need(source, n * unit);
    }

    private void ring(int bytes) {
        if (bytes % unit != 0) {
            throw bad("an offset of " + bytes + " bytes at k = " + unit);
        }
        if (bytes > ring.length) {
            throw bad("an offset of " + bytes + " bytes, beyond the ring of " + ring.length);
        }
        if (bytes > written) {
            throw bad("an offset of " + bytes + " bytes, before the first byte of the output");
        }
        fromRing = true;
        offset = bytes;
    }

    private void need(int from, int count) {
        if (from < 0 || from + count > stream.length) {
            throw bad("the stream ends before byte " + (from + count));
        }
    }

    private int u8(int index) {
        return stream[index] & 0xFF;
    }

    private int u16(int index) {
        return u8(index) << 8 | u8(index + 1);
    }

    private static IllegalStateException bad(String reason) {
        return new IllegalStateException(reason);
    }

    /**
     * The output of a file: the pass of O bytes, then {@code passes} - 1
     * repeats of its loop section, through a ring of M·k bytes. A stream
     * that does not loop has one pass.
     *
     * @throws IllegalStateException where the stream breaks a rule
     */
    public static byte[] decode(MaatFormat.File file, int passes) {
        int unit = file.unit();
        MaatDecoder decoder = new MaatDecoder(file.stream(), unit, file.reach() * unit,
                file.depth(), file.version());
        int size = file.size() / unit;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rewind = file.rewind() < 0 ? -1 : file.rewind() / unit;
        @Nullable Saved saved = null;
        if (rewind >= 0) {
            out.writeBytes(decoder.whole(rewind));
            saved = decoder.save();
            if (file.version() != MaatFormat.FLAT_VERSION && saved.spanEnds().length > 0) {
                throw bad("a call open at the rewind point, in a file of version "
                        + file.version());
            }
            out.writeBytes(decoder.whole(size - rewind));
        } else {
            out.writeBytes(decoder.whole(size));
        }
        if (decoder.loop) {
            throw bad("a loop token before the output has " + file.size() + " bytes");
        }
        if (decoder.left > 0 || decoder.pending > 0) {
            throw bad("a token that writes past the " + file.size() + " bytes of the output");
        }
        // the units of the loop: 0 where the stream ends
        int tail = 0;
        if (decoder.token()) {
            if (!decoder.loop) {
                throw bad("the output ends at " + file.size() + " bytes, and the stream goes on");
            }
            tail = decoder.offset / unit;
        }
        if (tail > 0 && rewind >= 0) {
            throw bad("a loop token in a stream with a rewind point");
        }
        if (passes > 1 && tail == 0 && rewind < 0) {
            throw new IllegalArgumentException("the stream does not loop, and "
                    + passes + " passes repeat a loop");
        }
        fits(passes, file.size(), (rewind < 0 ? tail : size - rewind) * (long) unit);
        for (int pass = 1; pass < passes; pass++) {
            if (saved != null) {
                decoder.restore(saved);
                out.writeBytes(decoder.whole(size - rewind));
            } else if (tail > 0) {
                out.writeBytes(decoder.whole(tail));
            }
        }
        return out.toByteArray();
    }

    /** The most bytes that a decoder returns for a file. */
    static final int OUTPUT_MOST = Integer.MAX_VALUE;

    /**
     * Checks that {@code passes} of a file are not more than
     * {@link #OUTPUT_MOST} bytes, where the first pass is {@code first}
     * bytes, and each other one {@code loop} bytes.
     */
    static void fits(int passes, long first, long loop) {
        if (first > OUTPUT_MOST || (passes > 1 && passes - 1 > (OUTPUT_MOST - first) / loop)) {
            throw new IllegalArgumentException(passes + " passes of the file are more than "
                    + OUTPUT_MOST + " bytes");
        }
    }

    private byte[] whole(int units) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (units > 0) {
            int count = Math.min(units, 65535);
            byte[] part = refill(count);
            out.writeBytes(part);
            if (part.length != count * unit) {
                throw bad("the end code after " + (written / unit) + " units, before the output ends");
            }
            units -= count;
        }
        return out.toByteArray();
    }

    /**
     * The most frames open at once in a stream of version 3 at {@code unit},
     * read from its first token to its end code or loop token: a call that
     * is the last token of a span goes on in the frame of the call around
     * it.
     */
    public static int frames(byte[] stream, int unit) {
        return folds(stream, unit, false)[0];
    }

    /**
     * {@link #frames}, and the furthest the stream goes on past the span of
     * a call that is the last token of a span.
     */
    static int[] folds(byte[] stream, int unit, boolean jump) {
        int repeats = jump ? MaatFormat.jumpAt(unit).repeats() : 0;
        java.util.ArrayDeque<int[]> open = new java.util.ArrayDeque<>();
        int deepest = 0;
        int furthest = 0;
        int at = 0;
        while (true) {
            while (!open.isEmpty() && at == open.peek()[1]) {
                at = open.pop()[0];
            }
            int control = stream[at++] & 0xFF;
            if (control == 0) {
                int span = stream[at] & 0xFF;
                int word = (stream[at + 1] & 0xFF) << 8 | stream[at + 2] & 0xFF;
                at += 3;
                if (span == 0) {
                    return new int[] {deepest, furthest};
                }
                if (!open.isEmpty() && at == open.peek()[1]) {
                    furthest = Math.max(furthest, open.peek()[0] - (at - word + span));
                    open.peek()[1] = at - word + span;
                } else {
                    open.push(new int[] {at, at - word + span});
                    deepest = Math.max(deepest, open.size());
                }
                at -= word;
            } else if (jump && control < 0x80 && control % 2 != 0 && repeats > 0) {
                int j = (control + 1) / 2;
                if (j > repeats) {
                    at += (j - repeats) * unit;
                }
            } else if (jump && control == 1) {
                at += 1 + (256 - (stream[at] & 0xFF)) / 2 * unit;
            } else if (jump && control < 0x80) {
                at += 1 + unit;
            } else if (jump) {
                at += stream[at] == 0 ? 3 : 1;
            } else if (control < 0x80) {
                at += stream[at] == 0 ? 3 : 1;
            } else if (unit > 1) {
                at += 1 + (stream[at] & 0xFF) * unit;
            } else if (control < 0xC0) {
                at += control - 0x7F;
            }
        }
    }
}
