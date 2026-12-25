package org.maat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The rigs under 68k/test/emu, each a process: every file the packer writes
 * at a D of 1 and of 6 decoded by the 68000 decoders, built at a MAAT_DEPTH
 * that reads the file, under Unicorn, every file of version 4 the Go packer
 * writes decoded by MAAT_fast.S, and every table of version 5 it writes played
 * by MAAT_rows.S. bin/suite requires python3 with unicorn, rmac and go, so
 * these do not skip there.
 */
final class RigsTest {

    @ParameterizedTest
    @ValueSource(strings = {"m68k_cycles.py", "test_maat_wrap.py", "test_maat_ring.py",
        "test_maat_loops.py", "test_maat_fast.py", "test_maat_rows.py"})
    void theRigPasses(String rig) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("python3", rig)
                .directory(Path.of("68k/test/emu").toFile())
                .redirectErrorStream(true).start();
        String said = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), said);
    }
}
