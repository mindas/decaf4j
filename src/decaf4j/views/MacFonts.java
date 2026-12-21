package decaf4j.views;

import decaf4j.models.CacheFolder;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/**
 * Makes the fonts that come with decaf4j fonts of macOS, for decaf4j's process only. Java lends a font a system font's
 * glyphs for the letters it lacks only when macOS knows the font: one Java reads from a file itself, as it does the
 * bundled Roboto, lends nothing, so the symbols macOS writes keys with (⌘ ⇧ ⌥ ⌃ and arrows) and letters of other
 * scripts are drawn as boxes. So each face is written to the cache and registered with Core Text for the process, which
 * nothing else sees and which ends with it, before Java first lists the fonts. Where that cannot be done, the faces are
 * left to {@link Fonts} to register with Java, as on other systems.
 */
final class MacFonts {

    private static final String CORE_FOUNDATION = "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";
    private static final String CORE_TEXT = "/System/Library/Frameworks/CoreText.framework/CoreText";

    /**
     * {@code kCTFontManagerScopeProcess}: the fonts are this process's, until it ends.
     */
    private static final int SCOPE_PROCESS = 1;

    private MacFonts() {
    }

    /**
     * Registers the faces, which are paths under {@code folder} among the resources, with macOS; does nothing on other
     * systems. Must be called before Java lists the fonts, that is before AWT starts. Returns whether it registered
     * them all.
     */
    @SuppressWarnings("restricted")
    static boolean register(String folder, List<String> faces) {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("mac")) {
            return false;
        }
        try {
            var linker = Linker.nativeLinker();
            var coreFoundation = SymbolLookup.libraryLookup(CORE_FOUNDATION, Arena.global());
            var coreText = SymbolLookup.libraryLookup(CORE_TEXT, Arena.global());
            var createUrl = function(linker, coreFoundation, "CFURLCreateFromFileSystemRepresentation", FunctionDescriptor.of(
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_BOOLEAN
            ));
            var release = function(linker, coreFoundation, "CFRelease", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            var registerUrl = function(linker, coreText, "CTFontManagerRegisterFontsForURL", FunctionDescriptor.of(
                ValueLayout.JAVA_BOOLEAN, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS
            ));
            var all = true;
            for (var face : faces) {
                var file = cached(folder, face);
                if (file == null) {
                    all = false;
                    continue;
                }
                try (var arena = Arena.ofConfined()) {
                    var bytes = file.toString().getBytes(StandardCharsets.UTF_8);
                    var path = arena.allocateFrom(ValueLayout.JAVA_BYTE, bytes);
                    var url = (MemorySegment) createUrl.invokeExact(MemorySegment.NULL, path, (long) bytes.length, false);
                    if (url.equals(MemorySegment.NULL)) {
                        all = false;
                        continue;
                    }
                    all &= (boolean) registerUrl.invokeExact(url, SCOPE_PROCESS, MemorySegment.NULL);
                    release.invokeExact(url);
                }
            }
            return all;
        } catch (Throwable e) {
            // No Core Text, or no native access: the faces are registered with Java, as before.
            return false;
        }
    }

    /**
     * The face written to the cache, as it is among the resources; null when it cannot be.
     */
    private static Path cached(String folder, String face) {
        try (var in = MacFonts.class.getResourceAsStream(folder + face)) {
            if (in == null) {
                return null;
            }
            var bytes = in.readAllBytes();
            var file = CacheFolder.of("fonts").resolve(face);
            if (Files.isRegularFile(file) && (Files.size(file) == bytes.length)) {
                return file;
            }
            Files.createDirectories(file.getParent());
            // Written beside it and moved, so another decaf4j starting at once never registers half a file.
            var part = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".part");
            Files.write(part, bytes);
            Files.move(part, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return file;
        } catch (IOException e) {
            return null;
        }
    }

    @SuppressWarnings("restricted")
    private static MethodHandle function(Linker linker, SymbolLookup library, String name, FunctionDescriptor descriptor) {
        var symbol = library.find(name).orElseThrow(() -> new UnsupportedOperationException("macOS has no " + name));
        return linker.downcallHandle(symbol, descriptor);
    }
}
