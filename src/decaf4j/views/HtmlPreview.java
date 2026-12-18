package decaf4j.views;

import decaf4j.markdown.Markdown;
import decaf4j.models.CacheFolder;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.embed.swing.JFXPanel;
import javafx.scene.Scene;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javax.swing.JPanel;

/**
 * An HTML or Markdown file shown as a page rather than as its source, drawn by JavaFX's WebView: a WebKit browser engine
 * with today's HTML, CSS and JavaScript, so a page looks and works as it does in a browser. The page is drawn from the
 * text of the file's document, unsaved edits included, with relative links and images taken from the file's folder:
 * the page is written to a file in decaf4j's cache folder with a {@code <base>} of the file's folder first in it, and
 * loaded from there (a page loaded from a file may show images from other files, where one loaded from text may not).
 * Links within the page are kept within it. A page is told the colour scheme is dark or light as decaf4j's is, as a
 * browser tells it the system's: WebView itself always says light, so a script that comes first in the page answers
 * {@code matchMedia('(prefers-color-scheme: dark)')} and turns the page's {@code prefers-color-scheme} CSS rules on or
 * off to match. Markdown is turned
 * into HTML by {@link Markdown} and drawn in the colour scheme's colours, as GitHub draws a README. A page that sets no
 * colours of its own takes the scheme's; one that does keeps its own. A Markdown file's {@code mermaid} code blocks are
 * drawn as diagrams, as GitHub draws them, by Mermaid's own script, which comes in its WebJar on the classpath. A link
 * to a web site opens in the desktop's browser.
 */
final class HtmlPreview extends JPanel {

    /**
     * The file a page's text is written to, one for each file previewed.
     */
    private final Path written;

    private static final Pattern HEAD = Pattern.compile("(?i)<head(?:\\s[^>]*)?>");
    private static final Pattern HTML = Pattern.compile("(?i)<html(?:\\s[^>]*)?>");

    /**
     * Keeps a link to a part of the page within the page: with a {@code <base>} of the file's folder, the browser would
     * take {@code #part} to the folder.
     */
    private static final String SAME_PAGE_LINKS = """
        <script>document.addEventListener('click', function (event) {
          var link = event.target.closest ? event.target.closest('a[href^="#"]') : null;
          if (link && !event.defaultPrevented) {
            event.preventDefault();
            location.hash = link.getAttribute('href').substring(1);
          }
        }, true);</script>""";

    /**
     * Tells the page the colour scheme is dark ({@code %1$s} true) or light: queries of {@code prefers-color-scheme} in
     * {@code matchMedia}, in CSS {@code @media} rules and in the {@code media} of links to style sheets are made always
     * true or always false, before and after the page's style sheets are read.
     */
    private static final String COLOR_SCHEME = """
        <script>(function () {
          var dark = %1$s;
          var query = /\\(\\s*prefers-color-scheme\\s*:\\s*(dark|light)\\s*\\)/gi;
          function settled(media) {
            return String(media).replace(query, function (_, scheme) {
              return (scheme.toLowerCase() === 'dark') === dark ? '(min-width: 0px)' : '(max-width: -1px)';
            });
          }
          var matchMedia = window.matchMedia;
          window.matchMedia = function (media) { return matchMedia.call(window, settled(media)); };
          function settleRules(rules) {
            for (var i = 0; i < rules.length; i++) {
              var rule = rules[i];
              if (rule.media && rule.cssRules) {
                if (/prefers-color-scheme/i.test(rule.media.mediaText)) {
                  rule.media.mediaText = settled(rule.media.mediaText);
                }
                settleRules(rule.cssRules);
              }
            }
          }
          function settle() {
            var links = document.querySelectorAll('link[media], style[media], source[media]');
            for (var i = 0; i < links.length; i++) {
              if (/prefers-color-scheme/i.test(links[i].media)) {
                links[i].media = settled(links[i].media);
              }
            }
            for (var j = 0; j < document.styleSheets.length; j++) {
              try {
                settleRules(document.styleSheets[j].cssRules || []);
              } catch (e) {
                // A style sheet from elsewhere, whose rules a page may not read.
              }
            }
          }
          new MutationObserver(function (changes) {
            for (var i = 0; i < changes.length; i++) {
              for (var j = 0; j < changes[i].addedNodes.length; j++) {
                if (/^(LINK|STYLE)$/.test(changes[i].addedNodes[j].nodeName)) {
                  settle();
                  return;
                }
              }
            }
          }).observe(document, {childList: true, subtree: true});
          document.addEventListener('DOMContentLoaded', settle);
          window.addEventListener('load', settle);
        })();</script>""";

    /**
     * Where pages keep what they store (localStorage, such as a page's choice of light or dark): a folder of this run's
     * own in the cache folder, named after its process, made empty. This OpenJFX's WebKit hangs, holding the main
     * thread and so the whole window, when a page reads localStorage that an earlier run wrote; so what a page stores
     * lasts until decaf4j quits. The folders of runs that have ended are deleted.
     */
    private static final LazyConstant<Path> USER_DATA = LazyConstant.of(HtmlPreview::userData);

    private static Path userData() {
        var root = CacheFolder.of("webview");
        var own = root.resolve(String.valueOf(ProcessHandle.current().pid()));
        try {
            Files.createDirectories(root);
            try (var entries = Files.list(root)) {
                for (var entry : entries.toList()) {
                    var name = entry.getFileName().toString();
                    var ended = !name.matches("\\d+") || ProcessHandle.of(Long.parseLong(name)).isEmpty();
                    if (ended || entry.equals(own)) {
                        deleteTree(entry);
                    }
                }
            }
            Files.createDirectories(own);
        } catch (IOException | NumberFormatException _) {
            // A folder that cannot be cleared: WebKit makes what it needs, or does without storage.
        }
        return own;
    }

    /**
     * Mermaid's script in its WebJar, on the classpath.
     */
    private static final String MERMAID_RESOURCE = "/META-INF/resources/webjars/mermaid/12.3.0/dist/mermaid.min.js";

    /**
     * Mermaid's script written beside the pages, so a page loaded from a file can load it; empty if it is not on the
     * classpath or cannot be written, and then diagrams are shown as their source.
     */
    private static final LazyConstant<Optional<Path>> MERMAID_SCRIPT = LazyConstant.of(HtmlPreview::mermaidScript);

    private static Optional<Path> mermaidScript() {
        var version = MERMAID_RESOURCE.replaceAll(".*/mermaid/([^/]+)/.*", "$1");
        var script = CacheFolder.of("previews").resolve("mermaid-" + version + ".min.js");
        if (Files.isRegularFile(script)) {
            return Optional.of(script);
        }
        try (var in = HtmlPreview.class.getResourceAsStream(MERMAID_RESOURCE)) {
            if (in == null) {
                return Optional.empty();
            }
            Files.createDirectories(script.getParent());
            var part = script.resolveSibling(script.getFileName() + "." + ProcessHandle.current().pid() + ".part");
            Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
            Files.move(part, script, StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
            return Optional.of(script);
        } catch (IOException _) {
            return Optional.empty();
        }
    }

    /**
     * Draws each {@code mermaid} code block as its diagram, in the scheme's colours ({@code %1$s} true for dark) and the
     * interface's font ({@code %2$s}, a JavaScript string). A diagram that cannot be drawn keeps its source, with why
     * under it. The page grows as diagrams are drawn, after it has loaded and been scrolled back to where it was, so it
     * is scrolled there again once they are.
     */
    private static final String MERMAID = """
        <script>(function () {
          mermaid.initialize({startOnLoad: false, securityLevel: 'strict', theme: %1$s ? 'dark' : 'default',
            fontFamily: %2$s});
          var blocks = document.querySelectorAll('pre > code.language-mermaid');
          var drawn = [];
          for (var i = 0; i < blocks.length; i++) {
            drawn.push((function (code, id) {
              var pre = code.parentNode;
              return mermaid.render(id, code.textContent).then(function (result) {
                var diagram = document.createElement('div');
                diagram.className = 'mermaid-diagram';
                diagram.innerHTML = result.svg;
                pre.parentNode.replaceChild(diagram, pre);
              }, function (error) {
                var stray = document.getElementById('d' + id);
                if (stray) {
                  stray.remove();
                }
                var note = document.createElement('p');
                note.className = 'mermaid-error';
                note.textContent = 'The diagram cannot be drawn: ' + ((error && error.message) || error);
                pre.parentNode.insertBefore(note, pre.nextSibling);
              });
            })(blocks[i], 'mermaid-diagram-' + i));
          }
          Promise.all(drawn).then(function () {
            if (typeof window.decaf4jScrollBack === 'number') {
              window.scrollTo(window.scrollX, window.decaf4jScrollBack);
            }
          });
        })();</script>""";

    private static void deleteTree(Path path) throws IOException {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (var entries = Files.list(path)) {
                for (var entry : entries.toList()) {
                    deleteTree(entry);
                }
            }
        }
        Files.deleteIfExists(path);
    }

    private final Path file;
    private final boolean markdown;
    private final JFXPanel panel = new JFXPanel();

    /**
     * The engine, made and used on the JavaFX thread.
     */
    private WebEngine engine;

    /**
     * Where the page was scrolled to before it was loaded again, to scroll back there once it is; -1 for none.
     */
    private double scrollBack = -1;

    private final AtomicInteger loads = new AtomicInteger();

    /**
     * The text last shown, so a page is loaded again only when it, or the colour scheme, changed.
     */
    private String shown;

    HtmlPreview(Path file, boolean markdown) {
        super(new BorderLayout());
        this.file = file;
        this.markdown = markdown;
        var name = file.getFileName().toString().replaceAll("[^A-Za-z0-9._-]", "_");
        written = CacheFolder.of("previews").resolve(Integer.toHexString(file.toAbsolutePath().hashCode()) + "-" + name
            + (name.toLowerCase(Locale.ROOT).matches(".*\\.html?") ? "" : ".html"));
        // Closing the last window with a WebView in it would otherwise end JavaFX, and no preview could be made again.
        Platform.setImplicitExit(false);
        add(panel, BorderLayout.CENTER);
        Platform.runLater(() -> {
            var view = new WebView();
            panel.setScene(new Scene(view));
            engine = view.getEngine();
            engine.setUserDataDirectory(USER_DATA.get().toFile());
            engine.getLoadWorker().stateProperty().addListener((_, _, state) -> {
                if (state == Worker.State.SUCCEEDED) {
                    if (scrollBack > 0) {
                        // Kept for the page's own scripts too: one that makes the page longer, as drawing diagrams
                        // does, scrolls back again when it is done.
                        engine.executeScript("window.decaf4jScrollBack = " + scrollBack + ";"
                            + " window.scrollTo(window.scrollX, " + scrollBack + ")");
                    }
                    scrollBack = -1;
                    loads.incrementAndGet();
                }
            });
            engine.locationProperty().addListener((_, _, location) -> openOutside(location));
        });
        Theme.follow(this, () -> {
            if (shown != null) {
                var text = shown;
                shown = null;
                show(text);
            }
        });
    }

    /**
     * Shows the page the file's {@code text} makes, keeping the place scrolled to.
     */
    void show(String text) {
        if (text.equals(shown)) {
            return;
        }
        shown = text;
        var html = markdown ? markdownPage(text) : withBase(text);
        var userStyles = dataUrl(schemeStyles());
        Platform.runLater(() -> load(html, userStyles));
    }

    private void load(String html, String userStyles) {
        if (!userStyles.equals(engine.getUserStyleSheetLocation())) {
            engine.setUserStyleSheetLocation(userStyles);
        }
        if (engine.getDocument() != null) {
            try {
                if (engine.executeScript("window.scrollY") instanceof Number y) {
                    scrollBack = y.doubleValue();
                }
            } catch (RuntimeException _) {
                // A page whose scripts are broken: it opens at its top.
            }
        }
        try {
            Files.createDirectories(written.getParent());
            Files.writeString(written, html);
        } catch (IOException e) {
            var message = String.valueOf(e.getMessage()).replace("&", "&amp;").replace("<", "&lt;");
            engine.loadContent("<p>The page cannot be shown: " + message + "</p>", "text/html");
            return;
        }
        var url = written.toUri().toString();
        if (url.equals(engine.getLocation())) {
            engine.reload();
        } else {
            engine.load(url);
        }
    }

    /**
     * A web site's page the preview was taken to opens in the desktop's browser instead, and the preview stays.
     */
    private void openOutside(String location) {
        if ((location == null) || !location.matches("(?i)(https?|mailto):.*")) {
            return;
        }
        Platform.runLater(() -> engine.getLoadWorker().cancel());
        Thread.ofVirtual().start(() -> {
            try {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(new URI(location));
                }
            } catch (IOException | URISyntaxException | UnsupportedOperationException _) {
                // Nothing to open it with: the link goes nowhere.
            }
        });
    }

    /**
     * The page's text with a {@code <base>} of the file's folder first in its head, so relative links and images are
     * taken from there, and the scripts that keep links within the page and say whether the scheme is dark.
     */
    private String withBase(String html) {
        var base = "<base href=\"" + folderUrl() + "\">" + SAME_PAGE_LINKS
            + COLOR_SCHEME.formatted(Theme.scheme().isDark());
        var head = HEAD.matcher(html);
        if (head.find()) {
            return html.substring(0, head.end()) + base + html.substring(head.end());
        }
        var root = HTML.matcher(html);
        if (root.find()) {
            return html.substring(0, root.end()) + "<head>" + base + "</head>" + html.substring(root.end());
        }
        return base + html;
    }

    private String folderUrl() {
        return file.toAbsolutePath().getParent().toUri().toString().replace("\"", "%22");
    }

    /**
     * A Markdown file's page: its HTML, in the scheme's colours, laid out as GitHub lays out a README.
     */
    private String markdownPage(String text) {
        var background = Theme.color(Key.BACKGROUND);
        var foreground = Theme.color(Key.TEXT);
        var shade = css(ColorScheme.mix(foreground, background, 0.08));
        var border = css(ColorScheme.mix(foreground, background, 0.25));
        var muted = css(ColorScheme.mix(foreground, background, 0.65));
        var styles = """
            html { color-scheme: %s }
            body { margin: 0; background: %s; color: %s;
              font: 15px/1.6 '%s', system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif }
            article { max-width: 920px; margin: 0 auto; padding: 24px 32px 48px }
            h1, h2, h3, h4, h5, h6 { margin: 24px 0 12px; line-height: 1.25 }
            h1, h2 { padding-bottom: .3em; border-bottom: 1px solid %s }
            h1 { font-size: 2em } h2 { font-size: 1.5em } h3 { font-size: 1.25em }
            p, ul, ol, blockquote, pre, table { margin: 0 0 16px }
            a { color: %s; text-decoration: none } a:hover { text-decoration: underline }
            code, pre { font-family: '%s', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace }
            code { background: %s; padding: .15em .4em; border-radius: 6px; font-size: 86%% }
            pre { background: %s; padding: 14px 16px; border-radius: 6px; overflow: auto; line-height: 1.45 }
            pre code { background: none; padding: 0; font-size: 86%% }
            blockquote { margin-left: 0; padding: 0 1em; color: %s; border-left: .25em solid %s }
            table { border-collapse: collapse; display: block; overflow: auto }
            th, td { border: 1px solid %s; padding: 6px 13px } th { font-weight: 600 } th:not([align]) { text-align: left }
            hr { border: 0; border-top: 1px solid %s; margin: 24px 0 }
            img { max-width: 100%% }
            li + li { margin-top: .25em }
            .mermaid-diagram { margin: 0 0 16px; text-align: center; overflow: auto }
            .mermaid-diagram svg { max-width: 100%% }
            .mermaid-error { margin-top: -8px; color: %s; font-size: 86%% }
            """.formatted(Theme.scheme().isDark() ? "dark" : "light", css(background), css(foreground),
            Theme.interfaceFont().family(), border, css(Theme.color(Key.LINK)), Theme.editorFontChoice().family(), shade,
            shade, muted, border, border, border, muted);
        var body = Markdown.toHtml(text);
        var diagrams = "";
        if (body.contains("class=\"language-mermaid\"")) {
            var script = MERMAID_SCRIPT.get();
            if (script.isPresent()) {
                var font = ("\"" + Theme.interfaceFont().family() + "\", system-ui, sans-serif").replace("\\", "\\\\")
                    .replace("'", "\\'").replace("<", "\\x3c");
                diagrams = "<script src=\"" + script.get().toUri() + "\"></script>"
                    + MERMAID.formatted(Theme.scheme().isDark(), "'" + font + "'");
            }
        }
        return """
            <!DOCTYPE html>
            <html><head><meta charset="utf-8"><base href="%s">%s<style>%s</style></head>
            <body><article>
            %s</article>%s</body></html>
            """.formatted(folderUrl(), SAME_PAGE_LINKS, styles, body, diagrams);
    }

    /**
     * The user style sheet: the scheme's colours, which a page's own rules win over.
     */
    private static String schemeStyles() {
        return "html { background-color: %s; color: %s }".formatted(css(Theme.color(Key.BACKGROUND)),
            css(Theme.color(Key.TEXT)));
    }

    private static String dataUrl(String css) {
        return "data:text/css;charset=utf-8;base64," + Base64.getEncoder().encodeToString(css.getBytes(StandardCharsets.UTF_8));
    }

    private static String css(Color color) {
        return String.format(Locale.ROOT, "#%02x%02x%02x", color.getRed(), color.getGreen(), color.getBlue());
    }

    /**
     * The panel the WebView is drawn in.
     */
    JFXPanel panel() {
        return panel;
    }

    /**
     * How many times a page has finished loading, for tests.
     */
    int loads() {
        return loads.get();
    }

    /**
     * Runs JavaScript in the page on the JavaFX thread and gives its result, for tests. Not to be called on the JavaFX
     * thread.
     */
    Object evaluate(String script) throws Exception {
        var result = new CompletableFuture<Object>();
        Platform.runLater(() -> {
            try {
                result.complete(engine.executeScript(script));
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
            }
        });
        return result.get(10, TimeUnit.SECONDS);
    }
}
