package decaf4j.models;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * The IDE's own settings, the same whatever project is open, kept in {@code settings.json} in the config folder:
 *
 * <pre>
 * {
 *   "version": 1,
 *   "interface": {
 *     "font": {
 *       "family": "Roboto",
 *       "size": 14
 *     }
 *   },
 *   "editor": {
 *     "colorScheme": "Dark",
 *     "font": {
 *       "family": "Roboto Mono",
 *       "size": 14
 *     },
 *     "preview": true
 *   },
 *   "keymap": {
 *     "run.stop": ["ctrl F2", "meta F2"],
 *     "git.fetch": ["ctrl alt F"]
 *   },
 *   "codeStyle": {
 *     "java": {"continuationIndent": 4},
 *     "imports": {"classCountForStar": 99, ...}
 *   }
 * }
 * </pre>
 *
 * The interface font is the font of menus, trees, lists, buttons and the rest of the window; the editor font that of
 * the editor and of the panes drawn like it, such as the console. A font is a family and a size in points; a family
 * that is not installed is drawn in the default one. {@code colorScheme} is the name of the editor's colour scheme: a
 * built-in one or one of the user's own.
 * {@code keymap} gives actions, by name, keys other than their defaults, written as {@code KeyStroke.getKeyStroke}
 * reads them; an empty list takes all of an action's keys away. Actions not named keep their defaults.
 * {@code codeStyle} is how Reformat Code lays Java out ({@link JavaCodeStyle}, only the settings that are not the
 * defaults) and how Optimize Imports orders imports ({@link ImportStyle}). {@code terminal} holds
 * {@code "reopenTabs": false} when a project's terminal tabs are not to be opened again with it ({@link Terminals}), and
 * {@code "agentsInEditor": false} when agents' terminals open in the Terminal tool window rather than among the editor's
 * tabs.
 * {@code system} holds {@code "confirmExit": false} when decaf4j ends without asking first, and
 * {@code "reopenProjects": "last"} or {@code "none"} when it starts with only the project used last of those open when it
 * ended, or with none ({@link ReopenProjects}).
 * {@code background} turns kinds of background work ({@link Work}) off in every project, by their keys
 * ({@code "gitStatus": false}), unless a project's settings turn them on; only the work turned off is written.
 * {@code preview} says an HTML or Markdown file opens showing its page rather than its source: the user's last choice
 * between the two in any such file's tab, which the next file shown takes. {@code foldImports} is false in
 * {@code editor} when a Java file opens with its imports shown rather than folded, and {@code documentationOnHover} and
 * {@code parametersAsTyped} there when those are not to show by themselves ({@link CodeInsight}). {@code localHistory}
 * holds {@code "days"}, how long local history is kept when not the default.
 */
public value record IdeSettings(String colorScheme,
                                Map<String, List<String>> keymap,
                                FontChoice interfaceFont,
                                FontChoice editorFont,
                                JavaCodeStyle javaStyle,
                                ImportStyle importStyle,
                                boolean reopenTerminals,
                                boolean agentsInEditor,
                                boolean confirmExit,
                                ReopenProjects reopenProjects,
                                boolean preview,
                                boolean foldImports,
                                Set<Work> workOff,
                                CodeInsight insight,
                                int historyDays) {

    public static final int VERSION = 1;

    public static final FontChoice DEFAULT_INTERFACE_FONT = new FontChoice("Roboto", 14);

    public static final FontChoice DEFAULT_EDITOR_FONT = new FontChoice("Roboto Mono", 14);

    /**
     * How long local history is kept unless the settings say otherwise.
     */
    public static final int DEFAULT_HISTORY_DAYS = 7;

    public static final int MAX_HISTORY_DAYS = 365;

    public static final IdeSettings DEFAULT = new IdeSettings(
        "Dark",
        Map.of(),
        DEFAULT_INTERFACE_FONT,
        DEFAULT_EDITOR_FONT,
        JavaCodeStyle.DEFAULT,
        ImportStyle.DEFAULT,
        true,
        true,
        true,
        ReopenProjects.ALL,
        false,
        true,
        Set.of(),
        CodeInsight.DEFAULT,
        DEFAULT_HISTORY_DAYS
    );

    /**
     * What the editor shows about the code by itself: the documentation of a name the mouse rests on, and a call's
     * parameters as its arguments are typed. Both show on their keys either way.
     */
    public value record CodeInsight(boolean documentationOnHover, boolean parametersAsTyped) {

        public static final CodeInsight DEFAULT = new CodeInsight(true, true);
    }

    /**
     * Which projects open when decaf4j starts with none named: those open when it last ended, as in IntelliJ IDEA; only
     * the one used last of them; or none.
     */
    public enum ReopenProjects {
        ALL("all"),
        LAST("last"),
        NONE("none");

        private final String key;

        ReopenProjects(String key) {
            this.key = key;
        }

        /**
         * The choice's name in {@code settings.json}.
         */
        public String key() {
            return key;
        }

        /**
         * The choice a name gives, or ALL when it names none.
         */
        public static ReopenProjects byKey(String key) {
            for (var choice : values()) {
                if (choice.key.equals(key)) {
                    return choice;
                }
            }
            return ALL;
        }
    }

    /**
     * A font as the settings name it: a family, and a size in points from {@link #MIN_SIZE} to {@link #MAX_SIZE}, a
     * size outside them taken as the nearest of them. A blank family stands for the default one.
     */
    public value record FontChoice(String family, int size) {

        public static final int MIN_SIZE = 6;

        public static final int MAX_SIZE = 72;

        public FontChoice {
            family = (family == null) ? "" : family.strip();
            size = Math.clamp(size, MIN_SIZE, MAX_SIZE);
        }

        public FontChoice withFamily(String newFamily) {
            return new FontChoice(newFamily, size);
        }

        public FontChoice withSize(int newSize) {
            return new FontChoice(family, newSize);
        }

        JsonObject toJson() {
            var json = new LinkedHashMap<String, JsonValue>();
            json.put("family", JsonData.text(family));
            json.put("size", JsonNumber.of(size));
            return JsonData.object(json);
        }

        /**
         * A font as a file holds it, a missing or blank family or size read as the one of {@code fallback}.
         */
        static FontChoice fromJson(JsonValue json, FontChoice fallback) {
            var family = JsonData.string(json, "family", fallback.family());
            if (family.isBlank()) {
                family = fallback.family();
            }
            return new FontChoice(family, JsonData.integer(json, "size", fallback.size()));
        }
    }

    public IdeSettings {
        if ((colorScheme == null) || colorScheme.isBlank()) {
            colorScheme = "Dark";
        }
        interfaceFont = withDefaults(interfaceFont, DEFAULT_INTERFACE_FONT);
        editorFont = withDefaults(editorFont, DEFAULT_EDITOR_FONT);
        javaStyle = (javaStyle == null) ? JavaCodeStyle.DEFAULT : javaStyle;
        importStyle = (importStyle == null) ? ImportStyle.DEFAULT : importStyle;
        insight = (insight == null) ? CodeInsight.DEFAULT : insight;
        historyDays = Math.clamp(historyDays, 1, MAX_HISTORY_DAYS);
        reopenProjects = (reopenProjects == null) ? ReopenProjects.ALL : reopenProjects;
        var sorted = new TreeMap<String, List<String>>();
        for (var entry : keymap.entrySet()) {
            sorted.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        keymap = Collections.unmodifiableMap(sorted);
        var off = EnumSet.noneOf(Work.class);
        for (var work : workOff) {
            if (work.switchable()) {
                off.add(work);
            }
        }
        workOff = Collections.unmodifiableSet(off);
    }

    public static Path location() {
        return ConfigFolder.root().resolve("settings.json");
    }

    /**
     * The settings kept, or the defaults when none are. Throws when the file cannot be read or is not JSON.
     */
    public static IdeSettings load() throws IOException {
        var file = location();
        if (!Files.isRegularFile(file)) {
            return DEFAULT;
        }
        return fromJson(JsonData.read(file));
    }

    public void save() throws IOException {
        JsonData.write(location(), toJson(), Set.of("codeStyle", "terminal", "system", "background", "localHistory"));
    }

    public IdeSettings withColorScheme(String name) {
        return new IdeSettings(
            name,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withKeymap(Map<String, List<String>> newKeymap) {
        return new IdeSettings(
            colorScheme,
            newKeymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withInterfaceFont(FontChoice font) {
        return new IdeSettings(
            colorScheme,
            keymap,
            font,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withEditorFont(FontChoice font) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            font,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withJavaStyle(JavaCodeStyle style) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            style,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withImportStyle(ImportStyle style) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            style,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withReopenTerminals(boolean reopen) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopen,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withAgentsInEditor(boolean inEditor) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            inEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withConfirmExit(boolean confirm) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirm,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withReopenProjects(ReopenProjects choice) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            choice,
            preview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withPreview(boolean showPreview) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            showPreview,
            foldImports,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withFoldImports(boolean fold) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            fold,
            workOff,
            insight,
            historyDays
        );
    }

    public IdeSettings withInsight(CodeInsight newInsight) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            newInsight,
            historyDays
        );
    }

    public IdeSettings withHistoryDays(int days) {
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            workOff,
            insight,
            days
        );
    }

    /**
     * Whether a kind of background work runs, as far as the IDE's settings say; a project's settings may say otherwise
     * ({@link ProjectSettings#runs}).
     */
    public boolean runs(Work work) {
        return !workOff.contains(work);
    }

    /**
     * The same settings with a kind of background work turned on or off; work that cannot be turned off stays on.
     */
    public IdeSettings withWork(Work work, boolean on) {
        var off = EnumSet.noneOf(Work.class);
        off.addAll(workOff);
        if (on) {
            off.remove(work);
        } else {
            off.add(work);
        }
        return new IdeSettings(
            colorScheme,
            keymap,
            interfaceFont,
            editorFont,
            javaStyle,
            importStyle,
            reopenTerminals,
            agentsInEditor,
            confirmExit,
            reopenProjects,
            preview,
            foldImports,
            off,
            insight,
            historyDays
        );
    }

    public JsonObject toJson() {
        var userInterface = new LinkedHashMap<String, JsonValue>();
        userInterface.put("font", interfaceFont.toJson());
        var editor = new LinkedHashMap<String, JsonValue>();
        editor.put("colorScheme", JsonData.text(colorScheme));
        editor.put("font", editorFont.toJson());
        if (preview) {
            // Left out while it is the default, the source.
            editor.put("preview", JsonBoolean.of(true));
        }
        if (!foldImports) {
            // Left out while it is the default, folded.
            editor.put("foldImports", JsonBoolean.of(false));
        }
        // Left out while they are on, the default.
        editor.put("documentationOnHover", insight.documentationOnHover() ? null : JsonBoolean.of(false));
        editor.put("parametersAsTyped", insight.parametersAsTyped() ? null : JsonBoolean.of(false));
        var keys = new LinkedHashMap<String, JsonValue>();
        for (var entry : keymap.entrySet()) {
            keys.put(entry.getKey(), JsonArray.of(entry.getValue().stream().map(JsonString::of).toList()));
        }
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("version", JsonNumber.of(VERSION));
        json.put("interface", JsonData.object(userInterface));
        json.put("editor", JsonData.object(editor));
        // Written even when empty, so the keys of an earlier file are not kept.
        json.put("keymap", JsonObject.of(keys));
        // Left out when it is the defaults; save() drops the member an earlier file had then.
        var codeStyle = new LinkedHashMap<String, JsonValue>();
        var javaJson = javaStyle.toJson();
        codeStyle.put("java", javaJson.asMap().isEmpty() ? null : javaJson);
        codeStyle.put("imports", importStyle.equals(ImportStyle.DEFAULT) ? null : importStyle.toJson());
        var styles = JsonData.object(codeStyle);
        json.put("codeStyle", styles.asMap().isEmpty() ? null : styles);
        // Each left out when it is the default: terminals reopened, agents' terminals among the editor's tabs.
        var terminal = new LinkedHashMap<String, JsonValue>();
        terminal.put("reopenTabs", reopenTerminals ? null : JsonBoolean.of(false));
        terminal.put("agentsInEditor", agentsInEditor ? null : JsonBoolean.of(false));
        var terminalJson = JsonData.object(terminal);
        json.put("terminal", terminalJson.asMap().isEmpty() ? null : terminalJson);
        // Each left out when it is the default: exiting confirmed, every project open at the end opened again.
        var system = new LinkedHashMap<String, JsonValue>();
        system.put("confirmExit", confirmExit ? null : JsonBoolean.of(false));
        system.put("reopenProjects", (reopenProjects == ReopenProjects.ALL) ? null : JsonData.text(reopenProjects.key()));
        var systemJson = JsonData.object(system);
        json.put("system", systemJson.asMap().isEmpty() ? null : systemJson);
        // Only the work turned off, left out when none is.
        var background = new LinkedHashMap<String, JsonValue>();
        for (var work : workOff) {
            background.put(work.key(), JsonBoolean.of(false));
        }
        json.put("background", background.isEmpty() ? null : JsonData.object(background));
        var history = Map.of("days", (JsonValue) JsonNumber.of(historyDays));
        json.put("localHistory", (historyDays == DEFAULT_HISTORY_DAYS) ? null : JsonData.object(history));
        return JsonData.object(json);
    }

    /**
     * Settings as a file holds them, each one missing or of another kind read as its default. An action's keys may be
     * a list or a single string; items that are not strings are left out.
     */
    public static IdeSettings fromJson(JsonValue json) {
        var editor = JsonData.member(json, "editor");
        var keymap = new TreeMap<String, List<String>>();
        if (JsonData.member(json, "keymap") instanceof JsonObject keys) {
            for (var entry : keys.asMap().entrySet()) {
                var strokes = new ArrayList<String>();
                if (entry.getValue() instanceof JsonString one) {
                    strokes.add(one.asString());
                }
                for (var item : JsonData.items(entry.getValue())) {
                    if (item instanceof JsonString text) {
                        strokes.add(text.asString());
                    }
                }
                keymap.put(entry.getKey(), strokes);
            }
        }
        return new IdeSettings(
            JsonData.string(editor, "colorScheme", DEFAULT.colorScheme()),
            keymap,
            FontChoice.fromJson(JsonData.member(JsonData.member(json, "interface"), "font"), DEFAULT_INTERFACE_FONT),
            FontChoice.fromJson(JsonData.member(editor, "font"), DEFAULT_EDITOR_FONT),
            JavaCodeStyle.fromJson(JsonData.member(JsonData.member(json, "codeStyle"), "java")),
            ImportStyle.fromJson(JsonData.member(JsonData.member(json, "codeStyle"), "imports")),
            JsonData.bool(JsonData.member(json, "terminal"), "reopenTabs", true),
            JsonData.bool(JsonData.member(json, "terminal"), "agentsInEditor", true),
            JsonData.bool(JsonData.member(json, "system"), "confirmExit", true),
            ReopenProjects.byKey(JsonData.string(JsonData.member(json, "system"), "reopenProjects", "")),
            JsonData.bool(editor, "preview", false),
            JsonData.bool(editor, "foldImports", true),
            workOff(JsonData.members(json, "background")),
            new CodeInsight(
                JsonData.bool(editor, "documentationOnHover", true),
                JsonData.bool(editor, "parametersAsTyped", true)
            ),
            JsonData.integer(JsonData.member(json, "localHistory"), "days", DEFAULT_HISTORY_DAYS)
        );
    }

    /**
     * The work a {@code background} member's members turn off, by the keys they set to false; others are left out.
     */
    static Set<Work> workOff(Map<String, JsonValue> background) {
        var off = EnumSet.noneOf(Work.class);
        for (var entry : background.entrySet()) {
            var work = Work.byKey(entry.getKey());
            if ((work != null) && (entry.getValue() instanceof JsonBoolean on) && !on.asBoolean()) {
                off.add(work);
            }
        }
        return off;
    }

    private static FontChoice withDefaults(FontChoice font, FontChoice defaults) {
        if (font == null) {
            return defaults;
        }
        return font.family().isEmpty() ? font.withFamily(defaults.family()) : font;
    }
}
