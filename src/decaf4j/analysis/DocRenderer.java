package decaf4j.analysis;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import com.sun.source.doctree.AttributeTree;
import com.sun.source.doctree.AuthorTree;
import com.sun.source.doctree.CommentTree;
import com.sun.source.doctree.DeprecatedTree;
import com.sun.source.doctree.DocCommentTree;
import com.sun.source.doctree.DocRootTree;
import com.sun.source.doctree.DocTree;
import com.sun.source.doctree.EndElementTree;
import com.sun.source.doctree.EntityTree;
import com.sun.source.doctree.EscapeTree;
import com.sun.source.doctree.IndexTree;
import com.sun.source.doctree.InheritDocTree;
import com.sun.source.doctree.LinkTree;
import com.sun.source.doctree.LiteralTree;
import com.sun.source.doctree.ParamTree;
import com.sun.source.doctree.RawTextTree;
import com.sun.source.doctree.ReferenceTree;
import com.sun.source.doctree.ReturnTree;
import com.sun.source.doctree.SeeTree;
import com.sun.source.doctree.SinceTree;
import com.sun.source.doctree.SnippetTree;
import com.sun.source.doctree.StartElementTree;
import com.sun.source.doctree.SummaryTree;
import com.sun.source.doctree.SystemPropertyTree;
import com.sun.source.doctree.TextTree;
import com.sun.source.doctree.ThrowsTree;
import com.sun.source.doctree.UnknownBlockTagTree;
import com.sun.source.doctree.UnknownInlineTagTree;
import com.sun.source.doctree.ValueTree;
import com.sun.source.tree.MethodTree;
import decaf4j.markdown.Markdown;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.VariableElement;

/**
 * Makes HTML of a Javadoc comment, written in HTML or, as since Java 23, in Markdown: its text, then its parameters, what
 * it returns and throws, and its other tags, each under its heading. The references it links to become links to their
 * keys ({@link DocLinks}). What a method leaves out, or asks for with {@code {@inheritDoc}}, comes from the methods it
 * overrides.
 *
 * <p>Identity class: it renders one comment, and holds what that needs.
 */
final class DocRenderer {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * The markup in a snippet, which highlights or links parts of its lines.
     */
    private static final Pattern SNIPPET_MARKUP = Pattern.compile("(?m)[ \\t]*//[ \\t]*@(?:highlight|replace|link|start|end)\\b.*$");

    /**
     * The headings of tags that are not Javadoc's own, as the JDK's sources use them.
     */
    private static final Map<String, String> CUSTOM = Map.of(
        "apiNote", "API note",
        "implSpec", "Implementation requirements",
        "implNote", "Implementation note",
        "jls", "Language specification",
        "jvms", "JVM specification",
        "revised", "Revised",
        "spec", "External specifications"
    );

    private final SourceDocs.Found found;
    private final Element element;
    private final DocLinks links;
    private final DocCommentTree comment;

    /**
     * The documentation of the methods the one documented overrides, nearest first, each made when needed.
     */
    private final Function<Integer, DocRenderer> overridden;

    /**
     * How many links whose address is not to be followed are open, whose ends are left out too.
     */
    private int droppedLinks;

    DocRenderer(SourceDocs.Found found, Element element, DocLinks links, Function<Integer, DocRenderer> overridden) {
        this.found = found;
        this.element = element;
        this.links = links;
        this.overridden = overridden;
        comment = found.comment();
    }

    boolean hasComment() {
        return comment != null;
    }

    Element element() {
        return element;
    }

    /**
     * The whole comment as HTML: its text and its tags.
     */
    String render() {
        var html = new StringBuilder();
        var deprecated = tags(DeprecatedTree.class);
        if (!deprecated.isEmpty()) {
            html.append("<p><b class=\"deprecated\">Deprecated.</b> ").append(html(deprecated.getFirst().getBody())).append("</p>");
        }
        html.append("<div>").append(body()).append("</div>");
        var sections = new LinkedHashMap<String, List<String>>();
        if (element instanceof ExecutableElement method) {
            sections.put("Type parameters", typeParameters(method.getTypeParameters().stream().map(Element::toString).toList()));
            sections.put("Parameters", parameters(method));
            var returned = returned();
            sections.put("Returns", (returned == null) ? List.of() : List.of(returned));
            sections.put("Throws", thrown());
        } else {
            var names = new ArrayList<String>();
            for (var tag : tags(ParamTree.class)) {
                if (tag.isTypeParameter()) {
                    names.add(tag.getName().toString());
                }
            }
            sections.put("Type parameters", typeParameters(names));
            sections.put("Components", components());
        }
        sections.put("Since", tags(SinceTree.class).stream().map(tag -> html(tag.getBody())).toList());
        for (var tag : tags(UnknownBlockTagTree.class)) {
            var heading = CUSTOM.getOrDefault(tag.getTagName(), tag.getTagName());
            sections.computeIfAbsent(heading, _ -> new ArrayList<>()).add(html(tag.getContent()));
        }
        sections.put("See also", tags(SeeTree.class).stream().map(tag -> see(tag.getReference())).toList());
        sections.put("Author", tags(AuthorTree.class).stream().map(tag -> html(tag.getName())).toList());
        for (var section : sections.entrySet()) {
            if (!section.getValue().isEmpty()) {
                html.append("<p class=\"heading\">").append(HTML.escape(section.getKey())).append("</p>");
                html.append("<div class=\"section\">").append(String.join("<br>", section.getValue())).append("</div>");
            }
        }
        return html.toString();
    }

    /**
     * The comment's text, or that of the method overridden when it has none.
     */
    private String body() {
        var own = (comment == null) ? "" : html(comment.getFullBody());
        if (!own.isBlank()) {
            return own;
        }
        var inherited = inherited(DocRenderer::body);
        return (inherited == null) ? "" : inherited;
    }

    /**
     * What the nearest method overridden that says something says.
     */
    private String inherited(Function<DocRenderer, String> what) {
        for (var i = 0; ; i++) {
            var each = overridden.apply(i);
            if (each == null) {
                return null;
            }
            var said = what.apply(each);
            if ((said != null) && !said.isBlank()) {
                return said;
            }
        }
    }

    /**
     * What is said of a parameter, by its place, as the methods overridden may call it something else; null when nothing.
     */
    String parameter(int index) {
        var name = nameOf(index);
        for (var tag : tags(ParamTree.class)) {
            if (!tag.isTypeParameter() && tag.getName().getName().contentEquals(name)) {
                return html(tag.getDescription(), each -> each.parameter(index));
            }
        }
        return inherited(each -> each.parameter(index));
    }

    /**
     * A parameter's name in the source, by which the comment calls it.
     */
    private String nameOf(int index) {
        if (found.path().getLeaf() instanceof MethodTree tree) {
            return tree.getParameters().get(index).getName().toString();
        }
        return (element instanceof ExecutableElement method) ? method.getParameters().get(index).getSimpleName().toString() : "";
    }

    private List<String> parameters(ExecutableElement method) {
        var said = new ArrayList<String>();
        for (var i = 0; i < method.getParameters().size(); i++) {
            var text = parameter(i);
            if (text != null) {
                said.add("<code>" + HTML.escape(nameOf(i)) + "</code> – " + text);
            }
        }
        return said;
    }

    /**
     * What a record says of its components.
     */
    private List<String> components() {
        return tags(ParamTree.class).stream()
            .filter(tag -> !tag.isTypeParameter())
            .map(tag -> "<code>" + HTML.escape(tag.getName().toString()) + "</code> – " + html(tag.getDescription()))
            .toList();
    }

    /**
     * What a record's comment says of a component, or null.
     */
    String component(VariableElement component) {
        for (var tag : tags(ParamTree.class)) {
            if (!tag.isTypeParameter() && tag.getName().getName().contentEquals(component.getSimpleName())) {
                return html(tag.getDescription());
            }
        }
        return null;
    }

    private List<String> typeParameters(List<String> names) {
        var said = new ArrayList<String>();
        for (var name : names) {
            for (var tag : tags(ParamTree.class)) {
                if (tag.isTypeParameter() && tag.getName().getName().contentEquals(name)) {
                    said.add("<code>&lt;" + HTML.escape(name) + "&gt;</code> – " + html(tag.getDescription()));
                }
            }
        }
        return said;
    }

    private String returned() {
        for (var tag : tags(ReturnTree.class)) {
            return html(tag.getDescription(), DocRenderer::returned);
        }
        if (comment != null) {
            for (var part : comment.getFirstSentence()) {
                if ((part instanceof ReturnTree tag) && tag.isInline()) {
                    return html(tag.getDescription());
                }
            }
        }
        var isVoid = (element instanceof ExecutableElement method) && method.getReturnType().toString().equals("void");
        return isVoid ? null : inherited(DocRenderer::returned);
    }

    private List<String> thrown() {
        var said = new ArrayList<String>();
        for (var tag : tags(ThrowsTree.class)) {
            var name = link(tag.getExceptionName().getSignature(), null, true);
            said.add(name + " – " + html(tag.getDescription()));
        }
        return said;
    }

    private String see(List<? extends DocTree> reference) {
        if (reference.getFirst() instanceof ReferenceTree target) {
            var label = html(reference.subList(1, reference.size()));
            return link(target.getSignature(), label.isBlank() ? null : label, true);
        }
        return html(reference);
    }

    private <T extends DocTree> List<T> tags(Class<T> kind) {
        if (comment == null) {
            return List.of();
        }
        return comment.getBlockTags().stream()
            .filter(kind::isInstance)
            .map(kind::cast)
            .toList();
    }

    private String html(List<? extends DocTree> trees) {
        return html(trees, DocRenderer::body);
    }

    /**
     * Pieces of a comment as HTML; {@code inherited} is what an {@code {@inheritDoc}} among them stands for in a method
     * overridden.
     */
    private String html(List<? extends DocTree> trees, Function<DocRenderer, String> inherited) {
        var markdown = trees.stream().anyMatch(RawTextTree.class::isInstance);
        var text = new StringBuilder();
        for (var tree : trees) {
            text.append(html(tree, inherited));
        }
        if (!markdown) {
            return text.toString().strip();
        }
        var html = Markdown.toHtml(text.toString()).strip();
        // One paragraph goes on in the line it is in.
        var single = html.startsWith("<p>") && html.endsWith("</p>") && (html.indexOf("<p>", 3) < 0);
        return single ? html.substring(3, html.length() - 4) : html;
    }

    private String html(DocTree tree, Function<DocRenderer, String> inherited) {
        return switch (tree) {
            case EscapeTree escape -> HTML.escape(escape.getBody());
            case TextTree text -> HTML.escape(text.getBody());
            // javac has made its links to declarations links of their own.
            case RawTextTree raw -> raw.getContent();
            case EntityTree entity -> {
                var characters = found.trees().getCharacters(entity);
                yield (characters == null) ? entity.toString() : HTML.escape(characters);
            }
            case StartElementTree start -> start(start);
            case EndElementTree end -> {
                if (end.getName().contentEquals("a") && (droppedLinks > 0)) {
                    droppedLinks--;
                    yield "";
                }
                yield "</" + end.getName() + ">";
            }
            case LiteralTree literal -> {
                var body = HTML.escape(literal.getBody().getBody());
                yield (literal.getKind() == DocTree.Kind.CODE) ? "<code>" + body + "</code>" : body;
            }
            case LinkTree link -> {
                var label = html(link.getLabel(), inherited);
                yield link(link.getReference().getSignature(), label.isBlank() ? null : label, link.getKind() == DocTree.Kind.LINK);
            }
            case ValueTree value -> value(value);
            case InheritDocTree _ -> {
                var text = inherited(inherited);
                yield (text == null) ? "" : text;
            }
            case SnippetTree snippet -> snippet(snippet);
            case SummaryTree summary -> html(summary.getSummary(), inherited);
            case ReturnTree returned -> "Returns " + html(returned.getDescription(), inherited) + ".";
            case IndexTree index -> html(index.getSearchTerm(), inherited);
            case SystemPropertyTree property -> "<code>" + HTML.escape(property.getPropertyName().toString()) + "</code>";
            case UnknownInlineTagTree unknown -> html(unknown.getContent(), inherited);
            case DocRootTree _, CommentTree _ -> "";
            default -> HTML.escape(tree.toString());
        };
    }

    /**
     * An HTML tag as the comment has it, but for scripts and pictures, which are not shown, and links to pages beside the
     * comment's own, which are not here.
     */
    private String start(StartElementTree start) {
        var name = start.getName().toString().toLowerCase();
        if (name.equals("img") || name.equals("script")) {
            return "";
        }
        if (name.equals("a")) {
            var address = start.getAttributes().stream()
                .filter(AttributeTree.class::isInstance)
                .map(AttributeTree.class::cast)
                .filter(attribute -> attribute.getName().contentEquals("href") && (attribute.getValue() != null))
                .map(attribute -> html(attribute.getValue()))
                .filter(value -> value.startsWith("http://") || value.startsWith("https://"))
                .findFirst()
                .orElse(null);
            if (address == null) {
                droppedLinks++;
                return "";
            }
            return "<a href=\"" + address + "\">";
        }
        return "<" + name + ">";
    }

    private String value(ValueTree value) {
        var reference = value.getReference();
        var target = (reference == null) ? element : links.resolve(reference.getSignature(), element, found.unit());
        if ((target instanceof VariableElement variable) && (variable.getConstantValue() != null)) {
            var constant = String.valueOf(variable.getConstantValue());
            return "<code>" + HTML.escape((variable.getConstantValue() instanceof String) ? "\"" + constant + "\"" : constant) + "</code>";
        }
        return (reference == null) ? "" : link(reference.getSignature(), null, true);
    }

    private static String snippet(SnippetTree snippet) {
        if (snippet.getBody() == null) {
            return "<p><i>The example is in a file of its own.</i></p>";
        }
        var text = SNIPPET_MARKUP.matcher(snippet.getBody().getBody()).replaceAll("").stripIndent().stripTrailing();
        return "<pre>" + HTML.escape(text.startsWith("\n") ? text.substring(1) : text) + "</pre>";
    }

    /**
     * A link to what a reference refers to, labelled {@code label} (HTML) or as the reference shows; only the label when
     * it goes nowhere known.
     */
    private String link(String reference, String label, boolean code) {
        var shown = (label == null) ? HTML.escape(shown(reference)) : label;
        var text = code ? "<code>" + shown + "</code>" : shown;
        var target = links.resolve(reference, element, found.unit());
        var key = (target == null) ? null : DocLinks.key(target);
        return (key == null) ? text : anchor(key, text);
    }

    static String anchor(String key, String html) {
        return "<a href=\"" + Documentation.LINK + HTML.escape(key) + "\">" + html + "</a>";
    }

    /**
     * A reference as Javadoc shows it: {@code List.size()} for {@code java.util.List#size()}.
     */
    private static String shown(String reference) {
        var hash = reference.indexOf('#');
        if (hash == 0) {
            return reference.substring(1);
        }
        var type = (hash < 0) ? reference : reference.substring(0, hash);
        var simple = type.replaceFirst("^(?:[a-z][\\w]*[./])+", "");
        return (hash < 0) ? simple : simple + "." + reference.substring(hash + 1);
    }
}
