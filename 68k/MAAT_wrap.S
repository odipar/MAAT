; -----------------------------------------------------------------------------
; MAAT_wrap.S - the MAAT ring decoder for a caller that counts its calls
;
; By Robbert van Dalen. Written by Claude (Anthropic's Claude Code) under
; Robbert's direction. Use it freely, including commercially, as long as your
; documentation says you used MAAT (see LICENSE).
;
; MAAT_wrap decodes through a ring of N bytes in calls of C units: the caller
; resets a1 to the ring's first byte after every F = N/(C*UNIT) calls. A call
; reads a token only where its budget is left and the token in hand has
; ended, so a refill of a period reads the tokens that begin in it and the
; calls among them: a stream packed with a cap reads at most the cap a
; period. Set the unit size before including:
;
;       MAAT_UNIT   equ     2
;       MAAT_DEPTH  equ     6
;               include "MAAT_wrap.S"
;
; MAAT_UNIT is 2 where it is not set. MAAT_DEPTH is the most frames open at
; once, for a file whose spans contain calls, and 1 where it is not set.
;
; THE END IS THE CALLER'S. For an output of O units the caller makes
; T = ceil(O/C) calls. A call past the end code returns with the units of
; its budget it did not write in d3.w, and so does every call after it. A
; stream with a loop token is never done: call for as long as the caller
; needs output.
;
; The file is doc/SPEC.md's, and opening one is shown in MAAT.S. So is the
; rewind: a loop longer than the reach is replayed by saving the state
; registers but a1 at the rewind point and restoring them at O, every pass,
; outside this decoder. At a MAAT_DEPTH above 1 no call is open at the
; rewind point, so the registers are the whole state there.
;
; THE STATE, seeded by MAAT_init and kept between calls:
;
;   a0.l  the next byte of the stream   a1.l  the write pointer
;   a2.l  the stream source of literals and copies
;   a4.l  where the span of the innermost frame ends; outside a call
;         0, or at a MAAT_DEPTH above 1 an address below a0
;   a5.l  at MAAT_DEPTH 1, where the stream goes on behind the call; above
;         1, the top of the stack of frames
;   d0.l  N : -ring_start.low
;   d1.w  units left of the token in hand
;   d2.w  the source, -offset bytes back from a1 where negative, a2 where
;         zero
;
;   init in      a0.l the stream, a1.l the ring's first byte, d3.w N; at a
;                MAAT_DEPTH above 1, a5.l the address just past
;                MAAT_DEPTH*4 bytes the caller reserves, which MAAT_init
;                leaves as it is
;   resume in    d3.w this call's budget in units
;   out          d3.w the units of the budget not written: 0 but at the end
;   clobbered    d3.w d4.l d5.l a3.l, and the upper words of d1 and d2
;   untouched    d6 d7 a6
;
; At a MAAT_DEPTH above 1 the frames are a stack in memory that grows down
; from the a5 of MAAT_init, two words a frame. A call token pushes how far
; past the position behind it the span of the call around it ends, 1 to
; 251 bytes, or -1 outside a call; then how far that position is past the
; end of the span it calls, 4 to 32766 bytes. Where the span of the call
; around it ends at that position, the token is the last of that span: in
; place of a push it adds how far that position is past the end of the
; span it calls to the word on top, and the call around it goes on in the
; same frame (doc/SPEC.md 3.5). Either way it points a0 at the span it
; calls and sets a4 to the span's end. At the read of a token, where a0
; equals a4, the decoder adds the first word it pops to a0, sets a4 to a0
; plus the second, and compares again. Outside a call a4 is then one byte
; below the position behind the outermost call, which a0 has passed. The
; caller reserves MAAT_DEPTH*4 bytes below that a5 and keeps them between
; calls.
;
; ASSUMPTIONS, unchecked:
;
;   1. N is a multiple of MAAT_UNIT and at least M*MAAT_UNIT, the reach in
;      the header, and the ring starts on a unit boundary
;   2. N mod (C * MAAT_UNIT) = 0, so F = N/(C*UNIT) calls fill the ring
;      exactly and a call does not write across the ring's last byte
;   3. at MAAT_UNIT 2 or 4 the stream starts on an even address: a token
;      and a copy's source are on even bytes of it, and a wide move faults
;      on an odd address
;   4. the stream is one the packer wrote: doc/SPEC.md 5 lists the rules,
;      and the reference decoder checks every one
;   5. D of the file, or 1 at version 1, is at most MAAT_DEPTH, and above
;      a MAAT_DEPTH of 1 the a5 of MAAT_init is even
;   6. at a MAAT_DEPTH above 1 no call is open at the rewind point, as
;      doc/SPEC.md 7 defines for version 3: a file of version 1 that
;      rewinds with a call open there needs a build of MAAT_DEPTH 1
;
; A budget of 0 may read the next token, with the calls in front of it, and
; leaves a1 where it is.
; -----------------------------------------------------------------------------

        .if ^^defined MAAT_UNIT
        .else
MAAT_UNIT       equ     2
        .endif
        .if ^^defined MAAT_DEPTH
        .else
MAAT_DEPTH      equ     1
        .endif

; 'MA', the format version and this build's unit size in one long: in a
; build of MAAT_DEPTH 1 one cmp.l against a file's first long checks all
; three. A build of a MAAT_DEPTH above 1 is of version 3 and reads versions
; 1 and 2 too, whose signatures are $4D410100+MAAT_UNIT and
; $4D410200+MAAT_UNIT.
        .if MAAT_DEPTH>1
MAAT_SIGNATURE  equ     $4D410300+MAAT_UNIT
        .else
MAAT_SIGNATURE  equ     $4D410100+MAAT_UNIT
        .endif

; One unit copied at this build's size.
        .macro MAAT_MOVE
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

; The word of a token, hh then ll, into d5.w. At a unit of 2 or 4 it is on
; an even byte; at 1 the high byte goes through the stack.
        .macro MAAT_WORD
        .if MAAT_UNIT=1
        move.b  (a0)+,-(sp)
        move.w  (sp)+,d5
        move.b  (a0)+,d5
        .else
        move.w  (a0)+,d5
        .endif
        .endm

; Jump table: slot 0 branches to MAAT_init, and slot 1 is MAAT_resume
; itself.
                bra.w   MAAT_init
MAAT_resume:
        move.w  d3,d4                   ; the budget seeds the segment
        tst.w   d1
        beq.s   maat_token              ; the token in hand has ended
; One segment: the units left of the budget or of the token, the fewer.
maat_segment:
        cmp.w   d1,d4
        bls.s   maat_fits
        move.w  d1,d4
maat_fits:
        tst.w   d2
        beq.s   maat_stream
; A match: the source is -d2 bytes before a1, back in the ring where that
; is before the ring's first byte.
        movea.l a1,a3
        adda.w  d2,a3
        move.w  d0,d5
        add.w   a1,d5                   ; the position of a1 in the ring
        add.w   d2,d5                   ; a carry: the source is in the ring
        bcs.s   maat_copy
        neg.w   d5                      ; bytes from the source to the end
        .if MAAT_UNIT=2
        lsr.w   #1,d5                   ; in units, as the segment is
        .endif
        .if MAAT_UNIT=4
        lsr.w   #2,d5
        .endif
        cmp.w   d4,d5
        bcc.s   maat_wrapped
        move.w  d5,d4                   ; the segment stops at the end
maat_wrapped:
        move.l  d0,d5
        clr.w   d5
        swap    d5                      ; N, zero-extended
        adda.l  d5,a3
        bra.s   maat_copy
; Literals or a copy: the source is the stream at a2, which moves on.
maat_stream:
        movea.l a2,a3
        .if MAAT_UNIT=1
        adda.w  d4,a2
        .endif
        .if MAAT_UNIT=2
        adda.w  d4,a2
        adda.w  d4,a2
        .endif
        .if MAAT_UNIT=4
        move.w  d4,d5
        add.w   d5,d5
        add.w   d5,d5
        adda.w  d5,a2
        .endif
maat_copy:
        sub.w   d4,d1                   ; the units from the token
        sub.w   d4,d3                   ; and from the budget
        cmp.w   #17,d4
        bcc.s   maat_long               ; 17 or more: the counted ladder
        add.w   d4,d4
        neg.w   d4
        jmp     maat_copied(pc,d4.w)
; Sixteen unit moves: entry at maat_copied-2k copies k units.
        .rept   16
        MAAT_MOVE
        .endr
maat_copied:
        move.w  d3,d4                   ; the budget left
        beq.s   maat_return
        tst.w   d1
        bne.s   maat_segment            ; the token goes on past the end
; The next token, with the budget in d4. Where the span of the innermost
; open call has ended, the call closes and the stream goes on behind it.
maat_token:
        cmpa.l  a4,a0
        beq.s   maat_back
maat_read:
        moveq   #0,d1
        move.b  (a0)+,d1                ; the control byte
        bmi.s   maat_run
        beq.s   maat_zero
        moveq   #-1,d2
        move.b  (a0)+,d2                ; minus the offset, in one byte
        beq.s   maat_far
        .if MAAT_UNIT>1
        add.w   d2,d2                   ; which counts units: to bytes
        .endif
        .if MAAT_UNIT=4
        add.w   d2,d2
        .endif
        bra.w   maat_segment
maat_return:
        rts

; The counted ladder, for 17 units or more, within a short branch of
; maat_copy.
maat_long:
        moveq   #15,d5
        and.w   d4,d5
        sub.w   d5,d4                   ; 16 times the passes
        add.w   d5,d5
        neg.w   d5
        jmp     maat_ladder_end(pc,d5.w)
maat_ladder:
        .rept   16
        MAAT_MOVE
        .endr
maat_ladder_end:
        sub.w   #16,d4
        bcc.s   maat_ladder
        bra.s   maat_copied

maat_back:
        .if MAAT_DEPTH>1
        adda.w  (a5)+,a0                ; the stream goes on behind the call,
        movea.l a0,a4                   ; and the span of the call around it
        adda.w  (a5)+,a4                ; ends that far on, which may be here
        bra.s   maat_token              ; too: below a0 outside a call
        .else
        movea.l a5,a0
        suba.l  a4,a4
        bra.s   maat_read
        .endif

; A word follows: negative, minus the offset of a match in bytes; positive,
; how far before the end of this token a copy of the stream begins.
maat_far:
        MAAT_WORD
        move.w  d5,d2
        bmi.w   maat_segment            ; a match
        movea.l a0,a2                   ; a copy
        suba.w  d2,a2
        clr.w   d2
        bra.w   maat_segment

maat_run:
        .if MAAT_UNIT=1
        sub.b   #$C0,d1
        bcc.s   maat_repeat
        add.b   #$41,d1                 ; n + 1 literals
        clr.w   d2
        movea.l a0,a2                   ; which are the source,
        adda.w  d1,a0                   ; and the stream goes on behind them
        bra.w   maat_segment
maat_repeat:
        addq.w  #1,d1                   ; n + 1 times the byte before a1
        move.w  #-1,d2
        bra.w   maat_segment
        .else
        move.b  (a0)+,d1                ; n literal units
        clr.w   d2
        movea.l a0,a2                   ; which are the source,
        move.w  d1,d5
        add.w   d5,d5
        .if MAAT_UNIT=4
        add.w   d5,d5
        .endif
        adda.w  d5,a0                   ; and the stream goes on behind them
        bra.w   maat_segment
        .endif

; A control byte of zero: the span of a call, then its word. A span of
; zero is the loop token or, with a word of zero, the end code; either is
; read again by the call after, so the stream steps back over it.
maat_zero:
        move.b  (a0)+,d1
        MAAT_WORD
        tst.w   d1
        beq.s   maat_tail
        .if MAAT_DEPTH>1
        move.l  a4,d2                   ; d2 is free until the next token
        sub.l   a0,d2                   ; the span of the call around it ends
        bmi.s   maat_outside
        bne.s   maat_push               ; 1 to 251 bytes on, or here: the
        suba.w  d5,a0                   ; call goes on in the frame of the
        sub.w   d1,d5                   ; call around it, whose stream goes
        add.w   d5,(a5)                 ; on that much further past the end
        lea     (a0,d1.w),a4            ; of this span, d1 bytes on
        bra.w   maat_read
maat_outside:
        moveq   #-1,d2                  ; or no call is open: -1
maat_push:
        move.w  d2,-(a5)
        suba.w  d5,a0                   ; the span begins that far back
        sub.w   d1,d5                   ; and the stream goes on 4 to 32766
        move.w  d5,-(a5)                ; bytes past its end,
        lea     (a0,d1.w),a4            ; which is d1 bytes on
        .else
        movea.l a0,a5                   ; the stream goes on here
        suba.w  d5,a0                   ; the span begins that far back
        lea     (a0,d1.w),a4            ; and ends d1 bytes on
        .endif
        bra.w   maat_read
maat_tail:
        subq.l  #4,a0
        tst.w   d5
        bne.s   maat_loop
        rts                             ; the end code
maat_loop:
        move.w  d5,d2                   ; the loop: a match 65535 units long,
        moveq   #-1,d1                  ; and the token again after it
        bra.w   maat_segment

; MAAT_init: a0 = the stream, a1 = the ring's first byte, d3.w = N, and
; above a MAAT_DEPTH of 1, a5 = the address just past the stack of open
; calls.
MAAT_init:
        move.w  d3,d0
        swap    d0
        clr.w   d0                      ; N above
        sub.w   a1,d0                   ; -ring_start.low, exact modulo 65536
        moveq   #0,d2
        moveq   #0,d1                   ; no token in hand
        suba.l  a4,a4                   ; outside a call
        movea.l a0,a2
        .if MAAT_DEPTH=1
        movea.l a0,a5
        .endif
        rts
