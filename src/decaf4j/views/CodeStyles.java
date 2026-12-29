package decaf4j.views;

import decaf4j.models.IdeSettings;
import decaf4j.models.ImportStyle;
import decaf4j.models.JavaCodeStyle;

/**
 * The code style and the import style in use, which Reformat Code and Optimize Imports follow: those of the IDE's
 * settings, put in use when decaf4j starts and when the Settings dialog applies new ones; and whether a Java file opens
 * with its imports folded, and what the editor shows about the code by itself.
 */
final class CodeStyles {

    private static volatile JavaCodeStyle java = JavaCodeStyle.DEFAULT;
    private static volatile ImportStyle imports = ImportStyle.DEFAULT;
    private static volatile boolean foldImports = IdeSettings.DEFAULT.foldImports();
    private static volatile IdeSettings.CodeInsight insight = IdeSettings.CodeInsight.DEFAULT;

    private CodeStyles() {
    }

    static void setUp(IdeSettings settings) {
        java = settings.javaStyle();
        imports = settings.importStyle();
        foldImports = settings.foldImports();
        insight = settings.insight();
    }

    static JavaCodeStyle java() {
        return java;
    }

    static ImportStyle imports() {
        return imports;
    }

    static boolean foldImports() {
        return foldImports;
    }

    /**
     * What the editor shows about the code by itself.
     */
    static IdeSettings.CodeInsight insight() {
        return insight;
    }
}
