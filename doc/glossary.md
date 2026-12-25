# Glossary

The terms of this repository, in prose and in code.

| term | definition |
|---|---|
| unit | k bytes, 1, 2 or 4: a literal is one unit, and a match and a copy are a number of units |
| token | one operation of the stream, a whole number of bytes |
| control byte | the first byte of a token, which defines its kind and length |
| literal run | a token followed by the units it writes |
| repeat | the unit before the write position, again: at k = 1, and at version 4 at every k |
| literal match | at versions 4 and 5, one literal unit, then a match |
| jump form | the bytes of the tokens at version 4, in which the control byte of a match is minus twice its units (SPEC.md 3.9) |
| match | units read back from the ring at an offset |
| skip | at version 5, a match from N bytes back: the ring has its units, so a decoder moves the write position alone |
| added match | at version 5, a match with a constant added to each unit |
| long form | at version 4, a match or a copy with its offset in a word (SPEC.md 3.9); at version 5, a match or a skip of up to 16383 units, in 4 bytes (SPEC.md 9.3) |
| copy | units read from the stream as data |
| call | a token that replays a span of the stream as tokens |
| span | the stream bytes a call replays |
| open call | a call from its token to the read of the next token behind its span |
| frame | where the span of an open call ends and where the stream goes on behind it; from version 3 on a call that is the last token of a span goes on in the frame of the call around it |
| depth | D, the most frames open at once: 1 where a span does not contain a call, and 0 in a file of version 5 without calls |
| end code | the token that ends the output (SPEC.md 3.6) |
| loop token | the token that matches the loop section without an end (SPEC.md 3.7) |
| go to | at version 5, the token behind a loop, which moves the stream position back to the first token of the loop |
| end token | at version 5, the token behind the streams of a table that ends |
| column | at version 5, the bytes of one field of a table, row after row: a stream each (SPEC.md 9) |
| refill | the units a reader writes at a time; at version 5, F bytes of one column |
| turn | at version 5, the refill of one column, in the call that returns a row |
| ring | the memory the output is written through, N bytes |
| page | 256 bytes from a boundary of 256, with one ring of version 5 in it, or two of at most 128 bytes |
| stride | at version 5, the bytes from one ring to the next: 256 with one ring a page, and 128 with two |
| reach | M, the furthest a match goes back, in units |
| period | P, the units a reader refills at a time |
| cap | the most tokens that begin in one period |
| rewind | a loop replayed by saving the decoder's registers at R and restoring them at O |
| segment | the units one step of a decoder copies from one source |
| ladder | 8, 16 or 32 moves of one unit, entered at a computed address |
