package decaf4j.profile;

/**
 * Hears how far reading a heap dump has come, on the thread that reads it, and may stop it by throwing
 * {@link java.util.concurrent.CancellationException}.
 */
@FunctionalInterface
public interface Progress {

    /**
     * @param step      what is being done, in a few words
     * @param fraction  how much of the whole is done, from 0 to 1
     */
    void at(String step, double fraction);
}
