package org.maat;

/**
 * The longest match at every unit of a section of the input: the longest at
 * an offset the one-byte form reaches, the longest at any offset up to the
 * reach, and the run at an offset of one unit. A source lies in the section,
 * so a section parsed apart reads only its units. Lengths are capped at
 * {@link MaatFormat#MATCH_MOST} and at the end of the section.
 *
 * <p>One pass an offset, from the last unit to the first, so the cost is
 * the section's units times the reach.
 */
final class Matches {

    final int[] nearLength;
    final int[] nearOffset;
    final int[] farLength;
    final int[] farOffset;
    final int[] run;

    Matches(int[] input, int from, int to, int reach) {
        int size = to - from;
        nearLength = new int[size];
        nearOffset = new int[size];
        farLength = new int[size];
        farOffset = new int[size];
        run = new int[size];
        int near = Math.min(reach, MaatFormat.NEAR_MOST);
        int most = Math.min(reach, size - 1);
        for (int offset = 1; offset <= most; offset++) {
            int length = 0;
            for (int i = size - 1; i >= offset; i--) {
                if (input[from + i] == input[from + i - offset]) {
                    length = Math.min(length + 1, MaatFormat.MATCH_MOST);
                } else {
                    length = 0;
                }
                if (length == 0) {
                    continue;
                }
                if (offset == 1) {
                    run[i] = length;
                }
                if (offset <= near && length > nearLength[i]) {
                    nearLength[i] = length;
                    nearOffset[i] = offset;
                }
                if (length > farLength[i]) {
                    farLength[i] = length;
                    farOffset[i] = offset;
                }
            }
        }
    }
}
