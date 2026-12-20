# Glossary

The terms of this repository, in prose and in code.

| term | definition |
|---|---|
| unit | k bytes, 1, 2 or 4: the size of every literal, match and copy |
| token | one operation of the stream, a whole number of bytes |
| control byte | the first byte of a token, which defines its kind and length |
| literal run | a token followed by the units it writes |
| repeat | the unit before the write position, again: at k = 1, and at version 4 at every k |
| literal match | at version 4, one literal unit, then a match |
| jump form | the bytes of the tokens at version 4, in which the control byte of a match is minus twice its units (SPEC.md 3.9) |
| match | units read back from the ring at an offset |
| copy | units read from the stream as data |
| call | a token that replays a span of the stream as tokens |
| span | the stream bytes a call replays |
| open call | a call from its token to the end of its span |
| frame | where the span of an open call ends and where the stream goes on behind it; at version 3 a call that is the last token of a span goes on in the frame of the call around it |
| depth | D, the most frames open at once: 1 where a span does not contain a call |
| end code | the token that ends the output (SPEC.md 3.6) |
| loop token | the token that matches the loop section without an end (SPEC.md 3.7) |
| ring | the memory the output is written through, N bytes |
| reach | M, the furthest a match goes back, in units |
| period | P, the units a reader refills at a time |
| cap | the most tokens that begin in one period |
| rewind | a loop replayed by saving the decoder's registers at R and restoring them at O |
| segment | the units one step of a decoder copies from one source |
| ladder | sixteen moves of one unit, entered at a computed address |
