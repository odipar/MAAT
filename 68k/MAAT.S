; -----------------------------------------------------------------------------
; MAAT.S - the MAAT decoder for the 68000: one buffer, in one call or resumed
;
; By Robbert van Dalen. Written by Claude (Anthropic's Claude Code) under
; Robbert's direction. Use it freely, including commercially, as long as your
; documentation says you used MAAT (see LICENSE).
;
; MAAT is an LZ of whole-byte tokens at a unit size of 1, 2 or 4 bytes:
; literal runs, matches, repeats, copies of the stream and calls of spans of
; it. Lengths and offsets count units. doc/SPEC.md is the format. Set the
; unit size before including, and MAAT_DEPTH, the most frames open at once,
; for a file whose spans contain calls; MAAT_UNIT is 2 and MAAT_DEPTH 1
; where they are not set:
;
;       MAAT_UNIT   equ     4
;       MAAT_DEPTH  equ     6
;               include "MAAT.S"
;
; -----------------------------------------------------------------------------
; THE FILE. Twenty bytes of header, then the stream:
;
;    0  4  signature: 'M', 'A', format version, MAAT_UNIT
;    4  4  O, the output in bytes
;    8  4  the rewind point in bytes, or $FFFFFFFF without a rewind
;   12  2  M, the reach in units
;   14  2  P, the period in units the cap is kept on, or 0
;   16  2  the cap, or 0
;   18  2  D, the most frames open at once, at versions 2 and 3; zero at 1
;   20 ..  the stream
;
; The first long is the signature: a build of MAAT_DEPTH 1 reads files of
; one, and a build above 1 files of three. The stream begins where the
; header ends:
;
;       lea     asset(pc),a3
;       move.l  (a3),d0                 ; magic, version and k in one long
;       cmp.l   #MAAT_SIGNATURE,d0
;       .if MAAT_DEPTH>1
;       beq.s   open
;       cmp.l   #$4D410100+MAAT_UNIT,d0 ; version 1
;       beq.s   open
;       cmp.l   #$4D410200+MAAT_UNIT,d0 ; version 2
;       .endif
;       bne.s   wrong_asset
; open: lea     20(a3),a0               ; the stream
;
; -----------------------------------------------------------------------------
; THE STATE. Seven registers, seeded by MAAT_init and kept between calls:
;
;   a0.l  the next byte of the stream   a1.l  the write pointer
;   a2.l  the stream source of literals and copies
;   a4.l  where the span of the innermost frame ends; outside a call
;         0, or at a MAAT_DEPTH above 1 an address below a0
;   a5.l  at MAAT_DEPTH 1, where the stream goes on behind the call; above
;         1, the top of the stack of frames
;   d1.w  units left of the token in hand, 0 before the first and when done
;   d2.w  the source: -offset bytes back from a1 where negative, a2 where
;         zero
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
; A call reads the next token as soon as the one in hand ends, so d1.w = 0
; after a call means done. A stream with a loop token is never done: drive
; it through MAAT_resume with budgets, and stop when there is enough;
; MAAT_decompress would never return.
;
; A loop longer than the reach is replayed by the caller: when the output
; reaches the rewind point, save the registers but a1; when it reaches O,
; restore them and carry on, every pass. The packer parsed the loop apart
; from the units before it, so every match in it begins at or after the
; rewind point and every pass reads the same history. Arrange the budgets
; so a call ends on both points. At a MAAT_DEPTH above 1, the read of the
; next token at the rewind point may open calls: save the bytes from a5 up
; to the a5 of MAAT_init there too, and restore them with the registers.
;
; Calling convention:
;
;   in and out   a0 a1 a2 a4 a5      the state; keep it between calls
;                d1.w d2.w
;   init in      a0.l the stream, a1.l the output; at a MAAT_DEPTH above
;                1, a5.l the address just past MAAT_DEPTH*4 bytes the
;                caller reserves, which MAAT_init leaves as it is
;   resume in    d3.w                this call's budget in units, 1 to 65535
;   out          d1.w                zero when the stream is done
;   clobbered    d3.l d4.l d5.l a3.l, and the upper words of d1 and d2
;   untouched    d0 d6 d7 a6         and the stack beyond the return address
;
; ASSUMPTIONS, unchecked:
;
;   1. at MAAT_UNIT 2 or 4 the stream and the output start on even
;      addresses: a token and a copy's source are on even bytes of the
;      stream, and a wide move faults on an odd address
;   2. the stream is one the packer wrote: doc/SPEC.md 5 lists the rules,
;      and the reference decoder checks every one
;   3. D of the file, or 1 at version 1, is at most MAAT_DEPTH, and above
;      a MAAT_DEPTH of 1 the a5 of MAAT_init is even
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

; Jump table: bra.w keeps 4-byte slots.
                bra.w   MAAT_init
                bra.w   MAAT_decompress
                bra.w   MAAT_resume

; MAAT_decompress: the whole stream, a budget of 65535 units at a time.
MAAT_decompress:
        moveq   #-1,d3
        bsr.s   MAAT_resume
        tst.w   d1
        bne.s   MAAT_decompress
        rts

MAAT_resume:
        move.w  d3,d4                   ; the budget seeds the segment
        tst.w   d1
        beq.s   maat_token              ; the first call, or done
; One segment: the units left of the budget or of the token, the fewer.
maat_segment:
        cmp.w   d1,d4
        bls.s   maat_fits
        move.w  d1,d4
maat_fits:
        tst.w   d2
        beq.s   maat_stream
; A match: the source is -d2 bytes before a1.
        lea     (a1,d2.w),a3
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
        bcc.w   maat_long               ; 17 or more: the counted ladder
        add.w   d4,d4
        neg.w   d4
        jmp     maat_copied(pc,d4.w)
; Sixteen unit moves: entry at maat_copied-2k copies k units.
        .rept   16
        MAAT_MOVE
        .endr
maat_copied:
        move.w  d3,d4                   ; the budget left
        tst.w   d1
        bne.s   maat_more
; The next token, read as soon as the one in hand ends, with the budget in
; d4, which may be 0. Where the span of the innermost frame has ended,
; the call closes and the stream goes on behind it.
maat_token:
        cmpa.l  a4,a0
        beq.s   maat_back
maat_read:
        moveq   #0,d1
        move.b  (a0)+,d1                ; the control byte
        bmi.s   maat_run
        beq.s   maat_zero
        moveq   #-1,d5
        move.b  (a0)+,d5                ; minus the offset, in one byte
        beq.s   maat_far
        .if MAAT_UNIT>1
        add.w   d5,d5                   ; which counts units: to bytes
        .endif
        .if MAAT_UNIT=4
        add.w   d5,d5
        .endif
        move.w  d5,d2
        bra.w   maat_segment
maat_more:
        tst.w   d4
        bne.w   maat_segment            ; budget left
maat_return:
        rts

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
        .if MAAT_UNIT=1
        tst.w   d5
        .endif
        bpl.s   maat_from
        move.w  d5,d2
        bra.w   maat_segment
maat_from:
        movea.l a0,a2
        suba.w  d5,a2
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
        bra.w   maat_read
        .else
        movea.l a0,a5                   ; the stream goes on here
        suba.w  d5,a0                   ; the span begins that far back
        lea     (a0,d1.w),a4            ; and ends d1 bytes on
        bra.s   maat_read
        .endif
maat_tail:
        subq.l  #4,a0
        tst.w   d5
        beq.s   maat_return             ; the end code
        move.w  d5,d2                   ; the loop: a match 65535 units long,
        moveq   #-1,d1                  ; and the token again after it
        bra.w   maat_segment

; The counted ladder, for 17 units or more.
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
        bra.w   maat_copied

; MAAT_init: a0 = the stream, a1 = the output, and above a MAAT_DEPTH of
; 1, a5 = the address just past the stack of frames.
MAAT_init:
        moveq   #0,d1                   ; no token in hand
        moveq   #0,d2
        suba.l  a4,a4                   ; outside a call
        movea.l a0,a2
        .if MAAT_DEPTH=1
        movea.l a0,a5
        .endif
        rts
