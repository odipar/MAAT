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
 * that begin in its units, and the calls among them.
 *
 * <p>Every rule of doc/SPEC.md a stream can break is checked, and a broken
 * one is an {@link IllegalStateException} with the reason.
 */
public final class MaatDecoder {

    /** The registers of the decoder but the write pointer: a rewind saves these. */
    public record Saved(int at, int left, boolean ring, int source, int offset,
                        int spanEnd, int back, boolean ended) {}

    private final byte[] stream;
    private final int unit;
    private final byte[] ring;
    private int write;              // the next byte of the ring
    private long written;           // bytes written since the first
    private int at;                 // the next byte of the stream
    private int left;               // units left of the token in hand
    private boolean fromRing;       // the source is the ring, at offset
    private int source;             // or the stream, from this byte on
    private int offset;             // bytes back from the write pointer
    private int spanEnd = -1;       // where the span of a call ends
    private int back;               // where the stream goes on behind a call
    private boolean ended;
    private int reads;              // tokens the last refill read

    /** A decoder of {@code stream} at unit size {@code unit} through a ring of {@code ringSize} bytes. */
    public MaatDecoder(byte[] stream, int unit, int ringSize) {
        if (ringSize < unit || ringSize % unit != 0) {
            throw new IllegalArgumentException("a ring of " + ringSize + " bytes at k = " + unit);
        }
        this.stream = stream;
        this.unit = unit;
        this.ring = new byte[ringSize];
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
        return new Saved(at, left, fromRing, source, offset, spanEnd, back, ended);
    }

    /** The registers a rewind restores; the write pointer is left as it is. */
    public void restore(Saved saved) {
        at = saved.at();
        left = saved.left();
        fromRing = saved.ring();
        source = saved.source();
        offset = saved.offset();
        spanEnd = saved.spanEnd();
        back = saved.back();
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

    /**
     * What follows a token boundary without reading it: the offset in units
     * of a loop token, 0 for the end code, or -1 for any other token.
     */
    public int peekTail() {
        int here = at == spanEnd ? back : at;
        need(here, 4);
        if (u8(here) != 0 || u8(here + 1) != 0) {
            return -1;
        }
        int word = u16(here + 2);
        return word == 0 ? 0 : (65536 - word) / unit;
    }

    /** Reads tokens up to one with units; false at the end code. */
    private boolean token() {
        while (true) {
            if (at == spanEnd) {
                at = back;
                spanEnd = -1;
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
                    if (spanEnd >= 0) {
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
                    ring(65536 - word);
                    left = 65535;
                    return true;
                }
                if (spanEnd >= 0) {
                    throw bad("a call inside the span of a call, at " + start);
                }
                if (word < 1 || word > MaatFormat.BACK_MOST || at - word < 0) {
                    throw bad("a call before the stream, at " + start);
                }
                if (at - word + span > start) {
                    throw bad("the span of the call at " + start + " runs past it");
                }
                reads++;
                back = at;
                at -= word;
                spanEnd = at + span;
                continue;
            }
            if (control < 0x80) {
                left = control;
                need(at, 1);
                int b = u8(at++);
                if (b != 0) {
                    ring((256 - b) * unit);
                } else {
                    need(at, 2);
                    int word = u16(at);
                    at += 2;
                    if (word == 0) {
                        throw bad("a reserved token at " + start);
                    }
                    if (word >= 0x8000) {
                        ring(65536 - word);
                    } else {
                        fromRing = false;
                        source = at - word;
                        if (source < 0 || (unit > 1 && source % 2 != 0)) {
                            throw bad("a copy from the byte " + source + ", at " + start);
                        }
                        need(source, left * unit);
                    }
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
            if (spanEnd >= 0 && at > spanEnd) {
                throw bad("the token at " + start + " runs past the end of its span");
            }
            reads++;
            return true;
        }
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
        MaatDecoder decoder = new MaatDecoder(file.stream(), unit, file.reach() * unit);
        int size = file.size() / unit;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rewind = file.rewind() < 0 ? -1 : file.rewind() / unit;
        @Nullable Saved saved = null;
        if (rewind >= 0) {
            out.writeBytes(decoder.whole(rewind));
            saved = decoder.save();
            out.writeBytes(decoder.whole(size - rewind));
        } else {
            out.writeBytes(decoder.whole(size));
        }
        int tail = decoder.peekTail();
        if (tail < 0) {
            throw bad("the output ends at " + file.size() + " bytes, and the stream goes on");
        }
        if (tail > 0 && rewind >= 0) {
            throw bad("a loop token in a stream with a rewind point");
        }
        if (passes > 1 && tail == 0 && rewind < 0) {
            throw new IllegalArgumentException("the stream does not loop, and "
                    + passes + " passes repeat a loop");
        }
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
}
