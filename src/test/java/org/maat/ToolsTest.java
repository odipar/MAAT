package org.maat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The Java tools where standard output cannot be written. */
final class ToolsTest {

    @Test
    void anOutputThatCannotBeWrittenIsAnError() throws Exception {
        for (String tool : List.of("maat", "dmaat")) {
            assertEquals(new Tools.Ran(1, "Error: Cannot write standard output\n"),
                    Tools.run(Tools.onAFullDisk(String.join(" ", Tools.java(tool))),
                            Tools.large(tool)), tool);
        }
        assertEquals(new Tools.Ran(1, "Error: Cannot write standard output\n"),
                Tools.run(Tools.onAFullDisk(String.join(" ", Tools.java("maat")) + " -c4 -plain"),
                        Tools.large("maat")), "maat -c4 -plain");
    }
}
