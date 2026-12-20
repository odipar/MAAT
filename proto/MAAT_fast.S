; -----------------------------------------------------------------------------
; MAAT_fast.S - a prototype of a faster ring decoder, for issue #7
;
; By Robbert van Dalen. Written by Claude (Anthropic's Claude Code) under
; Robbert's direction. Use it freely, including commercially, as long as your
; documentation says you used MAAT (see LICENSE).
;
; A PROTOTYPE, outside the format. It reads a stream of version 3 whose
; one-byte match offset counts bytes, as proto/rig.py rewrites a file of
; version 3 whose one-byte offsets are at most 127 units. It decodes at
; k = 2, at a MAAT_DEPTH above 1, in calls of at most 16 units:
;
;       MAAT_UNIT       equ     2
;       MAAT_DEPTH      equ     6
;       MAAT_ALIGNED    equ     256     ; a ring of 256 bytes on a boundary
;               include "MAAT_fast.S"
;
; The calls, the registers and the caller's part are those of MAAT_wrap.S,
; with two changes. d2 marks the token in hand:
;
;   d2.w  below 0, a match -d2 bytes back from a1; 0, a copy from a2; 1,
;         literals at a0, behind which the stream goes on
;
; and the ring is any multiple of 2 bytes: a caller splits a call where it
; would write past the ring's last byte, and sets a1 back to the ring's
; first byte between the two.
;
; A token whose units fit the budget subtracts them from it and enters a
; ladder of 16 moves that ends in the read of the next token. One that does
; not fit copies the units the budget covers, keeps the rest in hand and
; returns, and the next call enters the path for its kind. A match whose
; source is behind the ring's first byte copies up to the ring's last byte
; and goes on from its first. Copies, and matches in the long form, go
; through the segment loop of MAAT_wrap.S.
;
; Where MAAT_ALIGNED is N above 0, the ring is N bytes on a boundary of
; 256, N even and at most 256: the source is a1 with d2 added to its low
; byte, and the carry marks a source behind the ring's first byte, which
; is then 256 - N bytes before the sum. At N = 256 a match 256 bytes back
; at the ring's first byte goes to the segment loop. A ring that is a
; multiple of the refill ends where a refill ends, so the caller makes one
; call a refill.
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

; The units from a source behind the ring's first byte to its last byte.
        .if MAAT_ALIGNED
maat_to equr    d4
        .else
maat_to equr    d5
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

; Literals: n units at a0, the whole run, or the units the budget covers.
maat_run:
        move.b  (a0)+,d1                ; n literal units
maat_lit:
        sub.w   d1,d3
        bcs.s   maat_lcut
        add.w   d1,d1
        neg.w   d1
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
        add.w   d1,d3                   ; the budget
        sub.w   d3,d1                   ; the units left in hand
        moveq   #1,d2
        add.w   d3,d3
        neg.w   d3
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
        moveq   #0,d1
        move.b  (a0)+,d1                ; the control byte
        bmi.s   maat_run
        beq.w   maat_zero
        moveq   #-1,d2
        move.b  (a0)+,d2                ; minus the offset, in bytes
        beq.w   maat_far
; A match of d1 units at -d2 bytes: the whole match, or the units the
; budget covers, from a source in the ring.
maat_match:
        .if MAAT_ALIGNED
        move.l  a1,d5
        add.b   d2,d5                   ; the source, modulo the ring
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
        sub.w   d1,d3
        bcs.s   maat_mcut
        add.w   d1,d1
        neg.w   d1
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
        add.w   d1,d3                   ; the budget
        sub.w   d3,d1                   ; the units left in hand
        add.w   d3,d3
        neg.w   d3
        jmp     maat_mcend(pc,d3.w)
maat_mcladder:
        .rept   16
        move.w  (a3)+,(a1)+
        .endr
maat_mcend:
        moveq   #0,d3
        rts

; A source behind the ring's first byte, in its last bytes. Where the token
; ends before the ring's last byte, it is a source in the ring; where the
; budget ends first, a cut; otherwise the units up to the ring's last byte,
; and the rest of the token from its first.
maat_mwrap:
        .if MAAT_ALIGNED
        moveq   #0,d4
        sub.b   d5,d4                   ; bytes to the ring's end
        .if MAAT_ALIGNED=256
        beq.s   maat_mring              ; 256 bytes back, at the ring's start
        .else
        lea     MAAT_ALIGNED-256(a3),a3 ; the source in the ring
        .endif
        .else
        lea     (a1,d2.w),a3
        swap    d0
        adda.w  d0,a3                   ; N on: the source in the ring
        swap    d0
        neg.w   d5                      ; bytes to the ring's end
        .endif
        lsr.w   #1,maat_to              ; units to the ring's end
        cmp.w   d1,maat_to
        bcc.w   maat_msrc               ; the token ends first
        cmp.w   d3,maat_to
        bcc.s   maat_wcut               ; the budget ends first
        sub.w   maat_to,d1
        sub.w   maat_to,d3
        add.w   maat_to,maat_to
        neg.w   maat_to
        jmp     maat_wend(pc,maat_to.w)
maat_wladder:
        .rept   16
        move.w  (a3)+,(a1)+
        .endr
maat_wend:
        bra.w   maat_match
        .if MAAT_ALIGNED=256
maat_mring:
        move.w  d3,d4
        bra.w   maat_segment
        .endif
maat_wcut:
        sub.w   d1,d3
        bra.w   maat_mcut

; The segment loop of MAAT_wrap.S, for a copy and for a match in the long
; form: the units left of the budget or of the token, the fewer, up to the
; ring's last byte for a source behind its first.
maat_segment:
        cmp.w   d1,d4
        bls.s   maat_fits
        move.w  d1,d4
maat_fits:
        tst.w   d2
        beq.s   maat_stream
        movea.l a1,a3
        adda.w  d2,a3
        move.w  d0,d5
        add.w   a1,d5
        add.w   d2,d5
        bcs.s   maat_copy
        neg.w   d5                      ; bytes from the source to the end
        lsr.w   #1,d5
        cmp.w   d4,d5
        bcc.s   maat_wrapped
        move.w  d5,d4                   ; the segment stops at the end
maat_wrapped:
        move.l  d0,d5
        clr.w   d5
        swap    d5                      ; N, zero-extended
        adda.l  d5,a3
        bra.s   maat_copy
maat_stream:
        movea.l a2,a3
        adda.w  d4,a2
        adda.w  d4,a2
maat_copy:
        sub.w   d4,d1
        sub.w   d4,d3
        add.w   d4,d4
        neg.w   d4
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
        moveq   #-1,d1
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
