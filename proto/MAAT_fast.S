; -----------------------------------------------------------------------------
; MAAT_fast.S - a prototype of a faster ring decoder, for issue #7
;
; By Robbert van Dalen. Written by Claude (Anthropic's Claude Code) under
; Robbert's direction. Use it freely, including commercially, as long as your
; documentation says you used MAAT (see LICENSE).
;
; A PROTOTYPE, outside the format. It decodes at a MAAT_DEPTH above 1,
; with a budget of at most MAAT_RUNG units a call, 32 at k = 1 and 16 at k
; = 2 or 4, through a ring of N bytes on a boundary of 256, N a multiple of
; the unit size and at most 256:
;
;       MAAT_UNIT       equ     2
;       MAAT_DEPTH      equ     6
;       MAAT_ALIGNED    equ     120     ; a ring of 120 bytes on a boundary
;               include "MAAT_fast.S"
;
; A symbol that is not set is the default: MAAT_UNIT 2, MAAT_ALIGNED 256
; and MAAT_DEPTH 6, the D the packer writes by default. With none set, the
; build is k = 2 through a ring of 256 bytes.
;
; It reads a stream of the version 4 of proto/README.md as written, and at
; k = 2 one of version 3 that proto/rig.py rewrites in the same form, from
; a file whose matches and copies are at most 63 units, whose literal runs
; are at most 127 units and whose one-byte offsets are at most 254 bytes.
; A control byte is minus twice the units of the token, the distance of
; the jump into a ladder of moves of a unit, 2 bytes each, or a positive
; code:
;
;   match or copy   256 - 2n for n units, then 256 - ko for o units back,
;                   or 0 and the word of the long form
;   repeat          at k = 2 or 4, 256 - 2n for n units, then 1: the unit
;                   before the write position, n times; at k = 1, 2n - 1
;                   for n from 1 to 48
;   literal run     at k = 2 or 4, $01, then 256 - 2n for n units, then
;                   the units; at k = 1, 2n + 95 for n from 1 to 16, then
;                   the n bytes
;   literal match   2n, then 256 - ko, then one unit: the unit, then a
;                   match of n units o units back from behind it
;   call            $00, as in version 3, and the loop token and end code
;
; The calls and the caller's part are those of MAAT_wrap.S, with three
; changes. d1 and d3 count 2 a unit, bytes at k = 2, and d2 marks the
; token in hand:
;
;   d1.w  minus twice the units of the token in hand, $FF00 for none
;   d2.w  below 0, a match -d2 bytes back from a1; 0, a copy from a2; 1,
;         literals at a0, behind which the stream goes on; 2, a repeat
;   d3.w  twice the units of the budget, from the caller; 0 at the return
;         where the output reaches the end of the budget
;
; and a caller splits a call where it would write past the ring's last
; byte, and sets a1 back to the ring's first byte between the two. A ring
; that is a multiple of the refill ends where a refill ends, so the caller
; makes one call a refill.
;
; A token that ends before the end of the budget adds its control byte to
; the budget and jumps by it into a ladder of MAAT_RUNG moves that ends in
; the read of the next token. One that reaches the end of the budget
; copies the units the budget covers, keeps the rest in hand and returns,
; and the next call enters the path for its kind. Copies, and matches in
; the long form, go through a segment loop.
;
; A match adds its offset byte to the low byte of a1. A carry marks a
; source in the ring. Without a carry the offset byte is 0, the long form,
; or at k = 2 or 4 1, a repeat, or the source is behind the ring's first
; byte, 256 - N bytes before the sum, and the match copies up to the
; ring's last byte and goes on from its first. At k = 1 the add of an
; offset byte of 1 to a low byte of $FF sets the carry, a source in the
; ring, so an offset byte of 1 is a match. The high byte of d1 is $FF at
; the read of a control byte, so the read is one move.b.
; -----------------------------------------------------------------------------

        .if ^^defined MAAT_UNIT
        .else
MAAT_UNIT       equ     2
        .endif
        .if ^^defined MAAT_ALIGNED
        .else
MAAT_ALIGNED    equ     256
        .endif
        .if ^^defined MAAT_DEPTH
        .else
MAAT_DEPTH      equ     6
        .endif

        .if MAAT_UNIT<>1
        .if MAAT_UNIT<>2
        .if MAAT_UNIT<>4
        .error "MAAT_UNIT is 1, 2 or 4"
        .endif
        .endif
        .endif
        .if MAAT_DEPTH<2
        .error "MAAT_fast.S keeps its frames in memory: a MAAT_DEPTH above 1"
        .endif
        .if MAAT_ALIGNED<MAAT_UNIT
        .error "MAAT_fast.S decodes a ring on a boundary of 256: MAAT_ALIGNED N"
        .endif
        .if MAAT_ALIGNED>256
        .error "MAAT_ALIGNED is a ring of at most 256 bytes"
        .endif
        .if (MAAT_ALIGNED/MAAT_UNIT)*MAAT_UNIT<>MAAT_ALIGNED
        .error "MAAT_ALIGNED is a multiple of the unit size"
        .endif

        .if MAAT_UNIT=1
MAAT_RUNG       equ     32
MAAT_REPEATS    equ     48              ; the repeats of one byte
        .else
MAAT_RUNG       equ     16
        .endif

MAAT_SIGNATURE  equ     $4D410300+MAAT_UNIT

; A unit from a3 to a1, from the stream at a0 to a1, and from d4 to a1.
        .macro MAAT_COPY
        .if MAAT_UNIT=4
        move.l  (a3)+,(a1)+
        .endif
        .if MAAT_UNIT=2
        move.w  (a3)+,(a1)+
        .endif
        .if MAAT_UNIT=1
        move.b  (a3)+,(a1)+
        .endif
        .endm

        .macro MAAT_LITERAL
        .if MAAT_UNIT=4
        move.l  (a0)+,(a1)+
        .endif
        .if MAAT_UNIT=2
        move.w  (a0)+,(a1)+
        .endif
        .if MAAT_UNIT=1
        move.b  (a0)+,(a1)+
        .endif
        .endm

        .macro MAAT_FILL
        .if MAAT_UNIT=4
        move.l  d4,(a1)+
        .endif
        .if MAAT_UNIT=2
        move.w  d4,(a1)+
        .endif
        .if MAAT_UNIT=1
        move.b  d4,(a1)+
        .endif
        .endm

; The word of a token, hh then ll, into d5.w. At k = 2 or 4 it is on an
; even byte; at 1 the high byte goes through the stack.
        .macro MAAT_WORD
        .if MAAT_UNIT=1
        move.b  (a0)+,-(sp)
        move.w  (sp)+,d5
        move.b  (a0)+,d5
        .else
        move.w  (a0)+,d5
        .endif
        .endm

; Minus the bytes to the ring's end in count, to minus twice its units.
        .macro MAAT_HALVE count
        .if MAAT_UNIT=1
        add.w   \count,\count
        .endif
        .if MAAT_UNIT=4
        asr.w   #1,\count
        .endif
        .endm

; A branch that is short at k = 2 and 4, past the longer ladders of k = 1.
        .macro MAAT_BRANCH cc,target
        .if MAAT_UNIT=1
        b\{cc}.w \target
        .else
        b\{cc}.s \target
        .endif
        .endm

; Jump table: slot 0 branches to MAAT_init, and slot 1 is MAAT_resume
; itself.
                bra.w   MAAT_init
MAAT_resume:
        tst.b   d1
        MAAT_BRANCH eq,maat_token       ; none in hand
        tst.w   d2
        bmi.w   maat_rmatch
        bne.w   maat_rlit
        move.w  d3,d4
        bra.w   maat_segment            ; a copy in hand

; A cut inside a match read just now: d2 is the source less a1.
maat_fmcut:
        move.w  d5,d2
        sub.w   a1,d2
; A cut inside a match: the bytes the budget covers, and the rest in hand.
maat_mcut:
        sub.w   d3,d1                   ; minus the budget
        jmp     maat_mcend(pc,d1.w)
maat_mcladder:
        .rept   MAAT_RUNG
        MAAT_COPY
        .endr
maat_mcend:
        move.b  d3,d1                   ; minus twice the units left, $FF00 for none
        moveq   #0,d3
        rts

; A match with its offset in d2.
maat_rmatch:
        move.l  a1,d5
        add.b   d2,d5
        movea.l d5,a3
        bcc.w   maat_mwrap
; A match whose source a3 is in the ring.
maat_rsrc:
        add.w   d1,d3
        ble.s   maat_mcut
        jmp     maat_mend(pc,d1.w)

; The end of a span: the stream goes on behind the call, and the span of
; the call around it ends that far on.
maat_back:
        adda.w  (a5)+,a0
        movea.l a0,a4
        adda.w  (a5)+,a4
        bra.s   maat_token

maat_mladder:
        .rept   MAAT_RUNG
        MAAT_COPY
        .endr
maat_mend:
maat_token:
        cmpa.l  a4,a0
        beq.s   maat_back
maat_read:
        move.b  (a0)+,d1                ; minus twice the units of a match
        bpl.s   maat_other
        move.l  a1,d5
        add.b   (a0)+,d5                ; the source, modulo 256
        movea.l d5,a3
        MAAT_BRANCH cc,maat_fwrap       ; the long form, a repeat, or a wrap
        add.w   d1,d3
        MAAT_BRANCH le,maat_fmcut       ; the match reaches the end of the budget
        jmp     maat_mend(pc,d1.w)

; A control byte of 0 marks a call, and one of 2n, n from 1 to 63, a
; literal match. At k = 2 or 4 one of 1 marks a literal run; at k = 1 an
; odd one 2j - 1 a repeat of j units, j up to 48, or a literal run of j -
; 48, and not.b makes it minus twice j.
maat_other:
        beq.s   maat_tzero
        .if MAAT_UNIT=1
        btst    #0,d1
        bne.s   maat_odd
        moveq   #-1,d2                  ; a literal match
        move.b  (a0)+,d2                ; minus the offset, in bytes
        move.b  (a0)+,(a1)+             ; the unit
        neg.b   d1                      ; minus twice the units of the match
        subq.w  #2,d3
        bne.w   maat_rmatch
        rts                             ; the unit ends the budget: the match in hand
maat_odd:
        not.b   d1                      ; minus twice j
        cmpi.b  #-2*MAAT_REPEATS,d1
        bge.w   maat_repeat
        addi.b  #2*MAAT_REPEATS,d1      ; minus twice the units of the run
        .else
        subq.b  #1,d1
        bne.s   maat_tlmatch
        move.b  (a0)+,d1                ; minus twice the units of the run
        .endif
maat_lit:
        add.w   d1,d3
        ble.s   maat_lcut               ; the run reaches the end of the budget
        jmp     maat_lend(pc,d1.w)
maat_lladder:
        .rept   MAAT_RUNG
        MAAT_LITERAL
        .endr
maat_lend:
        MAAT_BRANCH ra,maat_token
maat_tzero:
        bra.w   maat_zero
        .if MAAT_UNIT<>1
maat_tlmatch:
        bra.w   maat_lmatch
        .endif
maat_lcut:
        sub.w   d3,d1                   ; minus the budget
        moveq   #1,d2
        jmp     maat_lcend(pc,d1.w)
maat_lcladder:
        .rept   MAAT_RUNG
        MAAT_LITERAL
        .endr
maat_lcend:
        move.b  d3,d1                   ; minus twice the units left, $FF00 for none
        moveq   #0,d3
        rts

; No carry: the offset byte is 0, the long form, or at k = 2 or 4 1, a
; repeat, or the source is behind the ring's first byte, in its last bytes.
maat_fwrap:
        moveq   #-1,d2
        move.b  -1(a0),d2               ; minus the offset, in bytes
        beq.s   maat_far
        .if MAAT_UNIT<>1
        cmpi.b  #1,d2
        beq.w   maat_repeat
        .endif
; d4 is minus twice the units to the ring's end. Where the token ends
; before the ring's last byte, it is a source in the ring; where the budget
; ends first, a cut; otherwise the units up to the ring's last byte, and
; the rest of the token from its first.
maat_mwrap:
        moveq   #-1,d4
        move.b  d5,d4
        MAAT_HALVE d4
        .if MAAT_ALIGNED<>256
        lea     MAAT_ALIGNED-256(a3),a3 ; the source in the ring
        .endif
        cmp.w   d4,d1
        bge.w   maat_rsrc               ; the token ends first
        move.w  d4,d5
        add.w   d3,d5
        ble.s   maat_wcut               ; the budget ends first
        sub.w   d4,d1
        move.w  d5,d3
        jmp     maat_wend(pc,d4.w)
maat_wladder:
        .rept   MAAT_RUNG
        MAAT_COPY
        .endr
maat_wend:
        bra.w   maat_rmatch
maat_wcut:
        add.w   d1,d3
        bra.w   maat_mcut

; A word follows: negative, minus the offset of a match in bytes; positive,
; how far before the end of this token a copy of the stream begins.
maat_far:
        MAAT_WORD
        move.w  d3,d4
        move.w  d5,d2
        bmi.w   maat_segment            ; a match
        movea.l a0,a2                   ; a copy
        suba.w  d2,a2
        clr.w   d2
        bra.w   maat_segment

; The segment loop, for a copy and for a match in the long form. d4 is the
; budget on entry; a segment is minus twice the units of the budget or of
; the token, the fewer, up to the ring's last byte for a source behind its
; first.
maat_segment:
        neg.w   d4
        cmp.w   d1,d4
        bge.s   maat_fits
        move.w  d1,d4
maat_fits:
        tst.w   d2
        beq.s   maat_stream
        move.l  a1,d5
        add.b   d2,d5
        movea.l d5,a3
        bcs.s   maat_copy               ; the source is in the ring
        ori.w   #$FF00,d5               ; minus the bytes to the ring's end
        MAAT_HALVE d5
        .if MAAT_ALIGNED<>256
        lea     MAAT_ALIGNED-256(a3),a3
        .endif
        cmp.w   d5,d4
        bge.s   maat_copy
        move.w  d5,d4                   ; the segment stops at the end
        bra.s   maat_copy
maat_stream:
        movea.l a2,a3
        .if MAAT_UNIT=1
        move.w  d4,d5
        asr.w   #1,d5
        suba.w  d5,a2
        .else
        suba.w  d4,a2
        .endif
        .if MAAT_UNIT=4
        suba.w  d4,a2
        .endif
maat_copy:
        sub.w   d4,d1
        add.w   d4,d3
        jmp     maat_copied(pc,d4.w)
maat_ladder:
        .rept   MAAT_RUNG
        MAAT_COPY
        .endr
maat_copied:
        move.w  d3,d4
        beq.s   maat_return
        tst.w   d1
        bne.s   maat_segment
        moveq   #-1,d1
        bra.w   maat_token
maat_return:
        ori.w   #$FF00,d1               ; $FF00 for none
        rts

; A control byte of zero: a call, the loop token or the end code, as in
; MAAT_wrap.S.
maat_zero:
        moveq   #0,d1
        move.b  (a0)+,d1
        MAAT_WORD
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
        moveq   #-1,d1
        bra.w   maat_read
maat_outside:
        moveq   #-1,d2
maat_push:
        move.w  d2,-(a5)
        suba.w  d5,a0
        sub.w   d1,d5
        move.w  d5,-(a5)
        lea     (a0,d1.w),a4
        moveq   #-1,d1
        bra.w   maat_read
maat_tail:
        subq.l  #4,a0
        tst.w   d5
        bne.s   maat_loop
        rts                             ; the end code
maat_loop:
        move.w  d3,d4
        move.w  d5,d2
        move.w  #$8000,d1               ; 16,384 units, then the token again
        bra.w   maat_segment

; A literal run in hand, d2 1, or a repeat, d2 2.
maat_rlit:
        subq.w  #1,d2
        beq.w   maat_lit
; A repeat: the unit before a1, -d1/2 units of it.
maat_repeat:
        move.l  a1,d5
        subq.b  #MAAT_UNIT,d5           ; the unit before a1, modulo 256
        movea.l d5,a3
        .if MAAT_ALIGNED<>256
        bcc.s   maat_runit
        lea     MAAT_ALIGNED-256(a3),a3
maat_runit:
        .endif
        .if MAAT_UNIT=4
        move.l  (a3),d4
        .endif
        .if MAAT_UNIT=2
        move.w  (a3),d4
        .endif
        .if MAAT_UNIT=1
        move.b  (a3),d4
        .endif
        add.w   d1,d3
        ble.s   maat_rcut               ; the repeat reaches the end of the budget
        jmp     maat_rend(pc,d1.w)
maat_rladder:
        .rept   MAAT_RUNG
        MAAT_FILL
        .endr
maat_rend:
        bra.w   maat_token
maat_rcut:
        sub.w   d3,d1                   ; minus the budget
        moveq   #2,d2
        jmp     maat_rcend(pc,d1.w)
maat_rcladder:
        .rept   MAAT_RUNG
        MAAT_FILL
        .endr
maat_rcend:
        move.b  d3,d1                   ; minus twice the units left, $FF00 for none
        moveq   #0,d3
        rts

; A literal match, its control byte 2n less 1 in d1: the offset byte, the
; unit, then a match of n units at that offset. At k = 1 it is inside
; maat_other.
        .if MAAT_UNIT<>1
maat_lmatch:
        moveq   #-1,d2
        move.b  (a0)+,d2                ; minus the offset, in bytes
        MAAT_LITERAL                    ; the unit
        addq.b  #1,d1
        neg.b   d1                      ; minus twice the units of the match
        subq.w  #2,d3
        bne.w   maat_rmatch
        rts                             ; the unit ends the budget: the match in hand
        .endif

; MAAT_init: a0 = the stream, a1 = the ring's first byte, and a5 = the
; address just past the stack of open calls.
MAAT_init:
        moveq   #0,d2
        move.w  #$FF00,d1               ; none in hand
        suba.l  a4,a4                   ; outside a call
        movea.l a0,a2
        rts
