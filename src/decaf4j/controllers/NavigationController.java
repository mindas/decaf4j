package decaf4j.controllers;

import decaf4j.analysis.Declaration;
import decaf4j.models.Location;
import decaf4j.models.Pos;
import decaf4j.models.ProjectFiles;
import decaf4j.navigation.ClassSearch;
import decaf4j.navigation.LibraryIndex;
import decaf4j.navigation.Resolver;
import decaf4j.navigation.SourceFile;
import decaf4j.navigation.SymbolIndex;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Go to declaration, Go to Class and the places Find in Files finds, and the back and forward history they leave
 * behind. The window it works in is reached through {@link Workbench}, so this class knows nothing about Swing.
 */
public final class NavigationController {

    /**
     * What navigation needs from the window.
     */
    public interface Workbench {

        /**
         * Opens the file, if it is not open, and puts the caret at the position.
         */
        void show(Location location);

        /**
         * The active file and its caret, or null when no file is open.
         */
        Location currentLocation();

        void showMessage(String text);
    }

    /**
     * Lets the user pick one of several declarations, and calls {@code chosen} with it.
     */
    @FunctionalInterface
    public interface Chooser {
        void choose(String name, List<Resolver.Target> targets, Consumer<Resolver.Target> chosen);
    }

    private final Resolver resolver;
    private final SymbolIndex index;
    private final Supplier<LibraryIndex> libraries;
    private final Workbench workbench;
    private final Deque<Location> backStack = new ArrayDeque<>();
    private final Deque<Location> forwardStack = new ArrayDeque<>();

    public NavigationController(SymbolIndex index, Supplier<LibraryIndex> libraries, Workbench workbench) {
        this.resolver = new Resolver(index, libraries);
        this.index = index;
        this.libraries = libraries;
        this.workbench = workbench;
    }

    /**
     * The classes Go to Class searches: the project's, with their paths relative to {@code root}, and with
     * {@code withLibraries} those of the libraries and the JDK too.
     */
    public List<ClassSearch.Entry> classes(Path root, boolean withLibraries) {
        return ClassSearch.entries(root, index.classes(), withLibraries ? libraries.get() : null);
    }

    /**
     * The files Go to File searches: the project's, with their folders relative to {@code root}, with
     * {@code withIgnored} those of the folders the project tree leaves out too, and with {@code withWorktrees} those of
     * the git worktrees inside it. Stops early when {@code cancelled} says so.
     */
    public List<ClassSearch.Entry> files(Path root, boolean withIgnored, boolean withWorktrees, BooleanSupplier cancelled)
            throws IOException {
        return ClassSearch.files(root, ProjectFiles.list(root, withIgnored, withWorktrees, cancelled));
    }

    /**
     * Opens a class Go to Class found, at its name, remembering where the caret was for going back.
     */
    public void goToClass(ClassSearch.Entry entry) {
        Location target;
        switch (entry) {
            case ClassSearch.ProjectClass(var symbol, _) -> {
                target = new Location(symbol.file(), new Pos(symbol.line(), symbol.column()));
            }
            case ClassSearch.ProjectFile(var file, _, _) -> {
                target = new Location(file, new Pos(0, 0));
            }
            case ClassSearch.LibraryClass(var type, _) -> {
                try {
                    target = libraries.get().location(type);
                } catch (IOException e) {
                    workbench.showMessage("Cannot open " + type.qualifiedName() + ": " + e.getMessage());
                    return;
                }
            }
        }
        goTo(target);
    }

    /**
     * Opens a place found elsewhere, such as by Find in Files, remembering where the caret was for going back.
     */
    public void goTo(Location target) {
        var origin = workbench.currentLocation();
        if (origin == null) {
            workbench.show(target);
        } else {
            go(origin, target);
        }
    }

    /**
     * Tells whether the name at a position has a declaration to go to.
     */
    public boolean canNavigate(SourceFile file, Pos pos) {
        var result = resolver.resolve(file, pos);
        return (result != null) && !result.targets().isEmpty();
    }

    /**
     * Goes to the declaration of the name at {@code pos}, remembering {@code caret} for going back. When several
     * declarations match, {@code chooser} picks one.
     */
    public void goToDeclaration(SourceFile file, Pos pos, Pos caret, Chooser chooser) {
        var result = resolver.resolve(file, pos);
        if (result == null) {
            workbench.showMessage("There is no name here to go to");
            return;
        }
        if (result.atDeclaration()) {
            workbench.showMessage(result.name() + " is declared here");
            return;
        }
        if (result.targets().isEmpty()) {
            workbench.showMessage((result.note() != null) ? result.note() : "No declaration found for " + result.name());
            return;
        }
        var origin = new Location(file.path(), caret);
        if (result.targets().size() == 1) {
            go(origin, result.targets().getFirst().location());
            return;
        }
        chooser.choose(result.name(), result.targets(), target -> go(origin, target.location()));
    }

    /**
     * Goes to a declaration javac resolved a name to, remembering {@code origin} for going back: one in a source file,
     * at its name; one in a library or the JDK, in its type's file out of the sources jar (or the type's outline), at
     * the member's name. A method's overloads are not told apart there: it goes to the first with the name.
     */
    public void goTo(Declaration declaration, Location origin) {
        switch (declaration) {
            case Declaration.InSource(var file, var pos, _) -> go(origin, new Location(file, pos));
            case Declaration.InLibrary(var typeName, var member, var description) -> {
                var type = libraries.get().type(typeName);
                if (type == null) {
                    workbench.showMessage(description + ": " + typeName + " is not in the libraries decaf4j has indexed");
                    return;
                }
                Location location;
                try {
                    location = libraries.get().location(type);
                } catch (IOException e) {
                    workbench.showMessage("Cannot open " + typeName + ": " + e.getMessage());
                    return;
                }
                if (member != null) {
                    var members = libraries.get().members(location.file(), member);
                    if (!members.isEmpty()) {
                        var symbol = members.getFirst();
                        location = new Location(location.file(), new Pos(symbol.line(), symbol.column()));
                    }
                }
                go(origin, location);
            }
        }
    }

    public void back() {
        step(backStack, forwardStack);
    }

    public void forward() {
        step(forwardStack, backStack);
    }

    private void go(Location origin, Location target) {
        backStack.push(origin);
        forwardStack.clear();
        workbench.show(target);
    }

    private void step(Deque<Location> from, Deque<Location> to) {
        if (from.isEmpty()) {
            return;
        }
        var current = workbench.currentLocation();
        if (current != null) {
            to.push(current);
        }
        workbench.show(from.pop());
    }
}
