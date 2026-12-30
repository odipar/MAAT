; -----------------------------------------------------------------------------
; MAAT_rows.S - the reader of version 5: the rows of a table whose columns
; are packed streams, a refill of one column a row
;
; By Robbert van Dalen. Written by Claude (Anthropic's Claude Code) under
; Robbert's direction. Use it freely, including commercially, as long as your
; documentation says you used MAAT (see LICENSE).
;
; It reads files of version 5 (doc/SPEC.md 9), packed for a refill of
; MAAT_REFILL bytes, a row being MAAT_WIDTH bytes of each column:
;
;       MAAT_UNIT       equ     1       ; k, 1 or 2
;       MAAT_REFILL     equ     16      ; the bytes of a refill, 16 or 32
;       MAAT_WIDTH      equ     1       ; the bytes of a value, 1, 2 or 4
;       MAAT_STRIDE     equ     256     ; from one ring to the next, or 128
;       MAAT_ADDED      equ     1       ; 0 leaves the added match out
;               include "MAAT_rows.S"
;
; A symbol that is not set is the default: the five above. A build without
; the added match is up to 528 bytes shorter, and reads the files that lack
; that token: those of the packer's -noadded, and any other for which its
; RowFile.Added reports false. The ring length
; N and the number of columns are fields of the file. One build reads files
; of any number of columns, and of any N up to MAAT_STRIDE that is a multiple
; of MAAT_REFILL, from twice that on. The code is PC relative and is not
; written, so it may be in ROM.
;
; THE CALLS, a6 the state at each. d6, d7 and a6 survive, and d0-d5 and
; a0-a5 do not:
;
;   MAAT_rows_init  a1 the file, on an even address: starts every column and
;                   fills the first refill of every ring
;   MAAT_rows_next  steps to the next row, row 0 at the first call: a1 is
;                   the address of the value of column 0, and the value of
;                   column j is MAAT_STRIDE times j bytes behind it. The long
;                   at 8(a6) is that address up to the next call
;   MAAT_rows_seek  d0.l a row: starts again, and steps up to that row
;
; A value is in its ring until the next call. No call checks the file.
;
; THE STATE is on an even address, of C the columns, D the depth of the file
; and P = MAAT_REFILL / MAAT_WIDTH the rows of a refill. Its parts are 16
; bytes of fields, the rings, each on a boundary of 256, a block of 30 + 8D
; bytes for each column, and I bytes for the turns behind the last column,
; 4(P - C + 1) where C is below P and 8 otherwise. Where C is above P, C - P
; of the blocks have 4 bytes more.
;
; The I bytes are before the first ring where they fit, and behind the last
; ring otherwise. A block is in the first space that has room for it behind
; the block before: before the first ring, in the 256 - N bytes behind each
; ring, or behind the last one. The state is at most
;
;       16 + 256(C - 1) + N + max(254, I + S + b - 2) bytes
;
; with b the bytes of the largest block, and S those of one block where b is
; at most 256 - N, and of all blocks otherwise.
;
; TWO RINGS A PAGE. At a MAAT_STRIDE of 128 the rings are of at most 128
; bytes, every second one in the second half of a page. The first 30 bytes of
; a block, or 34, are behind the ring of its column where there is room, and
; so are its frames, 8D bytes. The I bytes and the parts without room there
; are before the first ring, up to the first part that does not fit, and
; behind the last ring from that part on. With O the bytes of these parts and
; m those of the largest one, the state is at most
;
;       16 + 128C + max(254, O + m - 2) bytes
;
; THE TURNS. A period is P rows, and each row has the turn of the next
; column: the refill of its ring for the next period. Where C is below P the
; turns behind the last column are idle, the last of them in the first row
; of the next period, and where it is above P some rows have more than one
; turn. The first long of the block of a column is the address of the path
; of its token in hand, so a turn is one jump: a refill inside one token is
; a path without a loop or a test of the kind of the token. The second long
; is the link, the address of the entry of the next turn. Where C is above
; P, C - P of the blocks begin with the address of a path that runs a second
; turn in the row, before these two.
;
; THE TOKENS, n and o in units of k bytes, are those of doc/SPEC.md 9.3:
;
;   match         256-2n, 256-ko          n from o units back, n 1 to 63
;   skip          256-2n, 0               n from N bytes back, which the
;                                         ring has already
;   long form     $80, the offset byte, then minus twice n in a word
;   literal match 2n, the offset byte or 0, one unit: the unit, then n more
;   literal run   k = 1: 2n+95, the units, n 1 to 16
;                 k = 2: 2n-1, 0, the units, n 1 to 64
;   repeat        k = 1: 2n-1, n 1 to 16
;   added match   k = 1: 2n+29, 256-o, c: n from o units back, ko below N,
;                 with the signed byte c added to each, n 2 to 33
;                 k = 2: 2n-1, 256-2o, w: the same with the word w, n 1 to 64
;   call          0, m, w: the m bytes from w bytes before the token's end
;   go to         0, 0, then the bytes back in a long, or 0 at the end
;
; The control byte of a match is minus twice its units, the distance of the
; jump into a ladder of moves of 2 bytes each. The offset byte is added to
; the low byte of the write address: a carry marks a source in the ring, and
; without one the source is behind the ring's first byte, N bytes further on.
; In the second half of a page an overflow marks such a source.
;
; The cycles beside the code are a 68000's with no wait state. The totals
; are those of a MAAT_STRIDE of 256. At 128 the test of a source costs up to
; 8 cycles more, and the place in the ring of a source behind its first byte
; 8 more for a match in hand. The packer weighs the sum of each path
; (go/maat/rowcost.go), and test_maat_rows.py compares its count with the
; cycles of every table without a loop that it plays to its last row.
; -----------------------------------------------------------------------------

        .if ^^defined MAAT_UNIT
        .else
MAAT_UNIT       equ     1
        .endif
        .if ^^defined MAAT_REFILL
        .else
MAAT_REFILL     equ     16
        .endif
        .if ^^defined MAAT_WIDTH
        .else
MAAT_WIDTH      equ     1
        .endif
        .if ^^defined MAAT_STRIDE
        .else
MAAT_STRIDE     equ     256
        .endif

        .if ^^defined MAAT_ADDED
        .else
MAAT_ADDED      equ     1
        .endif

        .if MAAT_UNIT<>1
        .if MAAT_UNIT<>2
        .error "MAAT_UNIT is 1 or 2"
        .endif
        .endif
        .if MAAT_REFILL<>16
        .if MAAT_REFILL<>32
        .error "MAAT_REFILL is 16 or 32"
        .endif
        .endif
        .if MAAT_WIDTH<>1
        .if MAAT_WIDTH<>2
        .if MAAT_WIDTH<>4
        .error "MAAT_WIDTH is 1, 2 or 4"
        .endif
        .endif
        .endif

        .if MAAT_STRIDE<>256
        .if MAAT_STRIDE<>128
        .error "MAAT_STRIDE is 128 or 256"
        .endif
        .endif

MAAT_ROWS_SIGNATURE equ $4D410500+MAAT_UNIT

MAAT_BUDGET     equ     2*MAAT_REFILL/MAAT_UNIT ; twice the units of a refill
MAAT_MOVES      equ     MAAT_REFILL/MAAT_UNIT   ; the moves of a ladder
MAAT_PERIOD     equ     MAAT_REFILL/MAAT_WIDTH  ; the rows of a refill
MAAT_REPEATS    equ     16              ; k = 1: the most units of a repeat

; The fields of the header of a file.
MAAT_H_RING     equ     12              ; a word: N
MAAT_H_COLUMNS  equ     16              ; a word: C
MAAT_H_DEPTH    equ     18              ; a word: D
MAAT_H_STARTS   equ     20              ; a long a column: where it begins

; The state, at a6.
MAAT_TURN       equ     0               ; a long: the entry of the next turn
MAAT_FILE       equ     4               ; a long: the file
MAAT_ROW        equ     8               ; a long: the row in the first ring
MAAT_N          equ     12              ; a word: N
MAAT_PHASE      equ     14              ; a byte: where a refill writes
MAAT_LAST       equ     15              ; a byte: N less a refill
MAAT_FREE       equ     16              ; the blocks and the rings

; The block of a column, the entry of its turn: these fields, and behind
; them its frames.
MAAT_C_PATH     equ     0               ; the address of the path of the token
                                        ; in hand
MAAT_C_NEXT     equ     4               ; the entry of the turn behind this one
MAAT_C_LEFT     equ     8               ; minus twice its units left
MAAT_C_OFFSET   equ     10              ; the offset byte, in the low byte
MAAT_C_RING     equ     12              ; the ring's first byte
MAAT_C_A0       equ     16              ; the stream
MAAT_C_A4       equ     20              ; the end of the span, or 0
MAAT_C_SP       equ     24              ; the frames, a stack of 8 bytes each
MAAT_C_ADD      equ     28              ; the word a match in hand adds
MAAT_C_SIZE     equ     30

; The fields from a3, which is at MAAT_C_LEFT behind MAAT_LINK.
MAAT_F_PATH     equ     MAAT_C_PATH-MAAT_C_LEFT
MAAT_F_OFFSET   equ     MAAT_C_OFFSET-MAAT_C_LEFT+1
MAAT_F_RING     equ     MAAT_C_RING-MAAT_C_LEFT
MAAT_F_A0       equ     MAAT_C_A0-MAAT_C_LEFT
MAAT_F_A4       equ     MAAT_C_A4-MAAT_C_LEFT
MAAT_F_SP       equ     MAAT_C_SP-MAAT_C_LEFT
MAAT_F_ADD      equ     MAAT_C_ADD-MAAT_C_LEFT

        .macro  MAAT_COPIED             ; a unit from a2
        .if MAAT_UNIT=2
        move.w  (a2)+,(a1)+             ; 12
        .else
        move.b  (a2)+,(a1)+             ; 12
        .endif
        .endm
        .macro  MAAT_LITERAL            ; a unit from the stream
        .if MAAT_UNIT=2
        move.w  (a0)+,(a1)+             ; 12
        .else
        move.b  (a0)+,(a1)+             ; 12
        .endif
        .endm
        .macro  MAAT_SUM                ; a unit from a2, with a5 added
        .if MAAT_UNIT=2
        move.w  (a2)+,d0                ; 8
        add.w   a5,d0                   ; 4
        move.w  d0,(a1)+                ; 8
        .else
        move.b  (a2)+,d0                ; 8
        add.w   a5,d0                   ; 4
        move.b  d0,(a1)+                ; 8
        .endif
        .endm

; The first byte of the refill in hand, from the address of the ring in \into.
        .macro  MAAT_AT into
        .if MAAT_STRIDE=256
        move.b  MAAT_PHASE(a6),\into    ; 12
        .else
        or.b    MAAT_PHASE(a6),\into    ; 12    bit 7 is that of the ring
        .endif
        .endm

; The place in its ring of the address \from, as a word in \into.
        .macro  MAAT_PLACE from,into
        .if MAAT_STRIDE=256
        moveq   #0,\into                ; 4
        move.b  \from,\into             ; 4
        .else
        moveq   #127,\into              ; 4
        and.b   \from,\into             ; 4
        .endif
        .endm

; Behind the addition of an offset byte to the low byte of a write address: to
; \to where the source is behind the ring's first byte, or for a skip. In the
; second half of a page both bytes are negative, and their sum overflows for
; such a source.
        .macro  MAAT_BEHIND to
        bcc.s   \to                     ; 8, 10
        .if MAAT_STRIDE=128
        bvs.s   \to                     ; 8, 10
        .endif
        .endm

; The word of a token at any address into \into, whose high word is kept.
        .macro  MAAT_WORD into
        .if MAAT_UNIT=1
        move.b  (a0)+,-(sp)             ; 12
        move.w  (sp)+,\into             ; 8
        move.b  (a0)+,\into             ; 8
        .else
        move.w  (a0)+,\into             ; 8
        .endif
        .endm

; The start of the turn of a column: the next turn is the one of the link.
        .macro  MAAT_LINK               ; 20
        move.l  (a3)+,(a6)              ; 20
        .endm

; The end of a turn: the row steps by one.
        .macro  MAAT_STEP               ; 48
        addq.b  #MAAT_WIDTH,MAAT_ROW+3(a6) ; 16
        movea.l MAAT_ROW(a6),a1         ; 16
        rts                             ; 16
        .endm

; The registers of a refill that reads a token: d3 the budget behind the
; units of the token in hand, d5 where the refill begins, a0 the stream, a4
; the end of the span, d1 with a high byte of $FF.
        .macro  MAAT_LOAD               ; 64
        move.w  (a3),d3                 ; 8
        movem.l MAAT_F_RING(a3),d5/a0/a4 ; 40
        MAAT_AT d5                      ; 12
        moveq   #-1,d1                  ; 4
        .endm

; -----------------------------------------------------------------------------
MAAT_rows_init:
        move.l  a1,MAAT_FILE(a6)
        move.w  MAAT_H_RING(a1),d0
        move.w  d0,MAAT_N(a6)
        subi.w  #MAAT_REFILL,d0
        move.w  d0,MAAT_PHASE(a6)       ; a phase of 0, and MAAT_LAST
        lea     MAAT_FREE(a6),a0        ; the first free byte
        move.l  a0,d4
        addi.l  #255,d4
        clr.b   d4                      ; the first ring
        movea.l d4,a4                   ; the end of the space at a0
        move.l  d4,d0
        move.b  #-MAAT_WIDTH,d0
        move.l  d0,MAAT_ROW(a6)
        moveq   #0,d3
        move.w  MAAT_H_COLUMNS(a1),d3   ; C
        .if MAAT_STRIDE=256
        move.l  d3,d0
        subq.l  #1,d0
        lsl.l   #8,d0
        add.l   d4,d0
        movea.l d0,a5                   ; the last ring
        move.w  MAAT_H_DEPTH(a1),d2
        lsl.w   #3,d2
        addi.w  #MAAT_C_SIZE,d2         ; the bytes of a block
        moveq   #MAAT_PERIOD,d1
        sub.w   d3,d1                   ; the idle turns
        bgt.s   .turns
        moveq   #1,d1                   ; the path of the next period
.turns:
        addq.w  #1,d1                   ; and the link behind it
        lsl.w   #2,d1
        pea     (a0)                    ; the idle turns before the first ring
        adda.w  d1,a0
        cmpa.l  a4,a0
        bls.s   .blocks
        suba.w  d1,a0                   ; where they do not fit there
        clr.l   (sp)
.blocks:
        .else
        move.l  d3,d0
        lsl.l   #7,d0
        add.l   d4,d0
        movea.l d0,a5                   ; behind the last ring
        moveq   #MAAT_C_SIZE,d2         ; the bytes of a block without frames
        moveq   #MAAT_PERIOD,d0
        sub.w   d3,d0                   ; the idle turns
        bgt.s   .turns
        moveq   #1,d0                   ; the path of the next period
.turns:
        addq.w  #1,d0                   ; and the link behind it
        lsl.w   #2,d0
        bsr     maat_outside
        move.l  d0,-(sp)
        .endif
        lea     MAAT_H_STARTS(a1),a2
        lea     MAAT_TURN+MAAT_C_ADD-MAAT_C_NEXT(a6),a3 ; the first link
        moveq   #0,d5                   ; the rows less the turns so far, as
        move.w  d3,d1                   ; a sum of P less C where it is below 0
        .if MAAT_STRIDE=256
        bra.s   .test
        .else
        bra.w   .test
        .endif
.column:
        addi.w  #MAAT_PERIOD,d5
        sub.w   d3,d5
        bge.s   .place
        add.w   d3,d5                   ; the row has a turn more behind this,
        addq.w  #4,d2                   ; and the block begins with maat_more
        .if MAAT_STRIDE=256
        bra.s   .place
.space:
        movea.l a4,a0                   ; the space behind the ring at a4
        adda.w  MAAT_N(a6),a0
        lea     256(a4),a4
        cmpa.l  a5,a4
        bls.s   .place
        movea.w #-1,a4                  ; without an end behind the last ring
.place:
        move.l  a0,d0
        adda.w  d2,a0
        cmpa.l  a4,a0
        bhi.s   .space
        .else
.place:
        moveq   #0,d0                   ; behind the ring where there is room
        move.w  MAAT_N(a6),d0
        add.l   d4,d0
        move.l  d0,-(sp)
        add.w   d2,d0
        sub.w   d4,d0
        cmpi.w  #MAAT_STRIDE,d0
        bls.s   .room
        move.w  d2,d0
        bsr     maat_outside
        move.l  d0,(sp)
.room:
        move.l  (sp)+,d0
        .endif
        move.l  d0,MAAT_C_NEXT-MAAT_C_ADD(a3) ; the link of the block before
        movea.l d0,a3
        btst    #2,d2                   ; 1 in 30 + 8D, and 0 with 4 more
        bne.s   .alone
        subq.w  #4,d2
        pea     maat_more(pc)
        move.l  (sp)+,(a3)+
.alone:
        pea     maat_skip(pc)           ; a skip that has ended
        move.l  (sp)+,(a3)+
        addq.l  #4,a3
        clr.l   (a3)+
        move.l  d4,(a3)+
        .if MAAT_STRIDE=256
        addi.l  #256,d4
        move.l  (a2)+,d0
        add.l   a1,d0
        move.l  d0,(a3)+
        clr.l   (a3)+
        move.l  a0,(a3)+                ; the frames end where the block ends
        .else
        move.w  MAAT_H_DEPTH(a1),d0
        lsl.w   #3,d0                   ; the frames
        pea     MAAT_C_SIZE-MAAT_C_A0(a3,d0.w) ; their end behind the block
        cmp.l   a3,d4
        bhi.s   .far
        move.l  (sp),d0
        sub.l   d4,d0
        cmpi.l  #MAAT_STRIDE,d0         ; where the block is behind the ring
        bls.s   .near                   ; and they end before the next one
.far:
        move.w  MAAT_H_DEPTH(a1),d0
        lsl.w   #3,d0
        bsr     maat_outside
        move.l  a0,(sp)
.near:
        addi.l  #MAAT_STRIDE,d4
        move.l  (a2)+,d0
        add.l   a1,d0
        move.l  d0,(a3)+
        clr.l   (a3)+
        move.l  (sp)+,(a3)+             ; the end of the frames
        .endif
        clr.w   (a3)
.test:
        dbra    d1,.column
        move.l  (sp)+,d0
        .if MAAT_STRIDE=256
        bne.s   .linked
        adda.w  MAAT_N(a6),a5           ; the idle turns behind the last ring
        cmpa.l  a5,a0
        bls.s   .behind
        movea.l a0,a5                   ; and the blocks there
.behind:
        move.l  a5,d0
.linked:
        .endif
        move.l  d0,MAAT_C_NEXT-MAAT_C_ADD(a3)
        movea.l d0,a3
        moveq   #MAAT_PERIOD-1,d1
        sub.w   d3,d1                   ; the idle turns before the last
        bmi.s   .all
        lea     maat_idle(pc),a5
        bra.s   .idle
.write:
        move.l  a5,(a3)+
.idle:
        dbra    d1,.write
        moveq   #MAAT_PERIOD-2,d1       ; the turns up to the last one
        lea     maat_last(pc),a5
        tst.b   MAAT_N+1(a6)
        bne.s   .end
        lea     maat_last256(pc),a5
        bra.s   .end
.all:
        moveq   #MAAT_PERIOD-1,d1
        lea     maat_period(pc),a5
        tst.b   MAAT_N+1(a6)
        bne.s   .end
        lea     maat_period256(pc),a5
.end:
        move.l  a5,(a3)+
        move.l  (a6),(a3)               ; the link to the first block
        move.w  d1,-(sp)
.fill:
        bsr.s   MAAT_rows_next
        subq.w  #1,(sp)
        bpl.s   .fill
        addq.l  #2,sp
        move.b  #-MAAT_WIDTH,MAAT_ROW+3(a6) ; the next row is row 0
        rts

        .if MAAT_STRIDE=128
; d0 bytes beside the rings, before the first one or behind the last one: d0
; their address, and a0 their end.
maat_outside:
        move.l  a0,-(sp)
        adda.w  d0,a0
        cmpa.l  a4,a0
        bls.s   .fits
        movea.l a5,a0
        movea.w #-1,a4                  ; without an end behind the last ring
        move.l  a0,(sp)
        adda.w  d0,a0
.fits:
        move.l  (sp)+,d0
        rts
        .endif

MAAT_rows_seek:
        move.l  d0,-(sp)
        movea.l MAAT_FILE(a6),a1
        bsr     MAAT_rows_init
.row:
        bsr.s   MAAT_rows_next
        subq.l  #1,(sp)
        bpl.s   .row
        addq.l  #4,sp
        rts

; A turn before the last one of a row: the row steps once for both.
maat_more:                              ; 32 + 46 beside the two turns
        move.l  a3,(a6)                 ; 12
        bsr.s   MAAT_rows_next          ; 18
        subq.b  #MAAT_WIDTH,MAAT_ROW+3(a6) ; 16
                                        ; and on into the next turn

; -----------------------------------------------------------------------------
MAAT_rows_next:                         ; 32
        movea.l (a6),a3                 ; 12
        movea.l (a3)+,a2                ; 12
        jmp     (a2)                    ; 8

; The last idle turn, in the first row of the next period. The refills of
; that period begin at the phase, and so does this row; the phase then steps
; by a refill.
maat_last256:                           ; 32 + 88
        addi.b  #MAAT_REFILL,MAAT_PHASE(a6) ; 20
        MAAT_LINK                       ; 20
        MAAT_STEP                       ; 48
maat_idle:                              ; 32 + 60
        move.l  a3,(a6)                 ; 12
        MAAT_STEP                       ; 48
maat_last:                              ; 32 + 118, 120 where the phase wraps
        MAAT_LINK                       ; 20
        move.b  MAAT_PHASE(a6),d0       ; 12
        move.b  d0,MAAT_ROW+3(a6)       ; 12
        movea.l MAAT_ROW(a6),a1         ; 16
        addi.b  #MAAT_REFILL,d0         ; 8
        cmp.b   MAAT_N+1(a6),d0         ; 12
        bne.s   .in                     ; 10
        moveq   #0,d0                   ; 4
.in:
        move.b  d0,MAAT_PHASE(a6)       ; 12
        rts                             ; 16

; The path behind the last column where every row has a turn of a column:
; the phase steps before the first turn of the next period.
maat_period:                            ; 74, 76 at a wrap, 88 at a phase of 0
        move.b  MAAT_PHASE(a6),d0       ; 12
        bne.s   .on                     ; 10
        move.b  #-MAAT_WIDTH,MAAT_ROW+3(a6) ; 16
.on:
        addi.b  #MAAT_REFILL,d0         ; 8
        cmp.b   MAAT_N+1(a6),d0         ; 12
        bne.s   .in                     ; 10
        moveq   #0,d0                   ; 4
.in:
        move.b  d0,MAAT_PHASE(a6)       ; 12
        bra.s   maat_first              ; 10
maat_period256:                         ; 20
        addi.b  #MAAT_REFILL,MAAT_PHASE(a6) ; 20
maat_first:                             ; 32
        movea.l (a3),a3                 ; 12    the link to the first block
        movea.l (a3)+,a2                ; 12
        jmp     (a2)                    ; 8

; The turns behind the end of a column.
maat_end:                               ; 32 + 68
        MAAT_LINK                       ; 20
        MAAT_STEP                       ; 48

; A skip in hand.
maat_skip:                              ; whole 32 + 92
        MAAT_LINK                       ; 20
        addi.w  #MAAT_BUDGET,(a3)       ; 16
        bgt.s   maat_skip_ends          ; 8
        MAAT_STEP                       ; 48

maat_skip_ends:                         ; 32 + 46 + 90, k = 1: 98
        MAAT_LOAD                       ; 64
        moveq   #MAAT_BUDGET,d4         ; 4
        sub.w   d3,d4                   ; 4     twice the units of the skip
        .if MAAT_UNIT=1
        lsr.w   #1,d4                   ; 8
        .endif
        add.b   d4,d5                   ; 4
        movea.l d5,a1                   ; 4
        bra.w   maat_token              ; 10

; A literal run in hand.
maat_literals:                          ; whole 32 + 156 + 12 MAAT_MOVES
        MAAT_LINK                       ; 20
        addi.w  #MAAT_BUDGET,(a3)       ; 16
        bgt.s   maat_literals_end       ; 8
        movea.l MAAT_F_A0(a3),a0        ; 16
        move.l  MAAT_F_RING(a3),d5      ; 16
        MAAT_AT d5                      ; 12
        movea.l d5,a1                   ; 4
        .rept   MAAT_MOVES
        MAAT_LITERAL
        .endr
        move.l  a0,MAAT_F_A0(a3)        ; 16
        MAAT_STEP                       ; 48

maat_literals_end:                      ; 32 + 46 + 100 + 12 a unit left
        MAAT_LOAD                       ; 64
        movea.l d5,a1                   ; 4
        moveq   #-MAAT_BUDGET,d4        ; 4
        add.w   d3,d4                   ; 4
        jmp     maat_lend(pc,d4.w)      ; 14

        .rept   MAAT_MOVES
        MAAT_LITERAL
        .endr
maat_lend:
        bra.w   maat_token              ; 10

; An odd control byte below 128, inverted: minus twice its place j in the
; odd ones, 1 to 64.
maat_odd:
        not.b   d1                      ; 4
        .if MAAT_UNIT=1
        cmpi.b  #-96,d1                 ; 8     j up to 48: a repeat, or an
        .if MAAT_ADDED                  ;       added match
        bge.w   maat_short              ; 12, 10
        .else
        bge.w   maat_repeat             ; 12, 10
        .endif
        addi.b  #96,d1                  ; 8
        .else
        move.b  (a0)+,d2                ; 8
        .if MAAT_ADDED
        .if MAAT_REFILL=32
        bne.w   maat_added              ; 12, 10
        .else
        bne.s   maat_added              ; 8, 10
        .endif
        .endif
        .endif
; A literal run of d1 units, just read.
        add.w   d1,d3                   ; 4
        blt.s   maat_lcut               ; 8, 10
        jmp     maat_lend(pc,d1.w)      ; 14

; The cut of a literal run: the units the budget covers, the rest in hand.
maat_lcut:
        sub.w   d3,d1                   ; 4
        jmp     .end(pc,d1.w)           ; 14
        .rept   MAAT_MOVES
        MAAT_LITERAL
        .endr
.end:
        lea     maat_literals(pc),a2    ; 8
        bra.w   maat_save               ; 10

        .if MAAT_ADDED
; The ladder of an added match, before the jump into it: 6 bytes a unit.
        .rept   MAAT_MOVES
        MAAT_SUM                        ; 20
        .endr
maat_sums:
        tst.w   d3                      ; 4
        bge.w   maat_token              ; 10, 12
        lea     maat_sum(pc),a2         ; 8
        .if MAAT_UNIT=1
        btst    #0,d2                   ; 10
        beq.s   .even                   ; 10, 8
        lea     maat_sum_odd(pc),a2     ; 8
.even:
        move.w  a5,d0                   ; 4     the byte twice, as one word
        move.b  d0,-(sp)                ; 8     that adds it to two bytes
        move.w  (sp)+,d4                ; 8
        move.b  d0,d4                   ; 4
        bpl.s   .plus                   ; 10, 8
        subi.w  #256,d4                 ; 8
.plus:
        move.w  d4,MAAT_F_ADD(a3)       ; 12
        .else
        move.w  a5,MAAT_F_ADD(a3)       ; 12
        .endif
        bra.w   maat_save               ; 10

; An added match just read: d1 minus twice the units, d2 the offset byte.
        .if MAAT_UNIT=1
maat_short:
        cmpi.b  #-2*MAAT_REPEATS,d1     ; 8
        bge.w   maat_repeat             ; 12, 10
        addi.b  #2*MAAT_REPEATS-2,d1    ; 8
        move.b  (a0)+,d2                ; 8
        move.b  (a0)+,d0                ; 8
        movea.w d0,a5                   ; 4
        .else
maat_added:
        movea.w (a0)+,a5                ; 8
        .endif
; d1 units under the budget d3, a5 added to each.
maat_add:
        move.l  a1,d5                   ; 4
        add.b   d2,d5                   ; 4
        MAAT_BEHIND maat_add_low
maat_add_go:
        movea.l d5,a2                   ; 4
        move.w  d1,d4                   ; 4
        add.w   d1,d3                   ; 4
        bge.s   .in                     ; 10, 8
        sub.w   d3,d4                   ; 4     the units the budget covers
.in:
        move.w  d4,d0                   ; 4
        add.w   d4,d4                   ; 4
        add.w   d0,d4                   ; 4     minus six times the units
        jmp     maat_sums(pc,d4.w)      ; 14

; The source of an added match behind the ring's first byte.
maat_add_low:                           ; 36, k = 1: 40
        add.b   MAAT_N+1(a6),d5         ; 12
        MAAT_PLACE d5,d4                ; 8
        sub.w   MAAT_N(a6),d4           ; 12    minus the bytes to the end
        .if MAAT_UNIT=1
        add.w   d4,d4                   ; 4
        .endif
        cmp.w   d4,d1                   ; 4
        bge.s   maat_add_go             ; 10    the token ends first
        move.w  d4,d0                   ; 4
        add.w   d3,d0                   ; 4
        ble.s   maat_add_go             ; 10    the budget ends first
        movea.l d5,a2                   ; 4
        sub.w   d4,d1                   ; 4     the units past the ring's end
        move.w  d0,d3                   ; 4
.loop:
        MAAT_SUM                        ; 20
        addq.w  #2,d4                   ; 4
        blt.s   .loop                   ; 10, 8
        bra.s   maat_add                ; 10

maat_sum_ends:                          ; 130, or 86 where it has ended
        MAAT_LOAD                       ; 64
        movea.l d5,a1                   ; 4
        moveq   #-MAAT_BUDGET,d4        ; 4
        add.w   d3,d4                   ; 4     minus twice the units in hand
        beq.w   maat_token              ; 12, 10
        move.w  d4,d1                   ; 4
        moveq   #MAAT_BUDGET,d3         ; 4
        movea.w MAAT_F_ADD(a3),a5       ; 12
        move.b  MAAT_F_OFFSET(a3),d2    ; 12
        bra.w   maat_add                ; 10

        .if MAAT_UNIT=1
; An added match in hand of an odd offset: the token path.
maat_sum_odd:                           ; 32 + 46
        MAAT_LINK                       ; 20
        addi.w  #MAAT_BUDGET,(a3)       ; 16
        bra.s   maat_sum_ends           ; 10
        .endif

; An added match in hand.
maat_sum:                               ; whole 32 + 160 + 10 MAAT_REFILL
        MAAT_LINK                       ; 20
        addi.w  #MAAT_BUDGET,(a3)       ; 16
        bgt.s   maat_sum_ends           ; 8, 10
        move.l  MAAT_F_RING(a3),d0      ; 16
        MAAT_AT d0                      ; 12
        movea.l d0,a1                   ; 4
        add.b   MAAT_F_OFFSET(a3),d0    ; 12
        MAAT_BEHIND .low
.go:
        movea.l d0,a2                   ; 4
        move.w  MAAT_F_ADD(a3),d4       ; 12
        .rept   MAAT_REFILL/2
        move.w  (a2)+,d0                ; 8
        add.w   d4,d0                   ; 4
        move.w  d0,(a1)+                ; 8
        .endr
        MAAT_STEP                       ; 48
.low:                                   ; + 36
        add.b   MAAT_N+1(a6),d0         ; 12
        .if MAAT_STRIDE=256
        cmp.b   MAAT_LAST(a6),d0        ; 12
        .else
        MAAT_PLACE d0,d4                ; 8
        cmp.b   MAAT_LAST(a6),d4        ; 12
        .endif
        bls.s   .go                     ; 10, 8
        bra.w   maat_sum_ends           ; 10    the token path, 32 + 140

        .endif

        .if MAAT_UNIT=1
; A match in hand of an odd offset of 3 or more: the token path, for the
; whole refill.
maat_match_odd:                         ; 32 + 154, then maat_from
        MAAT_LINK                       ; 20
        addi.w  #MAAT_BUDGET,(a3)       ; 16
        bgt.w   maat_match_ends         ; 12
        MAAT_LOAD                       ; 64
        movea.l d5,a1                   ; 4
        move.w  d3,d1                   ; 4
        subi.w  #MAAT_BUDGET,d1         ; 8     minus twice the units in hand
        moveq   #MAAT_BUDGET,d3         ; 4
        move.b  MAAT_F_OFFSET(a3),d2    ; 12
        bra.w   maat_from               ; 10

; A match in hand one byte back: the byte before the refill, twice in a word
; and that word in a long.
maat_fill1:                             ; whole 228 + 3 MAAT_REFILL, 10 more
        MAAT_LINK                       ; 20
        addi.w  #MAAT_BUDGET,(a3)       ; 16    at the ring's first byte
        bgt.w   maat_match_ends         ; 12
        move.l  MAAT_F_RING(a3),d0      ; 16
        MAAT_AT d0                      ; 12
        movea.l d0,a1                   ; 4
        subq.b  #1,d0                   ; 4
        .if MAAT_STRIDE=256
        bcc.s   .in                     ; 10, 8
        .else
        bcs.s   .first                  ; 8, 10
        bvc.s   .in                     ; 10, 8
.first:
        .endif
        add.b   MAAT_N+1(a6),d0         ; 12
.in:
        movea.l d0,a2                   ; 4
        move.b  (a2),-(sp)              ; 12
        move.w  (sp)+,d0                ; 8
        move.b  (a2),d0                 ; 8
        bra.s   maat_fill               ; 10
        .endif

; A match in hand two bytes back: the word before the refill, twice in a
; long.
maat_fill2:                             ; whole 198 + 3 MAAT_REFILL, 10 more
        MAAT_LINK                       ; 20
        addi.w  #MAAT_BUDGET,(a3)       ; 16    at the ring's first byte
        bgt.w   maat_match_ends         ; 12
        move.l  MAAT_F_RING(a3),d0      ; 16
        MAAT_AT d0                      ; 12
        movea.l d0,a1                   ; 4
        subq.b  #2,d0                   ; 4
        .if MAAT_STRIDE=256
        bcc.s   .in                     ; 10, 8
        .else
        bcs.s   .first                  ; 8, 10
        bvc.s   .in                     ; 10, 8
.first:
        .endif
        add.b   MAAT_N+1(a6),d0         ; 12
.in:
        movea.l d0,a2                   ; 4
        move.w  (a2),d0                 ; 8
maat_fill:
        move.w  d0,d4                   ; 4
        swap    d0                      ; 4
        move.w  d4,d0                   ; 4
        .rept   MAAT_REFILL/4
        move.l  d0,(a1)+                ; 12
        .endr
        MAAT_STEP                       ; 48

; A match in hand whose offset is even and at least 4 bytes.
maat_match:                             ; whole 32 + 148 + 5 MAAT_REFILL
        MAAT_LINK                       ; 20
        addi.w  #MAAT_BUDGET,(a3)       ; 16
        bgt.s   maat_match_ends         ; 8
        move.l  MAAT_F_RING(a3),d0      ; 16
        MAAT_AT d0                      ; 12
        movea.l d0,a1                   ; 4
        add.b   MAAT_F_OFFSET(a3),d0    ; 12
        MAAT_BEHIND maat_match_low
maat_match_go:
        movea.l d0,a2                   ; 4
        .rept   MAAT_REFILL/4
        move.l  (a2)+,(a1)+             ; 20
        .endr
        MAAT_STEP                       ; 48
maat_match_low:                         ; + 36
        add.b   MAAT_N+1(a6),d0         ; 12    the source in the ring
        .if MAAT_STRIDE=256
        cmp.b   MAAT_LAST(a6),d0        ; 12
        .else
        MAAT_PLACE d0,d4                ; 8
        cmp.b   MAAT_LAST(a6),d4        ; 12
        .endif
        bls.s   maat_match_go           ; 10    the refill ends before the ring
        bra.w   maat_match_split        ; 10

maat_match_elow:                        ; 14, or 34 and maat_low
        tst.w   d4                      ; 4
        beq.w   maat_token              ; 10    the token ended with the refill
        move.w  d4,d1                   ; 4
        moveq   #MAAT_BUDGET,d3         ; 4
        bra.w   maat_low                ; 10
maat_match_ends:                        ; 32 + 46 + 118, 12 a unit left
        MAAT_LOAD                       ; 64
        movea.l d5,a1                   ; 4
        move.b  MAAT_F_OFFSET(a3),d2    ; 12
        moveq   #-MAAT_BUDGET,d4        ; 4
        add.w   d3,d4                   ; 4     minus twice the units in hand
        add.b   d2,d5                   ; 4
        MAAT_BEHIND maat_match_elow
        movea.l d5,a2                   ; 4
        jmp     maat_mend(pc,d4.w)      ; 14

; -----------------------------------------------------------------------------
; The end of a span: the stream goes on behind the call.
maat_back:                              ; 82
        movea.l MAAT_F_SP(a3),a5        ; 16
        movea.l (a5)+,a0                ; 12
        movea.l (a5)+,a4                ; 12
        move.l  a5,MAAT_F_SP(a3)        ; 16
        move.l  a4,MAAT_F_A4(a3)        ; 16
        bra.s   maat_token              ; 10

        .rept   MAAT_MOVES
        MAAT_COPIED
        .endr
maat_mend:
maat_token:
        cmpa.l  a4,a0                   ; 6
        beq.s   maat_back               ; 8
maat_read:
        move.b  (a0)+,d1                ; 8
        bpl.s   maat_other              ; 8
        move.l  a1,d5                   ; 4
        add.b   (a0)+,d5                ; 8
        MAAT_BEHIND maat_nocarry
        movea.l d5,a2                   ; 4
        add.w   d1,d3                   ; 4
        blt.s   maat_newcut             ; 8
        jmp     maat_mend(pc,d1.w)      ; 14

; A match just read that passes the end of the budget.
maat_newcut:
        move.b  -1(a0),d2               ; 12
        cmpi.b  #$80,d1                 ; 8
        bne.w   maat_cut                ; 10
        moveq   #-128,d4                ; 4     the long form
        sub.w   d4,d3                   ; 4     the budget
        bra.s   maat_long               ; 10

; A control byte of 0 to 127.
maat_other:
        beq.w   maat_zero               ; 12
        btst    #0,d1                   ; 10
        bne.w   maat_odd                ; 12
        neg.b   d1                      ; 4
; A literal match: d1 minus twice the units of its match.
        move.b  (a0)+,d2                ; 8
        add.w   d1,d3                   ; 4
        subq.w  #2,d3                   ; 4
        blt.s   maat_lmcut              ; 8
        MAAT_LITERAL                    ; 12
        move.l  a1,d5                   ; 4
        add.b   d2,d5                   ; 4
        MAAT_BEHIND maat_lmlow
        movea.l d5,a2                   ; 4
        jmp     maat_mend(pc,d1.w)      ; 14
maat_lmcut:
        sub.w   d1,d3                   ; 4     the budget behind the unit
        blt.s   maat_lmagain            ; 8     the budget is 0: read it again
        MAAT_LITERAL                    ; 12
        bra.w   maat_from               ; 10
maat_lmagain:
        subq.l  #2,a0                   ; 8
        moveq   #0,d3                   ; 4
        lea     maat_skip(pc),a2        ; 8
        bra.w   maat_save               ; 10
maat_lmlow:
        sub.w   d1,d3                   ; 4     the budget behind the unit
        bra.s   maat_lowtest            ; 10

; The cut of a skip.
maat_skip_cut:
        lea     maat_skip(pc),a2        ; 8
        bra.w   maat_save               ; 10

; The long form: minus twice the units in d1.
maat_long:
        MAAT_WORD d1                    ; 8, k = 1: 28
        bra.w   maat_from               ; 10

; Without a carry: a skip, or a source behind the ring's first byte.
maat_nocarry:
        move.b  -1(a0),d2               ; 12
        cmpi.b  #$80,d1                 ; 8
        beq.s   maat_long               ; 8
maat_lowtest:
        tst.b   d2                      ; 4
        bne.s   maat_low                ; 10, 8
        add.w   d1,d3                   ; 4
        blt.s   maat_skip_cut           ; 8
        .if MAAT_UNIT=1
        asr.w   #1,d1                   ; 8
        suba.w  d1,a1                   ; 8
        moveq   #-1,d1                  ; 4
        .else
        suba.w  d1,a1                   ; 8
        .endif
        bra.w   maat_token              ; 10

; A source behind the ring's first byte: d1 minus twice the units, d3 the
; budget, d5 the address with the source's place in the page.
maat_low:                               ; 40, k = 1: 44
        add.b   MAAT_N+1(a6),d5         ; 12
        movea.l d5,a2                   ; 4
        MAAT_PLACE d5,d4                ; 8
        sub.w   MAAT_N(a6),d4           ; 12    minus the bytes to the end
        .if MAAT_UNIT=1
        add.w   d4,d4                   ; 4
        .endif
        cmp.w   d4,d1                   ; 4
        bge.s   maat_in                 ; 10    the token ends first
        move.w  d4,d0                   ; 4
        add.w   d3,d0                   ; 4
        ble.s   maat_in                 ; 10    the budget ends first
        sub.w   d4,d1                   ; 4     the units past the ring's end
        move.w  d0,d3                   ; 4
        jmp     maat_wend(pc,d4.w)      ; 14
        .rept   MAAT_MOVES
        MAAT_COPIED
        .endr
maat_wend:
; A match of d1 units whose offset byte is d2.
maat_from:
        move.l  a1,d5                   ; 4
        add.b   d2,d5                   ; 4
        MAAT_BEHIND maat_lowtest
        movea.l d5,a2                   ; 4
maat_in:
        add.w   d1,d3                   ; 4
        blt.s   maat_cut                ; 8
        jmp     maat_iend(pc,d1.w)      ; 14
        .rept   MAAT_MOVES
        MAAT_COPIED
        .endr
maat_iend:
        bra.w   maat_token              ; 10

; The cut of a match: the units the budget covers, the rest in hand.
maat_cut:
        sub.w   d3,d1                   ; 4
        jmp     maat_cend(pc,d1.w)      ; 14
        .rept   MAAT_MOVES
        MAAT_COPIED
        .endr
maat_cend:
        lea     maat_match(pc),a2       ; 8
        .if MAAT_UNIT=1
        btst    #0,d2                   ; 10
        bne.s   .odd                    ; 8
        cmpi.b  #-3,d2                  ; 8
        blo.s   maat_save               ; 10
        lea     maat_fill2(pc),a2       ; 8
        bra.s   maat_save               ; 10
.odd:
        lea     maat_match_odd(pc),a2   ; 8
        cmpi.b  #-1,d2                  ; 8
        bne.s   maat_save               ; 10
        lea     maat_fill1(pc),a2       ; 8
        .else
        cmpi.b  #-3,d2                  ; 8
        blo.s   maat_save               ; 10
        lea     maat_fill2(pc),a2       ; 8
        .endif
; The end of a refill that read a token: the path in a2, minus twice the
; units in hand in d3, and the offset byte in d2.
maat_save:                              ; 96
        move.l  a2,MAAT_F_PATH(a3)      ; 16
        move.w  d3,(a3)+                ; 8
        move.w  d2,(a3)+                ; 8
        move.l  a0,MAAT_C_A0-MAAT_C_RING(a3) ; 16
        MAAT_STEP                       ; 48

        .if MAAT_UNIT=1
; A repeat of d1 units is a match one byte back.
maat_repeat:
        moveq   #-1,d2                  ; 4
        bra.w   maat_from               ; 10
        .endif

maat_match_split:                       ; 38, 42, 6 MAAT_REFILL and 48
        MAAT_PLACE d0,d4                ; 8     the words up to the ring's end,
                                        ;       and the rest from its first byte
        sub.w   MAAT_N(a6),d4           ; 12    minus the bytes to the end
        movea.l d0,a2                   ; 4
        jmp     .first(pc,d4.w)         ; 14
        .rept   MAAT_REFILL/2-1
        move.w  (a2)+,(a1)+             ; 12
        .endr
.first:
        suba.w  MAAT_N(a6),a2           ; 16
        neg.w   d4                      ; 4
        subi.w  #MAAT_REFILL,d4         ; 8
        jmp     .rest(pc,d4.w)          ; 14
        .rept   MAAT_REFILL/2-1
        move.w  (a2)+,(a1)+             ; 12
        .endr
.rest:
        MAAT_STEP                       ; 48

; A control byte of 0: a call, a go to, or the end.
maat_zero:
        moveq   #0,d4                   ; 4
        move.b  (a0)+,d4                ; 8
        beq.s   .goto                   ; 8
        MAAT_WORD d5                    ; 8, k = 1: 28
        cmpa.l  a4,a0                   ; 6
        beq.s   .last                   ; 8     the last token of a span
        movea.l MAAT_F_SP(a3),a5        ; 16
        move.l  a4,-(a5)                ; 12
        move.l  a0,-(a5)                ; 12
        move.l  a5,MAAT_F_SP(a3)        ; 16
.last:
        suba.w  d5,a0                   ; 8
        lea     (a0,d4.w),a4            ; 12
        move.l  a4,MAAT_F_A4(a3)        ; 16
        moveq   #-1,d1                  ; 4
        bra.w   maat_read               ; 10
.goto:
        .if MAAT_UNIT=1
        MAAT_WORD d5                    ; 28    a long at any address
        swap    d5                      ; 4
        MAAT_WORD d5                    ; 28
        tst.l   d5                      ; 4
        .else
        move.l  (a0)+,d5                ; 12
        .endif
        beq.s   .end                    ; 8
        suba.l  d5,a0                   ; 8
        moveq   #-1,d1                  ; 4
        bra.w   maat_read               ; 10
.end:
        moveq   #0,d3
        lea     maat_end(pc),a2
        bra.w   maat_save
