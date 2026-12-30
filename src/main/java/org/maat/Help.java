package org.maat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** The help and the release of a tool, for the flags that print them. */
final class Help {

    private Help() {}

    /**
     * Prints {@code text} where {@code args} has {@code -help}, {@code -h} or
     * {@code --help}, or else the release of the tool where it has {@code
     * -version} or {@code --version}. Returns whether it printed one of them,
     * and the tool then exits.
     */
    static boolean printed(String tool, String text, String[] args) {
        List<String> given = List.of(args);
        if (given.contains("-help") || given.contains("-h") || given.contains("--help")) {
            System.out.println(text);
            return true;
        }
        if (given.contains("-version") || given.contains("--version")) {
            System.out.println(tool + " " + version());
            return true;
        }
        return false;
    }

    /**
     * The release of the tools, such as 0.5.8. It is in {@code
     * go/internal/help/version.txt}, which the build copies for this class.
     */
    static String version() {
        try (InputStream in = Help.class.getResourceAsStream("version.txt")) {
            if (in == null) {
                throw new IllegalStateException("the build did not copy version.txt");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException failed) {
            throw new UncheckedIOException(failed);
        }
    }
}
