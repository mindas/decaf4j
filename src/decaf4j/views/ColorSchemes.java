package decaf4j.views;

import decaf4j.models.ConfigFolder;
import decaf4j.models.JsonData;
import decaf4j.views.ColorScheme.Key;
import java.awt.Color;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * The colour schemes there are: those that come with decaf4j, and the user's own, each kept in a JSON file of its own
 * in the {@code color-schemes} folder of the config folder:
 *
 * <pre>
 * {
 *   "version": 1,
 *   "name": "My Dark",
 *   "basedOn": "Dark",
 *   "colors": {
 *     "editor.background": "#212020",
 *     …
 *   }
 * }
 * </pre>
 *
 * A colour that is missing, or is not {@code #RRGGBB}, is taken from the built-in scheme named by {@code basedOn}, so a
 * file written by hand needs only the colours it changes. A file that cannot be read is left out, and said so in
 * {@link #problems()}.
 *
 * <p>The built-in schemes are decaf4j's own palettes, which no other product's scheme matches: every colour but pure
 * white and black has a slight warm tint (red three steps up, green one, blue two down), and a colour added to them
 * gets it too.
 */
final class ColorSchemes {

    static final int VERSION = 1;

    static final ColorScheme DARK = builtIn("Dark", Map.ofEntries(
        Map.entry(Key.BACKGROUND, 0x212020),
        Map.entry(Key.TEXT, 0xBFBFC2),
        Map.entry(Key.CURRENT_LINE, 0x29292C),
        Map.entry(Key.SELECTION, 0x244381),
        Map.entry(Key.SEARCH_MATCH, 0x355A3B),
        Map.entry(Key.BRACKET_MATCH, 0x3E524B),
        Map.entry(Key.BRACKET_UNMATCHED, 0x713534),
        Map.entry(Key.ERROR_UNDERLINE, 0xFA5562),
        Map.entry(Key.WARNING_UNDERLINE, 0xE3B14E),
        Map.entry(Key.CARET, 0xD1D1D4),
        Map.entry(Key.FLASH, 0x305038),
        Map.entry(Key.LINK, 0x59A9F3),
        Map.entry(Key.KEYWORD, 0xD28F6B),
        Map.entry(Key.TYPE, 0x72B0BB),
        Map.entry(Key.METHOD, 0x59A9F3),
        Map.entry(Key.STRING, 0x6DAC71),
        Map.entry(Key.NUMBER, 0x2DADB6),
        Map.entry(Key.COMMENT, 0x7D7F83),
        Map.entry(Key.DOC_COMMENT, 0x628369),
        Map.entry(Key.ANNOTATION, 0xB6AF5E),
        Map.entry(Key.LINE_NUMBER, 0x4E5157),
        Map.entry(Key.CURRENT_LINE_NUMBER, 0xA4A4A9),
        Map.entry(Key.GUTTER_SEPARATOR, 0x2E2E2E),
        Map.entry(Key.BLAME_OLD, 0x5F6269),
        Map.entry(Key.BLAME_NEW, 0xE3C383),
        Map.entry(Key.IMPLEMENTED, 0x62B963),
        Map.entry(Key.IMPLEMENTING, 0xE8796B),
        Map.entry(Key.BREAKPOINT, 0xDE5D5A),
        Map.entry(Key.BREAKPOINT_LINE, 0x3E2623),
        Map.entry(Key.EXECUTION_LINE, 0x304464),
        Map.entry(Key.EXECUTION_ARROW, 0x59A9F3),
        Map.entry(Key.CONSOLE_ERROR, 0xFA5562),
        Map.entry(Key.CONSOLE_INPUT, 0x6DAC71),
        Map.entry(Key.CONSOLE_SYSTEM, 0x7D7F83),
        Map.entry(Key.TERMINAL_BLACK, 0x3D3B3A),
        Map.entry(Key.TERMINAL_RED, 0xE36158),
        Map.entry(Key.TERMINAL_GREEN, 0x70B16C),
        Map.entry(Key.TERMINAL_YELLOW, 0xD9B458),
        Map.entry(Key.TERMINAL_BLUE, 0x5D9CE6),
        Map.entry(Key.TERMINAL_MAGENTA, 0xC37CCE),
        Map.entry(Key.TERMINAL_CYAN, 0x50B6BC),
        Map.entry(Key.TERMINAL_WHITE, 0xBFBDBC),
        Map.entry(Key.TERMINAL_BRIGHT_BLACK, 0x717171),
        Map.entry(Key.TERMINAL_BRIGHT_RED, 0xF58278),
        Map.entry(Key.TERMINAL_BRIGHT_GREEN, 0x92CC88),
        Map.entry(Key.TERMINAL_BRIGHT_YELLOW, 0xF1D378),
        Map.entry(Key.TERMINAL_BRIGHT_BLUE, 0x85B7F3),
        Map.entry(Key.TERMINAL_BRIGHT_MAGENTA, 0xDCA1E4),
        Map.entry(Key.TERMINAL_BRIGHT_CYAN, 0x7CD3D6),
        Map.entry(Key.TERMINAL_BRIGHT_WHITE, 0xEFEDEC),
        Map.entry(Key.INSERTED, 0x2C4534),
        Map.entry(Key.INSERTED_STRONG, 0x427452),
        Map.entry(Key.DELETED, 0x3F4042),
        Map.entry(Key.DELETED_STRONG, 0x65676B),
        Map.entry(Key.MODIFIED, 0x2D3D53),
        Map.entry(Key.MODIFIED_STRONG, 0x476798),
        Map.entry(Key.CONFLICT, 0x583538),
        Map.entry(Key.CONFLICT_STRONG, 0x8D4D53),
        Map.entry(Key.FILE_MODIFIED, 0x6B98B9),
        Map.entry(Key.FILE_ADDED, 0x659853),
        Map.entry(Key.FILE_DELETED, 0x7D7F83),
        Map.entry(Key.FILE_UNTRACKED, 0xD46858),
        Map.entry(Key.FILE_CONFLICTED, 0xFA5562),
        Map.entry(Key.FILE_IGNORED, 0x9E9B38)
    ));

    static final ColorScheme LIGHT = builtIn("Light", Map.ofEntries(
        Map.entry(Key.BACKGROUND, 0xFFFFFF),
        Map.entry(Key.TEXT, 0x222426),
        Map.entry(Key.CURRENT_LINE, 0xF6F6F6),
        Map.entry(Key.SELECTION, 0xBFD7F5),
        Map.entry(Key.SEARCH_MATCH, 0xF5E38A),
        Map.entry(Key.BRACKET_MATCH, 0x9CCDCA),
        Map.entry(Key.BRACKET_UNMATCHED, 0xF7B7BA),
        Map.entry(Key.ERROR_UNDERLINE, 0xD6302D),
        Map.entry(Key.WARNING_UNDERLINE, 0xC38B00),
        Map.entry(Key.CARET, 0x000000),
        Map.entry(Key.FLASH, 0xD0F0D4),
        Map.entry(Key.LINK, 0x1D60D4),
        Map.entry(Key.KEYWORD, 0x0334B1),
        Map.entry(Key.TYPE, 0x036378),
        Map.entry(Key.METHOD, 0x7D3F9B),
        Map.entry(Key.STRING, 0x097E15),
        Map.entry(Key.NUMBER, 0x1A51E9),
        Map.entry(Key.COMMENT, 0x8F8D8A),
        Map.entry(Key.DOC_COMMENT, 0x617E61),
        Map.entry(Key.ANNOTATION, 0xA1890B),
        Map.entry(Key.LINE_NUMBER, 0xB0B2B6),
        Map.entry(Key.CURRENT_LINE_NUMBER, 0x505255),
        Map.entry(Key.GUTTER_SEPARATOR, 0xEEEDEE),
        Map.entry(Key.BLAME_OLD, 0xB3B5B8),
        Map.entry(Key.BLAME_NEW, 0xAB7508),
        Map.entry(Key.IMPLEMENTED, 0x238B3A),
        Map.entry(Key.IMPLEMENTING, 0xDE3C49),
        Map.entry(Key.BREAKPOINT, 0xE85863),
        Map.entry(Key.BREAKPOINT_LINE, 0xFDE4E1),
        Map.entry(Key.EXECUTION_LINE, 0xD8E5F9),
        Map.entry(Key.EXECUTION_ARROW, 0x3875EE),
        Map.entry(Key.CONSOLE_ERROR, 0xD6302D),
        Map.entry(Key.CONSOLE_INPUT, 0x097E15),
        Map.entry(Key.CONSOLE_SYSTEM, 0x848692),
        Map.entry(Key.TERMINAL_BLACK, 0x2D2B2A),
        Map.entry(Key.TERMINAL_RED, 0xC53C31),
        Map.entry(Key.TERMINAL_GREEN, 0x3D8B3A),
        Map.entry(Key.TERMINAL_YELLOW, 0x9D7500),
        Map.entry(Key.TERMINAL_BLUE, 0x2E64C2),
        Map.entry(Key.TERMINAL_MAGENTA, 0x9E46A6),
        Map.entry(Key.TERMINAL_CYAN, 0x22888E),
        Map.entry(Key.TERMINAL_WHITE, 0xB8B6B6),
        Map.entry(Key.TERMINAL_BRIGHT_BLACK, 0x6D6D6E),
        Map.entry(Key.TERMINAL_BRIGHT_RED, 0xE35549),
        Map.entry(Key.TERMINAL_BRIGHT_GREEN, 0x50A74E),
        Map.entry(Key.TERMINAL_BRIGHT_YELLOW, 0xBB910C),
        Map.entry(Key.TERMINAL_BRIGHT_BLUE, 0x4881DE),
        Map.entry(Key.TERMINAL_BRIGHT_MAGENTA, 0xBB63C4),
        Map.entry(Key.TERMINAL_BRIGHT_CYAN, 0x31A4AB),
        Map.entry(Key.TERMINAL_BRIGHT_WHITE, 0xE9E7E6),
        Map.entry(Key.INSERTED, 0xE6F8E4),
        Map.entry(Key.INSERTED_STRONG, 0xADDFB1),
        Map.entry(Key.DELETED, 0xF0EFEE),
        Map.entry(Key.DELETED_STRONG, 0xCCCCCD),
        Map.entry(Key.MODIFIED, 0xE4ECFA),
        Map.entry(Key.MODIFIED_STRONG, 0xABC5F3),
        Map.entry(Key.CONFLICT, 0xFEE5E4),
        Map.entry(Key.CONFLICT_STRONG, 0xF3AAAF),
        Map.entry(Key.FILE_MODIFIED, 0x03339E),
        Map.entry(Key.FILE_ADDED, 0x097E15),
        Map.entry(Key.FILE_DELETED, 0x6F717C),
        Map.entry(Key.FILE_UNTRACKED, 0x9C3400),
        Map.entry(Key.FILE_CONFLICTED, 0xD40100),
        Map.entry(Key.FILE_IGNORED, 0x838100)
    ));

    static final ColorScheme HIGH_CONTRAST = builtIn("High Contrast", Map.ofEntries(
        Map.entry(Key.BACKGROUND, 0x000000),
        Map.entry(Key.TEXT, 0xFFFFFF),
        Map.entry(Key.CURRENT_LINE, 0x1D1B18),
        Map.entry(Key.SELECTION, 0x2250B6),
        Map.entry(Key.SEARCH_MATCH, 0x6E5C00),
        Map.entry(Key.BRACKET_MATCH, 0x036168),
        Map.entry(Key.BRACKET_UNMATCHED, 0x9D0100),
        Map.entry(Key.ERROR_UNDERLINE, 0xFF0100),
        Map.entry(Key.WARNING_UNDERLINE, 0xFFD100),
        Map.entry(Key.CARET, 0xFFFFFF),
        Map.entry(Key.FLASH, 0x035128),
        Map.entry(Key.LINK, 0x40B9FD),
        Map.entry(Key.KEYWORD, 0xFF9F3B),
        Map.entry(Key.TYPE, 0x52E1DE),
        Map.entry(Key.METHOD, 0x7FC5FD),
        Map.entry(Key.STRING, 0x82E17D),
        Map.entry(Key.NUMBER, 0xFFDA64),
        Map.entry(Key.COMMENT, 0xABA9A6),
        Map.entry(Key.DOC_COMMENT, 0xA2D09D),
        Map.entry(Key.ANNOTATION, 0xE9D95A),
        Map.entry(Key.LINE_NUMBER, 0x8F8D8A),
        Map.entry(Key.CURRENT_LINE_NUMBER, 0xFFFFFF),
        Map.entry(Key.GUTTER_SEPARATOR, 0x504E4B),
        Map.entry(Key.BLAME_OLD, 0x8F8D8A),
        Map.entry(Key.BLAME_NEW, 0xFFDA64),
        Map.entry(Key.IMPLEMENTED, 0x4FFF78),
        Map.entry(Key.IMPLEMENTING, 0xFF716E),
        Map.entry(Key.BREAKPOINT, 0xFF4E4B),
        Map.entry(Key.BREAKPOINT_LINE, 0x4D100D),
        Map.entry(Key.EXECUTION_LINE, 0x123069),
        Map.entry(Key.EXECUTION_ARROW, 0x40B9FD),
        Map.entry(Key.CONSOLE_ERROR, 0xFF5D5A),
        Map.entry(Key.CONSOLE_INPUT, 0x82E17D),
        Map.entry(Key.CONSOLE_SYSTEM, 0xABA9A6),
        Map.entry(Key.TERMINAL_BLACK, 0x000000),
        Map.entry(Key.TERMINAL_RED, 0xFF5D5A),
        Map.entry(Key.TERMINAL_GREEN, 0x5FE75A),
        Map.entry(Key.TERMINAL_YELLOW, 0xFFE24B),
        Map.entry(Key.TERMINAL_BLUE, 0x6FA9FD),
        Map.entry(Key.TERMINAL_MAGENTA, 0xF37DFD),
        Map.entry(Key.TERMINAL_CYAN, 0x50E9EE),
        Map.entry(Key.TERMINAL_WHITE, 0xDBD9D6),
        Map.entry(Key.TERMINAL_BRIGHT_BLACK, 0x8F8D8A),
        Map.entry(Key.TERMINAL_BRIGHT_RED, 0xFF8B88),
        Map.entry(Key.TERMINAL_BRIGHT_GREEN, 0x8FFF8A),
        Map.entry(Key.TERMINAL_BRIGHT_YELLOW, 0xFFF18A),
        Map.entry(Key.TERMINAL_BRIGHT_BLUE, 0x9FC5FD),
        Map.entry(Key.TERMINAL_BRIGHT_MAGENTA, 0xFAA9FD),
        Map.entry(Key.TERMINAL_BRIGHT_CYAN, 0x8FF6F8),
        Map.entry(Key.TERMINAL_BRIGHT_WHITE, 0xFFFFFF),
        Map.entry(Key.INSERTED, 0x10411E),
        Map.entry(Key.INSERTED_STRONG, 0x1D813E),
        Map.entry(Key.DELETED, 0x363431),
        Map.entry(Key.DELETED_STRONG, 0x6E6C69),
        Map.entry(Key.MODIFIED, 0x132B53),
        Map.entry(Key.MODIFIED_STRONG, 0x2758A6),
        Map.entry(Key.CONFLICT, 0x5D151E),
        Map.entry(Key.CONFLICT_STRONG, 0xAB293E),
        Map.entry(Key.FILE_MODIFIED, 0x83B1FD),
        Map.entry(Key.FILE_ADDED, 0x82E17D),
        Map.entry(Key.FILE_DELETED, 0xA3A19E),
        Map.entry(Key.FILE_UNTRACKED, 0xFF9A64),
        Map.entry(Key.FILE_CONFLICTED, 0xFF514E),
        Map.entry(Key.FILE_IGNORED, 0xDBD95E)
    ));

    static final List<ColorScheme> BUILT_IN = List.of(DARK, LIGHT, HIGH_CONTRAST);

    private final Path folder;

    /**
     * The file each of the user's schemes was read from or written to, by name.
     */
    private final Map<String, Path> files = new LinkedHashMap<>();
    private final List<String> problems = new ArrayList<>();

    ColorSchemes(Path folder) {
        this.folder = folder;
    }

    /**
     * The schemes in the config folder.
     */
    static ColorSchemes standard() {
        return new ColorSchemes(ConfigFolder.of("color-schemes"));
    }

    Path folder() {
        return folder;
    }

    /**
     * The built-in schemes, then the user's own by name, read again from their files.
     */
    List<ColorScheme> all() {
        files.clear();
        problems.clear();
        var own = new ArrayList<ColorScheme>();
        if (Files.isDirectory(folder)) {
            try (var listing = Files.list(folder)) {
                for (var file : listing.filter(path -> path.getFileName().toString().endsWith(".json")).sorted().toList()) {
                    var scheme = read(file);
                    if (scheme != null) {
                        files.put(scheme.name(), file);
                        own.add(scheme);
                    }
                }
            } catch (IOException e) {
                problems.add("The colour schemes in " + folder + " cannot be listed: " + e.getMessage());
            }
        }
        own.sort(Comparator.comparing(ColorScheme::name, String.CASE_INSENSITIVE_ORDER));
        var all = new ArrayList<ColorScheme>(BUILT_IN);
        all.addAll(own);
        return all;
    }

    /**
     * What could not be read the last time {@link #all()} was called, one line each.
     */
    List<String> problems() {
        return List.copyOf(problems);
    }

    /**
     * The scheme of that name, or null when there is none.
     */
    ColorScheme named(String name) {
        for (var scheme : all()) {
            if (scheme.name().equals(name)) {
                return scheme;
            }
        }
        return null;
    }

    /**
     * Writes one of the user's schemes into its file: the one it was read from, or a new one named after it.
     */
    void save(ColorScheme scheme) throws IOException {
        if (scheme.builtIn()) {
            throw new IllegalArgumentException(scheme.name() + " comes with decaf4j and cannot be changed");
        }
        var file = files.get(scheme.name());
        if (file == null) {
            file = newFile(scheme.name());
        }
        JsonData.write(file, toJson(scheme));
        files.put(scheme.name(), file);
    }

    /**
     * Removes one of the user's schemes.
     */
    void delete(ColorScheme scheme) throws IOException {
        var file = files.remove(scheme.name());
        if (file != null) {
            Files.deleteIfExists(file);
        }
    }

    static JsonObject toJson(ColorScheme scheme) {
        var colors = new LinkedHashMap<String, JsonValue>();
        for (var key : Key.values()) {
            colors.put(key.id(), JsonString.of(ColorScheme.hex(scheme.color(key))));
        }
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("name", JsonString.of(scheme.name()));
        json.put("basedOn", JsonString.of(scheme.isDark() ? DARK.name() : LIGHT.name()));
        json.put("colors", JsonObject.of(colors));
        return JsonData.object(json);
    }

    /**
     * The scheme a file holds; {@code fallbackName} names it when the file does not.
     */
    static ColorScheme fromJson(JsonValue json, String fallbackName) {
        var name = JsonData.string(json, "name", "").strip();
        if (name.isEmpty()) {
            name = fallbackName;
        }
        var base = DARK;
        var basedOn = JsonData.string(json, "basedOn", DARK.name());
        for (var each : BUILT_IN) {
            if (each.name().equalsIgnoreCase(basedOn)) {
                base = each;
            }
        }
        var colors = JsonData.member(json, "colors");
        var map = new EnumMap<Key, Color>(Key.class);
        for (var key : Key.values()) {
            var color = ColorScheme.parseHex(JsonData.string(colors, key.id(), null));
            map.put(key, (color != null) ? color : base.color(key));
        }
        return ColorScheme.of(name, false, map);
    }

    private ColorScheme read(Path file) {
        var stem = file.getFileName().toString().replaceFirst("\\.json$", "");
        try {
            var scheme = fromJson(JsonData.read(file), stem);
            for (var each : BUILT_IN) {
                if (each.name().equalsIgnoreCase(scheme.name())) {
                    problems.add(file.getFileName() + " is left out: " + scheme.name() + " is the name of a built-in scheme");
                    return null;
                }
            }
            if (files.containsKey(scheme.name())) {
                problems.add(file.getFileName() + " is left out: " + files.get(scheme.name()).getFileName() + " has its name");
                return null;
            }
            return scheme;
        } catch (IOException e) {
            problems.add(e.getMessage());
            return null;
        }
    }

    private Path newFile(String name) {
        var stem = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (stem.isEmpty()) {
            stem = "scheme";
        }
        var file = folder.resolve(stem + ".json");
        for (var n = 2; Files.exists(file); n++) {
            file = folder.resolve(stem + "-" + n + ".json");
        }
        return file;
    }

    private static ColorScheme builtIn(String name, Map<Key, Integer> rgb) {
        var colors = new EnumMap<Key, Color>(Key.class);
        for (var entry : rgb.entrySet()) {
            colors.put(entry.getKey(), new Color(entry.getValue()));
        }
        return ColorScheme.of(name, true, colors);
    }
}
