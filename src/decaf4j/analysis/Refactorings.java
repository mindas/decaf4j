package decaf4j.analysis;

import com.google.common.collect.HashMultiset;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

/**
 * What the refactorings share: finding the errors a refactoring would bring in.
 */
final class Refactorings {

    private Refactorings() {
    }

    /**
     * The errors javac finds in the changed files after {@code changes} that it did not find in them before, in
     * {@code before}, each as the file's name, its line and javac's message's first line. Messages are compared after
     * {@code same} makes an old message and a new one alike (a renamed name named in an error that was there before).
     */
    static List<String> newErrors(JavaAnalyzer analyzer,
                                  JavaAnalyzer.Batch before,
                                  Map<Path, String> unsaved,
                                  List<Refactoring.FileChange> changes,
                                  UnaryOperator<String> same,
                                  BooleanSupplier cancelled) throws IOException {
        if (changes.isEmpty()) {
            return List.of();
        }
        var texts = new LinkedHashMap<Path, String>();
        var hidden = new HashSet<Path>();
        var others = new HashMap<>(unsaved);
        for (var change : changes) {
            texts.put(change.target(), change.after());
            others.remove(change.file());
            if (change.movedTo() != null) {
                hidden.add(change.file());
            }
        }
        var after = analyzer.analyseTogether(texts, others, hidden, cancelled);
        var found = new ArrayList<String>();
        for (var change : changes) {
            var old = HashMultiset.<String>create();
            if (before.unit(change.file()) != null) {
                for (var error : before.errors(change.file())) {
                    old.add(same.apply(message(error)));
                }
            }
            for (var error : after.errors(change.target())) {
                if (!old.remove(same.apply(message(error)))) {
                    found.add(change.target().getFileName() + ":" + firstLine(error));
                }
            }
        }
        return found;
    }

    /**
     * An error without the line it is on, which a refactoring may move.
     */
    private static String message(String error) {
        return firstLine(error.substring(error.indexOf(": ") + 2));
    }

    private static String firstLine(String text) {
        var end = text.indexOf('\n');
        return (end < 0) ? text : text.substring(0, end);
    }
}
