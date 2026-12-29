package decaf4j.process;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Runs a command-line tool without a shell, so no argument is ever re-split or expanded. Stdin is closed or fed from a
 * string, stdout and stderr are read at the same time, and a command that outlives its timeout is killed with its
 * children. Each command's CPU, with its children's, is counted by {@link CpuUse} for the work that ran it. Used for git,
 * gh, mvn and gradle.
 */
public final class Processes {

    private Processes() {
    }

    /**
     * Runs {@code command} in {@code directory} (the current one when null) with extra environment variables, and
     * returns how it ended whatever its exit code. {@code name} names the command in errors. When {@code progress} is
     * not null it gets each line of stdout as it is printed. Throws when the command cannot start, outlives
     * {@code timeout}, or is interrupted.
     */
    public static ProcessResult run(String name,
                                    List<String> command,
                                    Path directory,
                                    String input,
                                    Duration timeout,
                                    Map<String, String> environment,
                                    Consumer<String> progress) throws IOException {
        var builder = new ProcessBuilder(command);
        if (directory != null) {
            builder.directory(directory.toFile());
        }
        builder.environment().putAll(environment);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new IOException("Cannot run " + command.getFirst() + ": " + e.getMessage(), e);
        }
        CpuUse.watch(process, command.getFirst());
        // stdout and stderr are read at the same time, each by a subtask on its own virtual thread, so a command that
        // fills one pipe while we read the other cannot stall. Killing the command closes both pipes, which ends the
        // subtasks, so the scope is always joined.
        try (var scope = StructuredTaskScope.<byte[]>open()) {
            var stdout = scope.fork(() -> read(process.getInputStream(), progress));
            var stderr = scope.fork(() -> process.getErrorStream().readAllBytes());
            try (var stdin = process.getOutputStream()) {
                if (input != null) {
                    stdin.write(input.getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException _) {
                // It ended, or closed its input, before it read everything: its exit code and errors say why.
            }
            var finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                kill(process);
            }
            scope.join();
            if (!finished) {
                throw new IOException(name + " did not finish within " + timeout.toMinutes() + " minutes");
            }
            return new ProcessResult(process.exitValue(), stdout.get(), new String(stderr.get(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            kill(process);
            throw new IOException(name + " failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            kill(process);
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while running " + name, e);
        } catch (ExecutionException e) {
            kill(process);
            throw new IOException("Cannot read the output of " + name + ": " + e.getCause().getMessage(), e);
        }
    }

    /**
     * Reads a stream to its end; with {@code progress}, line by line, handing each line over as it arrives.
     */
    private static byte[] read(InputStream stream, Consumer<String> progress) throws IOException {
        if (progress == null) {
            return stream.readAllBytes();
        }
        var all = new ByteArrayOutputStream();
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            for (var line = reader.readLine(); line != null; line = reader.readLine()) {
                all.writeBytes((line + "\n").getBytes(StandardCharsets.UTF_8));
                progress.accept(line);
            }
        }
        return all.toByteArray();
    }

    private static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }
}
