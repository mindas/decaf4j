package decaf4j.controllers;

import decaf4j.flight.FlightRecording;
import decaf4j.flight.RemoteJvm;
import decaf4j.flight.RemoteRecording;
import decaf4j.flight.Server;
import decaf4j.flight.Servers;
import decaf4j.models.Work;
import decaf4j.process.CpuUse;
import decaf4j.profile.HeapSnapshot;
import decaf4j.profile.JavaProcess;
import decaf4j.profile.Progress;
import decaf4j.profile.ThreadDump;
import decaf4j.profile.ThreadDumps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The profiler's work in the background: finding the JVMs that run, watching one's threads, having one write its heap to
 * a file, and reading such files; and recording a JVM on a server. Whoever asks is answered on the thread that did the work.
 */
public final class ProfilerController {

    /**
     * How often a program's threads are looked at.
     */
    private static final long INTERVAL_MILLIS = 1000;

    private static final CpuUse.Use USE = new CpuUse.Use(Work.PROFILING.key(), null);

    /**
     * How long decaf4j waits, as it ends, for servers to stop recording. One that takes longer stops by itself later.
     */
    private static final long LAST_STOP_MILLIS = 8000;

    /**
     * The recordings that go on, of all windows, to be stopped when decaf4j ends.
     */
    private static final Set<RemoteRecording> RUNNING = ConcurrentHashMap.newKeySet();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(ProfilerController::stopAll, "profiler-stop"));
    }

    /**
     * Hears an answer, or why there is none.
     */
    public interface Answer<T> {

        void done(T result);

        void failed(String problem);
    }

    /**
     * Hears what a watched program's threads do.
     */
    public interface Watcher {

        void sampled(ThreadDump dump, long nanoTime);

        /**
         * The program can't be watched any longer, as when it has ended.
         */
        void ended(String problem);
    }

    /**
     * A program being watched, until it is closed.
     *
     * <p>Identity class: it is one watching, which is paused and ended.
     */
    public static final class Watch implements AutoCloseable {

        private volatile boolean paused;
        private volatile boolean closed;

        private Watch() {
        }

        public void pause(boolean newPaused) {
            paused = newPaused;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private interface Task<T> {

        T run() throws IOException;
    }

    public void processes(Answer<List<JavaProcess>> answer) {
        run("profiler-processes", answer, JavaProcess::list);
    }

    /**
     * Looks at the program's threads every second until the watch is closed or the program ends.
     */
    public Watch watch(JavaProcess process, Watcher watcher) {
        var watch = new Watch();
        CpuUse.start("profiler-threads-" + process.pid(), USE, () -> watch(process, watch, watcher));
        return watch;
    }

    private static void watch(JavaProcess process, Watch watch, Watcher watcher) {
        try {
            while (!watch.closed) {
                if (!watch.paused) {
                    var dump = process.threads(false);
                    if (!watch.closed) {
                        watcher.sampled(dump, System.nanoTime());
                    }
                }
                Thread.sleep(INTERVAL_MILLIS);
            }
        } catch (IOException e) {
            if (!watch.closed) {
                watcher.ended(problem(e));
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Looks at the program's threads once, with the {@code java.util.concurrent} locks they hold.
     */
    public void threads(JavaProcess process, Answer<ThreadDump> answer) {
        run("profiler-threads", answer, () -> process.threads(true));
    }

    /**
     * Reads the thread dumps in a text file.
     */
    public void readThreads(Path file, Answer<List<ThreadDump>> answer) {
        run("profiler-read", answer, () -> {
            // A log may have bytes that aren't UTF-8, which must not keep its dumps from being read.
            var dumps = ThreadDumps.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            if (dumps.isEmpty()) {
                throw new IOException("There is no thread dump in " + file.getFileName());
            }
            return dumps;
        });
    }

    /**
     * Has the program write its heap to {@code file}, after collecting its garbage.
     */
    public void dumpHeap(JavaProcess process, Path file, Answer<Path> answer) {
        run("profiler-heap-dump", answer, () -> {
            process.dumpHeap(file, true);
            return file;
        });
    }

    /**
     * Reads a heap dump, reporting how far it is, until it is done or {@code cancelled}: then nothing is answered.
     */
    public void openHeap(Path file, Progress progress, AtomicBoolean cancelled, Answer<HeapSnapshot> answer) {
        run("profiler-heap", answer, () -> HeapSnapshot.open(file, (step, fraction) -> {
            if (cancelled.get()) {
                throw new CancellationException();
            }
            progress.at(step, fraction);
        }));
    }

    /**
     * The JVMs that run on a server, which is remembered when it answers.
     */
    public void jvms(Server server, Answer<List<RemoteJvm>> answer) {
        run("profiler-servers", answer, () -> {
            var jvms = RemoteRecording.list(server);
            Servers.load().with(server).save();
            return jvms;
        });
    }

    /**
     * Has a JVM on a server record itself, for {@code limit} at the most.
     */
    public void record(Server server, RemoteJvm jvm, Duration limit, boolean allocations, Answer<RemoteRecording> answer) {
        run("profiler-record", answer, () -> {
            var recording = RemoteRecording.start(server, jvm, limit, allocations);
            RUNNING.add(recording);
            return recording;
        });
    }

    /**
     * Brings what was recorded so far into {@code file}, and reads it.
     */
    public void fetch(RemoteRecording recording, Path file, Answer<FlightRecording> answer) {
        run("profiler-fetch", answer, () -> {
            recording.fetch(file);
            return FlightRecording.read(file);
        });
    }

    /**
     * Ends a recording and clears it away on its server; {@code answer} gets it back.
     */
    public void stop(RemoteRecording recording, Answer<RemoteRecording> answer) {
        run("profiler-stop", answer, () -> {
            recording.stop();
            RUNNING.remove(recording);
            return recording;
        });
    }

    private static void stopAll() {
        var stopping = RUNNING.stream()
            .map(recording -> Thread.ofVirtual().start(() -> {
                try {
                    recording.stop();
                } catch (IOException _) {
                    // It ends by itself when its time is over.
                }
            }))
            .toList();
        var end = System.currentTimeMillis() + LAST_STOP_MILLIS;
        try {
            for (var each : stopping) {
                each.join(Math.max(1, end - System.currentTimeMillis()));
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    public void readRecording(Path file, Answer<FlightRecording> answer) {
        run("profiler-recording", answer, () -> FlightRecording.read(file));
    }

    private static <T> void run(String name, Answer<T> answer, Task<T> task) {
        CpuUse.start(name, USE, () -> {
            T result;
            try {
                result = task.run();
            } catch (CancellationException _) {
                return;
            } catch (OutOfMemoryError _) {
                answer.failed("There is not enough memory for this");
                return;
            } catch (IOException | RuntimeException e) {
                answer.failed(problem(e));
                return;
            }
            answer.done(result);
        });
    }

    private static String problem(Exception e) {
        return (e.getMessage() == null) ? e.getClass().getSimpleName() : e.getMessage();
    }
}
