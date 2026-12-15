package decaf4j.process;

import java.nio.charset.StandardCharsets;

/**
 * How a command ended: its exit code, what it printed on stdout, and what it printed on stderr.
 */
public value record ProcessResult(int exitCode, byte[] output, String errors) {

    public boolean ok() {
        return exitCode == 0;
    }

    public String out() {
        return new String(output, StandardCharsets.UTF_8);
    }
}
