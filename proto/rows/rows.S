; -----------------------------------------------------------------------------
; rows.S - a prototype: the rows of a table whose columns are packed streams,
; with the reader of the table and the decoder of the streams in one routine
;
; By Robbert van Dalen. Written by Claude (Anthropic's Claude Code) under
; Robbert's direction. Use it freely, including commercially, as long as your
; documentation says you used MAAT (see LICENSE).
;
; A call of rows_advance is a row. README.md beside this file defines the
; state, the tokens and the part of the caller, and rig.py builds a state.
; Set the constants before including:
;
;       UNIT        equ     2       ; k, 1 or 2
;       RING        equ     256     ; the ring in bytes, a multiple of REFILL
;       REFILL      equ     16      ; the rows of a refill, a multiple of 4
;       REPEATS     equ     0       ; 1: the repeats, at k = 1 alone
;       ADDS        equ     1       ; 0: without the added matches. At k = 1
;                                   ; the control bytes they have of the 48
;                                   ; of the repeats, and REPEATS is 1
;
; THE TOKENS, n and o in units:
;
;   match         256-2n, 256-ko          n from o units back, n 1 to 63
;   skip          256-2n, 0               n the ring has already, n 1 to 63
;   long form     $80, the offset byte, then minus twice n in a word
;   literal match 2n, the offset byte or 0, one unit: the unit, then n more
;   literal run   k = 2: 1, 256-2n, the units; with ADDS 2n-1, 0, the units
;                 k = 1: 2n-1, the units; with REPEATS 2n+95, n 1 to 16
;   repeat        k = 1: 2n-1, n 1 to 48, or to 48-ADDS
;   added match   k = 2: 2n-1, 256-2o, w: n from o units back, with the word
;                 w added to each, n 1 to 64
;                 k = 1: 2m-1, 256-o, c: n = m-R+1, R the most units of a
;                 repeat, with the signed byte c added to each
;   call          0, m, w: the m bytes from w bytes before the token's end
;   go to         0, 0, then the bytes back in a long, or 0 at the end
;
; The cycles beside the code are a 68000's with no wait state. The parse in
; pack/cost.go weighs the sum of each path, and rig.py measures it.
; -----------------------------------------------------------------------------

BUDGET          equ     2*REFILL/UNIT   ; twice the units of a refill
MOVES           equ     REFILL/UNIT     ; the moves of a ladder

; The odd control bytes are tokens at k = 1, and at k = 2 with ADDS.
        .if UNIT=1
ODDS            equ     1
        .else
        .if ADDS
ODDS            equ     1
        .else
ODDS            equ     0
        .endif
        .endif

; The state of the table, at a6.
R_TURN          equ     0               ; a long: the slot whose turn is next
R_ROW           equ     4               ; a long: the row in the ring of slot 0
R_PHASE         equ     8               ; a byte: where a refill writes
R_SLOTS         equ     10              ; the first slot

; The state of a slot.
S_PATH          equ     0               ; the address of the path of the token
                                        ; in hand
S_LEFT          equ     4               ; minus twice its units left
S_OFF           equ     6               ; the offset byte
S_RING          equ     8               ; the ring's first byte
S_A0            equ     12              ; the stream
S_A4            equ     16              ; the end of the span, or 0
S_SP            equ     20              ; the frames, a stack of 8 bytes each
        .if ADDS
S_ADD           equ     24              ; the word a match in hand adds
S_SIZE          equ     26
        .else
S_SIZE          equ     24
        .endif
REPMOST         equ     48-ADDS         ; k = 1: the most units of a repeat

; The fields from a3, which is at S_LEFT in a turn.
F_PATH          equ     S_PATH-S_LEFT
F_OFF           equ     S_OFF-S_LEFT
F_A0            equ     S_A0-S_LEFT
F_RING          equ     S_RING-S_LEFT
F_A4            equ     S_A4-S_LEFT
F_SP            equ     S_SP-S_LEFT
F_NEXT          equ     S_SIZE-S_LEFT
        .if ADDS
F_ADD           equ     S_ADD-S_LEFT
        .endif

        .macro  U_COPY
        .if UNIT=2
        move.w  (a2)+,(a1)+
        .else
        move.b  (a2)+,(a1)+
        .endif
        .endm
        .macro  U_LIT
        .if UNIT=2
        move.w  (a0)+,(a1)+
        .else
        move.b  (a0)+,(a1)+
        .endif
        .endm

; The end of a turn: a3 is the next slot on entry, and the row steps by one.
        .macro  STEP                    ; 60
        move.l  a3,(a6)                 ; 12
        addq.b  #1,R_ROW+3(a6)          ; 16
        movea.l R_ROW(a6),a1            ; 16
        rts                             ; 16
        .endm

; The registers of a refill that reads a token: d3 the budget behind the
; units of the token in hand, d5 where the refill begins, a0 the stream, a4
; the end of the span, d1 with a high byte of $FF.
        .macro  LOAD                    ; 64
        move.w  (a3),d3                 ; 8
        movem.l F_RING(a3),d5/a0/a4     ; 40
        move.b  R_PHASE(a6),d5          ; 12
        moveq   #-1,d1                  ; 4
        .endm

; -----------------------------------------------------------------------------
rows_advance:                           ; 32
        movea.l (a6),a3                 ; 12
        movea.l (a3)+,a2                ; 12
        jmp     (a2)                    ; 8

; The last turn of a period, an idle one: the phase steps by a refill.
        .if RING=256
p_last:                                 ; 32 + 88
        addi.b  #REFILL,R_PHASE(a6)     ; 20
        lea     R_SLOTS(a6),a3          ; 8
p_idle:
        STEP                            ; 60
        .else
p_last:                                 ; 32 + 128, 142 where the phase is 0
        lea     R_SLOTS(a6),a3          ; 8
        move.l  a3,(a6)                 ; 12
        addq.b  #1,R_ROW+3(a6)          ; 16
        movea.l R_ROW(a6),a1            ; 16
        move.b  R_PHASE(a6),d0          ; 12
        bne.s   .on                     ; 10    the rows of the next period
        move.b  #-1,R_ROW+3(a6)         ; 16    begin at the ring's first byte
.on:
        addi.b  #REFILL,d0              ; 8
        cmpi.b  #RING,d0                ; 8
        bne.s   .in                     ; 10
        moveq   #0,d0                   ; 4
.in:
        move.b  d0,R_PHASE(a6)          ; 12
        rts                             ; 16
p_idle:
        STEP
        .endif

; The path behind the last slot where every turn has a slot: the phase steps
; before the first turn of the next period.
p_period:
        .if RING=256
        addi.b  #REFILL,R_PHASE(a6)
        .else
        move.b  R_PHASE(a6),d0
        bne.s   .pon
        move.b  #-1,R_ROW+3(a6)
.pon:
        addi.b  #REFILL,d0
        cmpi.b  #RING,d0
        bne.s   .pin
        moveq   #0,d0
.pin:
        move.b  d0,R_PHASE(a6)
        .endif
        lea     R_SLOTS(a6),a3
        movea.l (a3)+,a2
        jmp     (a2)

; A skip in hand.
p_skip:                                 ; whole 32 + 92
        addi.w  #BUDGET,(a3)            ; 16
        bgt.s   p_skip_ends             ; 8
p_end:
        lea     F_NEXT(a3),a3           ; 8
        STEP                            ; 60

p_skip_ends:                            ; 32 + 26 + 90, k = 1: 98
        LOAD                            ; 64
        moveq   #BUDGET,d4              ; 4
        sub.w   d3,d4                   ; 4     twice the units of the skip
        .if UNIT=1
        lsr.w   #1,d4                   ; 8
        .endif
        add.b   d4,d5                   ; 4
        movea.l d5,a1                   ; 4
        bra.w   t_token                 ; 10

; A literal run in hand.
p_lit:                                  ; whole 32 + 156 + 12 MOVES
        addi.w  #BUDGET,(a3)            ; 16
        bgt.s   p_lit_ends              ; 8
        movea.l F_A0(a3),a0             ; 16
        move.l  F_RING(a3),d5           ; 16
        move.b  R_PHASE(a6),d5          ; 12
        movea.l d5,a1                   ; 4
        .rept   MOVES
        U_LIT
        .endr
        move.l  a0,F_A0(a3)             ; 16
        lea     F_NEXT(a3),a3           ; 8
        STEP                            ; 60

t_run_cut:
        sub.w   d3,d1                   ; 4
        jmp     .lcend(pc,d1.w)         ; 14
        .rept   MOVES
        U_LIT
        .endr
.lcend:
        lea     p_lit(pc),a2            ; 8
        bra.w   t_save                  ; 10

p_lit_ends:                             ; 32 + 26 + 100 + 12e
        LOAD                            ; 64
        movea.l d5,a1                   ; 4
        moveq   #-BUDGET,d4             ; 4
        add.w   d3,d4                   ; 4
        jmp     t_lend(pc,d4.w)         ; 14
        .rept   MOVES
        U_LIT
        .endr
t_lend:
        bra.w   t_token                 ; 10

        .if UNIT=1
t_odd:
        not.b   d1                      ; 4     minus twice j
        .if REPEATS
        cmpi.b  #-96,d1                 ; 8
        .if ADDS
        bge.s   t_short                 ; 8, 10
        .else
        bge.w   t_repeat                ; 12, 10
        .endif
        addi.b  #96,d1                  ; 8
        .endif
        .else
        .if ADDS
t_odd:
        not.b   d1                      ; 4     minus twice n
        move.b  (a0)+,d2                ; 8
        bne.s   t_added                 ; 8, 10
        .else
t_run:
        move.b  (a0)+,d1                ; 8
        .endif
        .endif
        add.w   d1,d3                   ; 4
        blt.s   t_run_cut               ; 8
        jmp     t_lend(pc,d1.w)         ; 14

        .if ADDS
        .macro  U_ADD
        .if UNIT=2
        move.w  (a2)+,d0                ; 8
        add.w   a5,d0                   ; 4
        move.w  d0,(a1)+                ; 8
        .else
        move.b  (a2)+,d0                ; 8
        add.w   a5,d0                   ; 4
        move.b  d0,(a1)+                ; 8
        .endif
        .endm

; The source of an added match behind the ring's first byte.
a_low:                                  ; 16, k = 1: 20, and 8 more below 256
        .if RING<256
        subi.b  #256-RING,d5            ; 8
        .endif
        moveq   #0,d4                   ; 4
        move.b  d5,d4                   ; 4
        subi.w  #RING,d4                ; 8     minus the bytes to the end
        .if UNIT=1
        add.w   d4,d4                   ; 4
        .endif
        cmp.w   d4,d1                   ; 4
        bge.s   a_go                    ; 10    the token ends first
        move.w  d4,d0                   ; 4
        add.w   d3,d0                   ; 4
        ble.s   a_go                    ; 10    the budget ends first
        movea.l d5,a2                   ; 4
        sub.w   d4,d1                   ; 4     the units past the ring's end
        move.w  d0,d3                   ; 4
.loop:
        U_ADD                           ; 20
        addq.w  #2,d4                   ; 4
        blt.s   .loop                   ; 10, 8
        bra.s   t_add                   ; 10

; An added match just read: d1 minus twice the units, d2 the offset byte.
        .if UNIT=1
t_short:
        cmpi.b  #-2*REPMOST,d1          ; 8
        bge.w   t_repeat                ; 12, 10
        addi.b  #2*REPMOST-2,d1         ; 8
        move.b  (a0)+,d2                ; 8
        move.b  (a0)+,d0                ; 8
        movea.w d0,a5                   ; 4
        .else
t_added:
        movea.w (a0)+,a5                ; 8
        .endif
; d1 units under the budget d3, a5 added to each.
t_add:
        move.l  a1,d5                   ; 4
        add.b   d2,d5                   ; 4
        bcc.s   a_low                   ; 8, 10
a_go:
        movea.l d5,a2                   ; 4
        move.w  d1,d4                   ; 4
        add.w   d1,d3                   ; 4
        bge.s   .in                     ; 10, 8
        sub.w   d3,d4                   ; 4     the units the budget covers
.in:
        move.w  d4,d0                   ; 4
        add.w   d4,d4                   ; 4
        add.w   d0,d4                   ; 4     minus six times the units
        jmp     .end(pc,d4.w)           ; 14
        .rept   MOVES
        U_ADD
        .endr
.end:
        tst.w   d3                      ; 4
        bge.w   t_token                 ; 10, 12
        lea     p_add(pc),a2            ; 8
        .if UNIT=1
        btst    #0,d2                   ; 10
        beq.s   .even                   ; 10, 8
        lea     p_add_any(pc),a2        ; 8
.even:
        move.w  a5,d0                   ; 4     the byte twice, as one word
        move.b  d0,-(sp)                ; 8     that adds it to two bytes
        move.w  (sp)+,d4                ; 8
        move.b  d0,d4                   ; 4
        bpl.s   .plus                   ; 10, 8
        subi.w  #256,d4                 ; 8
.plus:
        move.w  d4,F_ADD(a3)            ; 12
        .else
        move.w  a5,F_ADD(a3)            ; 12
        .endif
        bra.w   t_save                  ; 10

        .if UNIT=1
; An added match in hand of an odd offset: the token path.
p_add_any:                              ; 32 + 26
        addi.w  #BUDGET,(a3)            ; 16
        bra.s   p_add_ends              ; 10
        .endif

; An added match in hand.
p_add:                                  ; whole 32 + 160 + 10 REFILL
        addi.w  #BUDGET,(a3)            ; 16
        bgt.s   p_add_ends              ; 8, 10
        move.l  F_RING(a3),d0           ; 16
        move.b  R_PHASE(a6),d0          ; 12
        movea.l d0,a1                   ; 4
        add.b   F_OFF+1(a3),d0          ; 12
        bcc.s   .low                    ; 8, 10
.go:
        movea.l d0,a2                   ; 4
        move.w  F_ADD(a3),d4            ; 12
        .rept   REFILL/2
        move.w  (a2)+,d0                ; 8
        add.w   d4,d0                   ; 4
        move.w  d0,(a1)+                ; 8
        .endr
        lea     F_NEXT(a3),a3           ; 8
        STEP                            ; 60
.low:                                   ; + 20, and 8 more below 256
        .if RING<256
        subi.b  #256-RING,d0            ; 8
        .endif
        cmpi.b  #RING-REFILL,d0         ; 8
        bls.s   .go                     ; 10, 8
p_add_ends:                             ; 130, or 86 where it has ended
        LOAD                            ; 64
        movea.l d5,a1                   ; 4
        moveq   #-BUDGET,d4             ; 4
        add.w   d3,d4                   ; 4     minus twice the units in hand
        beq.w   t_token                 ; 12, 10
        move.w  d4,d1                   ; 4
        moveq   #BUDGET,d3              ; 4
        movea.w F_ADD(a3),a5            ; 12
        move.b  F_OFF+1(a3),d2          ; 12
        bra.w   t_add                   ; 10
        .endif

        .if UNIT=1
; A match in hand of an odd offset of 3 or more: the token path, for the
; whole refill.
p_any:                                  ; 32 + 134, then t_match
        addi.w  #BUDGET,(a3)            ; 16
        bgt.w   p_match_ends            ; 12
        LOAD                            ; 64
        movea.l d5,a1                   ; 4
        move.w  d3,d1                   ; 4
        subi.w  #BUDGET,d1              ; 8     minus twice the units in hand
        moveq   #BUDGET,d3              ; 4
        move.b  F_OFF+1(a3),d2          ; 12
        bra.w   t_match                 ; 10

; A match in hand one byte back: the byte before the refill, twice in a word
; and that word in a long.
p_fill1:                                ; whole 216 + 3 REFILL, 26 more below 256
        addi.w  #BUDGET,(a3)            ; 16
        bgt.w   p_match_ends            ; 12
        move.l  F_RING(a3),d0           ; 16
        move.b  R_PHASE(a6),d0          ; 12
        movea.l d0,a1                   ; 4
        subq.b  #1,d0                   ; 4
        .if RING<256
        cmpi.b  #RING,d0                ; 8
        bcs.s   .in1                    ; 10
        move.b  #RING-1,d0
.in1:
        .endif
        movea.l d0,a2                   ; 4
        move.b  (a2),-(sp)              ; 12
        move.w  (sp)+,d0                ; 8
        move.b  (a2),d0                 ; 8
        bra.s   t_fill                  ; 10
        .endif

; A match in hand two bytes back: the word before the refill, twice in a
; long.
p_fill2:                                ; whole 184 + 3 REFILL, 18 more below 256
        addi.w  #BUDGET,(a3)            ; 16
        .if RING<256
        bgt.w   p_match_ends            ; 12
        .else
        bgt.s   p_match_ends            ; 8
        .endif
        move.l  F_RING(a3),d0           ; 16
        move.b  R_PHASE(a6),d0          ; 12
        movea.l d0,a1                   ; 4
        subq.b  #2,d0                   ; 4
        .if RING<256
        cmpi.b  #RING,d0                ; 8
        bcs.s   .in2                    ; 10
        move.b  #RING-2,d0
.in2:
        .endif
        movea.l d0,a2                   ; 4
        move.w  (a2),d0                 ; 8
t_fill:
        move.w  d0,d4                   ; 4
        swap    d0                      ; 4
        move.w  d4,d0                   ; 4
        .rept   REFILL/4
        move.l  d0,(a1)+                ; 12
        .endr
        lea     F_NEXT(a3),a3           ; 8
        STEP                            ; 60

; A match in hand whose offset is even and at least 4 bytes.
p_match:                                ; whole 32 + 148 + 5 REFILL
        addi.w  #BUDGET,(a3)            ; 16
        bgt.s   p_match_ends            ; 8
        move.l  F_RING(a3),d0           ; 16
        move.b  R_PHASE(a6),d0          ; 12
        movea.l d0,a1                   ; 4
        add.b   F_OFF+1(a3),d0          ; 12
        bcc.s   p_match_low             ; 8
p_match_go:
        movea.l d0,a2                   ; 4
        .rept   REFILL/4
        move.l  (a2)+,(a1)+             ; 20
        .endr
        lea     F_NEXT(a3),a3           ; 8
        STEP                            ; 60
p_match_low:                            ; + 20, and 8 more below 256
        .if RING<256
        subi.b  #256-RING,d0            ; 8     the source in the ring
        .endif
        cmpi.b  #RING-REFILL,d0         ; 8
        bls.s   p_match_go              ; 10    the refill ends before the ring
        bra.w   p_match_split           ; 10

p_match_elow:                           ; 14, or 34 and t_low
        tst.w   d4                      ; 4
        beq.w   t_token                 ; 10    the token ended with the refill
        move.w  d4,d1                   ; 4
        moveq   #BUDGET,d3              ; 4
        bra.w   t_low                   ; 10
p_match_ends:                           ; 32 + 26 + 122 + 10
        LOAD                            ; 64
        movea.l d5,a1                   ; 4
        move.b  F_OFF+1(a3),d2          ; 12
        moveq   #-BUDGET,d4             ; 4
        add.w   d3,d4                   ; 4     minus twice the units in hand
        add.b   d2,d5                   ; 4
        bcc.s   p_match_elow            ; 8
        movea.l d5,a2                   ; 4
        jmp     t_mend(pc,d4.w)         ; 14

; -----------------------------------------------------------------------------
; The end of a span: the stream goes on behind the call.
t_back:                                 ; 82
        movea.l F_SP(a3),a5             ; 16
        movea.l (a5)+,a0                ; 12
        movea.l (a5)+,a4                ; 12
        move.l  a5,F_SP(a3)             ; 16
        move.l  a4,F_A4(a3)             ; 16
        bra.s   t_token                 ; 10

        .rept   MOVES
        U_COPY
        .endr
t_mend:
t_token:
        cmpa.l  a4,a0                   ; 6
        beq.s   t_back                  ; 8
t_read:
        move.b  (a0)+,d1                ; 8
        bpl.s   t_other                 ; 8
        move.l  a1,d5                   ; 4
        add.b   (a0)+,d5                ; 8
        bcc.s   t_nocarry               ; 8
        movea.l d5,a2                   ; 4
        add.w   d1,d3                   ; 4
        blt.s   t_newcut                ; 8
        jmp     t_mend(pc,d1.w)         ; 14

; A match just read that passes the end of the budget.
t_newcut:
        move.b  -1(a0),d2               ; 12
        cmpi.b  #$80,d1                 ; 8
        bne.w   t_cut                   ; 10
        moveq   #-128,d4                ; 4     the long form
        sub.w   d4,d3                   ; 4     the budget
        bra.s   t_long                  ; 10

; A control byte of 0 to 127.
t_other:
        beq.w   t_zero                  ; 12
        .if ODDS
        btst    #0,d1                   ; 10
        bne.w   t_odd                   ; 12
        neg.b   d1                      ; 4
        .else
        subq.b  #1,d1                   ; 4
        beq.w   t_run                   ; 12
        not.b   d1                      ; 4
        .endif
; A literal match: d1 minus twice the units of its match.
        move.b  (a0)+,d2                ; 8
        add.w   d1,d3                   ; 4
        subq.w  #2,d3                   ; 4
        blt.s   t_lmcut                 ; 8
        U_LIT                           ; 12
        move.l  a1,d5                   ; 4
        add.b   d2,d5                   ; 4
        bcc.s   t_lmlow                 ; 8
        movea.l d5,a2                   ; 4
        jmp     t_mend(pc,d1.w)         ; 14
t_lmcut:
        sub.w   d1,d3                   ; 4     the budget behind the unit
        blt.s   t_lmagain               ; 8     the budget is 0: read it again
        U_LIT                           ; 12
        bra.s   t_match                 ; 10
t_lmagain:
        subq.l  #2,a0                   ; 8
        moveq   #0,d3                   ; 4
        lea     p_skip(pc),a2           ; 8
        bra.w   t_save                  ; 10
t_lmlow:
        sub.w   d1,d3                   ; 4     the budget behind the unit
        bra.s   t_lowtest               ; 10

; No carry: a skip, or a source behind the ring's first byte.
t_nocarry:
        move.b  -1(a0),d2               ; 12
        cmpi.b  #$80,d1                 ; 8
        beq.s   t_long                  ; 8
t_lowtest:
        tst.b   d2                      ; 4
        bne.s   t_low                   ; 10, 8
t_skip:                                 ; k = 1: 12 more
        add.w   d1,d3                   ; 4
        blt.s   .scut                   ; 8
        .if UNIT=1
        asr.w   #1,d1                   ; 8
        suba.w  d1,a1                   ; 8
        moveq   #-1,d1                  ; 4
        .else
        suba.w  d1,a1                   ; 8
        .endif
        bra.s   t_token                 ; 10
.scut:
        lea     p_skip(pc),a2           ; 8
        bra.w   t_save                  ; 10

; The long form: minus twice the units in d1.
t_long:
        .if UNIT=1
        move.b  (a0)+,-(sp)             ; 12
        move.w  (sp)+,d1                ; 8
        move.b  (a0)+,d1                ; 8
        .else
        move.w  (a0)+,d1                ; 8
        .endif
        bra.s   t_match                 ; 10

; A source behind the ring's first byte: d1 minus twice the units, d3 the
; budget, d5 the address with the source's place in the page.
t_low:                                  ; 24, k = 1: 28, and 8 more below 256
        .if RING<256
        subi.b  #256-RING,d5            ; 8
        .endif
        movea.l d5,a2                   ; 4
        moveq   #0,d4                   ; 4
        move.b  d5,d4                   ; 4
        subi.w  #RING,d4                ; 8     minus the bytes to the end
        .if UNIT=1
        add.w   d4,d4                   ; 4
        .endif
        cmp.w   d4,d1                   ; 4
        bge.s   t_in                    ; 10    the token ends first
        move.w  d4,d0                   ; 4
        add.w   d3,d0                   ; 4
        ble.s   t_in                    ; 10    the budget ends first
        sub.w   d4,d1                   ; 4     the units past the ring's end
        move.w  d0,d3                   ; 4
        jmp     t_wend(pc,d4.w)         ; 14
        .rept   MOVES
        U_COPY
        .endr
t_wend:
; A match of d1 units whose offset byte is d2.
t_match:
        move.l  a1,d5                   ; 4
        add.b   d2,d5                   ; 4
        bcc.s   t_lowtest               ; 8
        movea.l d5,a2                   ; 4
t_in:
        add.w   d1,d3                   ; 4
        blt.s   t_cut                   ; 8
        jmp     t_iend(pc,d1.w)         ; 14
        .rept   MOVES
        U_COPY
        .endr
t_iend:
        bra.w   t_token                 ; 10

; The cut of a match: the units the budget covers, the rest in hand.
t_cut:
        sub.w   d3,d1                   ; 4
        jmp     t_cend(pc,d1.w)         ; 14
        .rept   MOVES
        U_COPY
        .endr
t_cend:
        lea     p_match(pc),a2          ; 8
        .if UNIT=1
        btst    #0,d2                   ; 10
        bne.s   .odd                    ; 8
        cmpi.b  #-3,d2                  ; 8
        blo.s   t_save                  ; 10
        lea     p_fill2(pc),a2          ; 8
        bra.s   t_save                  ; 10
.odd:
        lea     p_any(pc),a2            ; 8
        cmpi.b  #-1,d2                  ; 8
        bne.s   t_save                  ; 10
        lea     p_fill1(pc),a2          ; 8
        .else
        cmpi.b  #-3,d2                  ; 8
        blo.s   t_save                  ; 10
        lea     p_fill2(pc),a2          ; 8
        .endif
; The end of a refill that read a token: the path in a2, minus twice the
; units in hand in d3, and the offset byte in d2.
t_save:                                 ; 116
        move.l  a2,F_PATH(a3)           ; 16
        move.w  d3,(a3)+                ; 8
        move.w  d2,(a3)+                ; 8
        move.l  a0,S_A0-S_RING(a3)      ; 16
        lea     S_SIZE-S_RING(a3),a3    ; 8
        STEP                            ; 60

        .if REPEATS
; k = 1: a repeat of d1 units is a match one byte back.
t_repeat:
        moveq   #-1,d2                  ; 4
        bra.w   t_match                 ; 10
        .endif

p_match_split:                          ; 22, 34, 6 REFILL and 68
        moveq   #0,d4                   ; 4     the words up to the ring's end,
        move.b  d0,d4                   ; 4     and the rest from its first byte
        subi.w  #RING,d4                ; 8     minus the bytes to the end
        movea.l d0,a2                   ; 4
        jmp     .first(pc,d4.w)         ; 14
        .rept   REFILL/2-1
        move.w  (a2)+,(a1)+
        .endr
.first:
        lea     -RING(a2),a2            ; 8
        neg.w   d4                      ; 4
        subi.w  #REFILL,d4              ; 8
        jmp     .rest(pc,d4.w)          ; 14
        .rept   REFILL/2-1
        move.w  (a2)+,(a1)+
        .endr
.rest:
        lea     F_NEXT(a3),a3           ; 8
        STEP                            ; 60

; A control byte of 0: a call, a go to, or the end.
t_zero:
        moveq   #0,d4                   ; 4
        move.b  (a0)+,d4                ; 8
        beq.s   .goto                   ; 8
        .if UNIT=1
        move.b  (a0)+,-(sp)             ; 12
        move.w  (sp)+,d5                ; 8
        move.b  (a0)+,d5                ; 8
        .else
        move.w  (a0)+,d5                ; 8
        .endif
        cmpa.l  a4,a0                   ; 6
        beq.s   .last                   ; 8     the last token of a span
        movea.l F_SP(a3),a5             ; 16
        move.l  a4,-(a5)                ; 12
        move.l  a0,-(a5)                ; 12
        move.l  a5,F_SP(a3)             ; 16
.last:
        suba.w  d5,a0                   ; 8
        lea     (a0,d4.w),a4            ; 12
        move.l  a4,F_A4(a3)             ; 16
        moveq   #-1,d1                  ; 4
        bra.w   t_read                  ; 10
.goto:
        .if UNIT=1
        move.b  (a0)+,-(sp)             ; 12    a long at any address
        move.w  (sp)+,d5                ; 8
        move.b  (a0)+,d5                ; 8
        swap    d5                      ; 4
        move.b  (a0)+,-(sp)             ; 12
        move.w  (sp)+,d5                ; 8
        move.b  (a0)+,d5                ; 8
        tst.l   d5                      ; 4
        .else
        move.l  (a0)+,d5                ; 12
        .endif
        beq.s   .end                    ; 8
        suba.l  d5,a0                   ; 8
        moveq   #-1,d1                  ; 4
        bra.w   t_read                  ; 10
.end:
        moveq   #0,d3
        lea     p_end(pc),a2
        bra.w   t_save
