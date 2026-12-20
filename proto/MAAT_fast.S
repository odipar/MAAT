; -----------------------------------------------------------------------------
; MAAT_fast.S - a prototype of a faster ring decoder, for issue #7
;
; By Robbert van Dalen. Written by Claude (Anthropic's Claude Code) under
; Robbert's direction. Use it freely, including commercially, as long as your
; documentation says you used MAAT (see LICENSE).
;
; A PROTOTYPE, outside the format. It decodes at k = 2, at a MAAT_DEPTH
; above 1, with a budget of at most 32 bytes a call:
;
;       MAAT_UNIT       equ     2
;       MAAT_DEPTH      equ     6
;       MAAT_ALIGNED    equ     120     ; a ring of 120 bytes on a boundary
;               include "MAAT_fast.S"
;
; It reads the jump form of a stream of version 3, which proto/rig.py
; writes from a file whose matches and copies are at most 63 units, whose
; literal runs are at most 127 units and whose one-byte offsets are at
; most 127 units. A control byte is the distance of the jump into a ladder
; of moves, minus the bytes of the token:
;
;   match or copy   256 - 2n for n units, then the byte b of version 3,
;                   whose offset counts bytes: 256 - b bytes back, or 0
;                   and the word of the long form
;   literal run     $01, then 256 - 2n for n units, then the 2n bytes
;   call            $00, as in version 3, and the loop token and end code
;
; The calls and the caller's part are those of MAAT_wrap.S, with three
; changes. d1 and d3 count bytes, and d2 marks the token in hand:
;
;   d1.w  minus the bytes of the token in hand, 0 for none
;   d2.w  below 0, a match -d2 bytes back from a1; 0, a copy from a2; 1,
;         literals at a0, behind which the stream goes on
;   d3.w  the budget in bytes, from the caller; 0 at the return where the
;         output reaches the end of the budget
;
; and the ring is any multiple of 2 bytes: a caller splits a call where it
; would write past the ring's last byte, and sets a1 back to the ring's
; first byte between the two. A ring that is a multiple of the refill ends
; where a refill ends, so the caller makes one call a refill.
;
; A token that fits the budget adds its control byte to the budget and
; jumps by it into a ladder of 16 moves that ends in the read of the next
; token. One that does not fit copies the bytes the budget covers, keeps
; the rest in hand and returns, and the next call enters the path for its
; kind. A match whose source is behind the ring's first byte copies up to
; the ring's last byte and goes on from its first. Copies, and matches in
; the long form, go through a segment loop.
;
; Where MAAT_ALIGNED is 0 the ring is anywhere, below 32,768 bytes. Where
; it is N above 0, the ring is N bytes on a boundary of 256, N even and at
; most 256: the source is a1 with d2 added to its low byte, and the carry
; marks a source behind the ring's first byte, which is then 256 - N bytes
; before the sum.
; -----------------------------------------------------------------------------

        .if MAAT_UNIT<>2
        .error "MAAT_fast.S decodes at k = 2"
        .endif
        .if MAAT_DEPTH<2
        .error "MAAT_fast.S keeps its frames in memory: a MAAT_DEPTH above 1"
        .endif
        .if ^^defined MAAT_ALIGNED
        .else
MAAT_ALIGNED    equ     0
        .endif
        .if MAAT_ALIGNED>256
        .error "MAAT_ALIGNED is a ring of at most 256 bytes"
        .endif
        .if MAAT_ALIGNED&1
        .error "MAAT_ALIGNED is an even count of bytes"
        .endif

MAAT_SIGNATURE  equ     $4D410300+MAAT_UNIT

; Jump table: slot 0 branches to MAAT_init, and slot 1 is MAAT_resume
; itself.
                bra.w   MAAT_init
MAAT_resume:
        tst.w   d1
        beq.s   maat_token              ; the token in hand has ended
        tst.w   d2
        bmi.w   maat_match
        bne.s   maat_lit
        move.w  d3,d4
        bra.w   maat_segment            ; a copy in hand

; A control byte above 0 marks a literal run, and one of 0 a call.
maat_other:
        beq.w   maat_zero
        move.b  (a0)+,d1                ; minus the bytes of the run
; Literals at a0: the whole run, or the bytes the budget covers.
maat_lit:
        add.w   d1,d3
        bcc.s   maat_lcut               ; the run is longer than the budget
        jmp     maat_lend(pc,d1.w)
maat_lladder:
        .rept   16
        move.w  (a0)+,(a1)+
        .endr
maat_lend:
        tst.w   d3
        bne.s   maat_token
        moveq   #0,d1
        rts
maat_lcut:
        exg     d1,d3                   ; minus the bytes left in hand
        sub.w   d1,d3                   ; minus the budget
        moveq   #1,d2
        jmp     maat_lcend(pc,d3.w)
maat_lcladder:
        .rept   16
        move.w  (a0)+,(a1)+
        .endr
maat_lcend:
        moveq   #0,d3
        rts

; The next token. Where the span of the innermost open call has ended, the
; call closes and the stream goes on behind it.
maat_token:
        cmpa.l  a4,a0
        beq.w   maat_back
maat_read:
        moveq   #-1,d1
        move.b  (a0)+,d1                ; minus the bytes of a match
        bpl.s   maat_other
        moveq   #-1,d2
        move.b  (a0)+,d2                ; minus the offset, in bytes
        beq.w   maat_far
; A match of -d1 bytes at -d2 bytes: the whole match, or the bytes the
; budget covers, from a source in the ring.
maat_match:
        .if MAAT_ALIGNED
        move.l  a1,d5
        add.b   d2,d5                   ; the source, modulo 256
        movea.l d5,a3
        bcc.s   maat_mwrap              ; behind the ring's first byte
        .else
        move.w  d0,d5
        add.w   a1,d5
        add.w   d2,d5                   ; a carry: the source is in the ring
        bcc.s   maat_mwrap
        lea     (a1,d2.w),a3
        .endif
maat_msrc:
        add.w   d1,d3
        bcc.s   maat_mcut               ; the match is longer than the budget
        jmp     maat_mend(pc,d1.w)
maat_mladder:
        .rept   16
        move.w  (a3)+,(a1)+
        .endr
maat_mend:
        tst.w   d3
        bne.s   maat_token
        moveq   #0,d1
        rts
maat_mcut:
        exg     d1,d3                   ; minus the bytes left in hand
        sub.w   d1,d3                   ; minus the budget
        jmp     maat_mcend(pc,d3.w)
maat_mcladder:
        .rept   16
        move.w  (a3)+,(a1)+
        .endr
maat_mcend:
        moveq   #0,d3
        rts

; A source behind the ring's first byte, in its last bytes; d4 is minus
; the bytes to the ring's end. Where the token ends before the ring's last
; byte, it is a source in the ring; where the budget ends first, a cut;
; otherwise the bytes up to the ring's last byte, and the rest of the
; token from its first.
maat_mwrap:
        .if MAAT_ALIGNED
        moveq   #-1,d4
        move.b  d5,d4
        .if MAAT_ALIGNED<>256
        lea     MAAT_ALIGNED-256(a3),a3 ; the source in the ring
        .endif
        .else
        lea     (a1,d2.w),a3
        swap    d0
        adda.w  d0,a3                   ; N on: the source in the ring
        swap    d0
        move.w  d5,d4
        .endif
        cmp.w   d4,d1
        bge.w   maat_msrc               ; the token ends first
        move.w  d4,d5
        add.w   d3,d5
        ble.s   maat_wcut               ; the budget ends first
        sub.w   d4,d1
        move.w  d5,d3
        jmp     maat_wend(pc,d4.w)
maat_wladder:
        .rept   16
        move.w  (a3)+,(a1)+
        .endr
maat_wend:
        bra.w   maat_match
maat_wcut:
        add.w   d1,d3
        bra.w   maat_mcut

; The segment loop, for a copy and for a match in the long form. d4 is the
; budget on entry; a segment is minus the bytes of the budget or of the
; token, the fewer, up to the ring's last byte for a source behind its
; first.
maat_segment:
        neg.w   d4
        cmp.w   d1,d4
        bge.s   maat_fits
        move.w  d1,d4
maat_fits:
        tst.w   d2
        beq.s   maat_stream
        .if MAAT_ALIGNED
        move.l  a1,d5
        add.b   d2,d5
        movea.l d5,a3
        bcs.s   maat_copy               ; the source is in the ring
        ori.w   #$FF00,d5               ; minus the bytes to the ring's end
        .if MAAT_ALIGNED<>256
        lea     MAAT_ALIGNED-256(a3),a3
        .endif
        .else
        lea     (a1,d2.w),a3
        move.w  d0,d5
        add.w   a1,d5
        add.w   d2,d5
        bcs.s   maat_copy               ; the source is in the ring
        swap    d0
        adda.w  d0,a3                   ; N on: the source in the ring
        swap    d0
        .endif
        cmp.w   d5,d4
        bge.s   maat_copy
        move.w  d5,d4                   ; the segment stops at the end
        bra.s   maat_copy
maat_stream:
        movea.l a2,a3
        suba.w  d4,a2
maat_copy:
        sub.w   d4,d1
        add.w   d4,d3
        jmp     maat_copied(pc,d4.w)
maat_ladder:
        .rept   16
        move.w  (a3)+,(a1)+
        .endr
maat_copied:
        move.w  d3,d4
        beq.s   maat_return
        tst.w   d1
        bne.s   maat_segment
        bra.w   maat_token
maat_return:
        rts

; The end of a span: the stream goes on behind the call, and the span of
; the call around it ends that far on, as in MAAT_wrap.S.
maat_back:
        adda.w  (a5)+,a0
        movea.l a0,a4
        adda.w  (a5)+,a4
        bra.w   maat_token

; A word follows: negative, minus the offset of a match in bytes; positive,
; how far before the end of this token a copy of the stream begins.
maat_far:
        move.w  (a0)+,d5
        move.w  d3,d4
        move.w  d5,d2
        bmi.w   maat_segment            ; a match
        movea.l a0,a2                   ; a copy
        suba.w  d2,a2
        clr.w   d2
        bra.w   maat_segment

; A control byte of zero: a call, the loop token or the end code, as in
; MAAT_wrap.S.
maat_zero:
        moveq   #0,d1
        move.b  (a0)+,d1
        move.w  (a0)+,d5
        tst.w   d1
        beq.s   maat_tail
        move.l  a4,d2
        sub.l   a0,d2
        bmi.s   maat_outside
        bne.s   maat_push
        suba.w  d5,a0
        sub.w   d1,d5
        add.w   d5,(a5)
        lea     (a0,d1.w),a4
        bra.w   maat_read
maat_outside:
        moveq   #-1,d2
maat_push:
        move.w  d2,-(a5)
        suba.w  d5,a0
        sub.w   d1,d5
        move.w  d5,-(a5)
        lea     (a0,d1.w),a4
        bra.w   maat_read
maat_tail:
        subq.l  #4,a0
        tst.w   d5
        bne.s   maat_loop
        rts                             ; the end code
maat_loop:
        move.w  d3,d4
        move.w  d5,d2
        move.w  #$8000,d1               ; 32,768 bytes, then the token again
        bra.w   maat_segment

; MAAT_init: a0 = the stream, a1 = the ring's first byte, d3.w = N, and a5 =
; the address just past the stack of open calls.
MAAT_init:
        move.w  d3,d0
        swap    d0
        clr.w   d0                      ; N above
        sub.w   a1,d0                   ; -ring_start.low, exact modulo 65536
        moveq   #0,d2
        moveq   #0,d1                   ; no token in hand
        suba.l  a4,a4                   ; outside a call
        movea.l a0,a2
        rts
