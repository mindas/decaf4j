package decaf4j.models;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * What Find looks for in a text: the text typed, matched as it is or as a regular expression (Java's
 * {@link Pattern}), with or without regard to case, anywhere or only as whole words. A regular expression may match
 * across lines; {@code ^} and {@code $} match at the start and end of each line. Matches of no text, such as those of
 * {@code ^} or {@code x*}, are not counted.
 *
 * <p>A replacement is taken as it is, unless the search is a regular expression: then {@code $1} or {@code ${name}}
 * stand for what a group matched, and {@code \$} for a dollar sign, as in {@link Matcher#appendReplacement}.
 */
public value record TextSearch(String query, boolean matchCase, boolean wholeWords, boolean regex) {

    /**
     * Where a match is in the text: from {@code start} up to, not including, {@code end}.
     */
    public value record Match(int start, int end) {
    }

    /**
     * What Replace All did: the part of the text from {@code start} to {@code end} becomes {@code text}, which replaced
     * {@code count} matches.
     */
    public value record Replaced(int start, int end, String text, int count) {
    }

    public TextSearch {
        query = (query == null) ? "" : query;
    }

    /**
     * Why the search cannot run, as when its regular expression is not one, or null when it can.
     */
    public String problem() {
        if (query.isEmpty()) {
            return null;
        }
        try {
            pattern();
            return null;
        } catch (PatternSyntaxException e) {
            return "Not a regular expression: " + e.getDescription() + ((e.getIndex() >= 0) ? " at " + (e.getIndex() + 1) : "");
        }
    }

    /**
     * Why a text cannot replace this search's matches, as when it names a group the regular expression does not have, or
     * null when it can. Only a regular expression's replacement can be wrong.
     */
    public String replacementProblem(String replace) {
        if (!regex || query.isEmpty() || (problem() != null)) {
            return null;
        }
        // An empty alternative matches the empty text with the search's groups unset, which is enough to check a
        // replacement's references to them.
        var pattern = pattern();
        Matcher matcher;
        try {
            matcher = Pattern.compile("(?:" + pattern.pattern() + ")|", pattern.flags()).matcher("");
        } catch (PatternSyntaxException _) {
            // As when the expression ends in a comment: the replacement is checked when it is made.
            return null;
        }
        try {
            if (matcher.find()) {
                matcher.appendReplacement(new StringBuilder(), replace);
            }
            return null;
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            return "Cannot replace with \"" + replace + "\": " + e.getMessage();
        }
    }

    /**
     * The search as a pattern. Throws {@link PatternSyntaxException} when its regular expression is not one.
     */
    public Pattern pattern() {
        var expression = regex ? query : Pattern.quote(query);
        if (wholeWords) {
            expression = "(?<![\\w$])(?:" + expression + ")(?![\\w$])";
        }
        var flags = Pattern.MULTILINE;
        if (!matchCase) {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        return Pattern.compile(expression, flags);
    }

    /**
     * The matches in a text, in order, at most {@code limit} of them; none when nothing is typed or the search cannot
     * run.
     */
    public List<Match> find(CharSequence text, int limit) {
        var found = new ArrayList<Match>();
        if (query.isEmpty() || (problem() != null)) {
            return found;
        }
        var matcher = pattern().matcher(text);
        while ((found.size() < limit) && matcher.find()) {
            if (matcher.end() > matcher.start()) {
                found.add(new Match(matcher.start(), matcher.end()));
            }
        }
        return found;
    }

    /**
     * What a match is replaced with. Throws {@link IllegalArgumentException}, saying why, when a regular expression's
     * replacement names a group it does not have.
     */
    public String replacement(CharSequence text, Match match, String replace) {
        var matcher = pattern().matcher(text);
        if (!matcher.find(match.start()) || (matcher.start() != match.start()) || (matcher.end() != match.end())) {
            throw new IllegalArgumentException("The text changed: search again");
        }
        var result = new StringBuilder();
        try {
            matcher.appendReplacement(result, regex ? replace : Matcher.quoteReplacement(replace));
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Cannot replace with \"" + replace + "\": " + e.getMessage(), e);
        }
        // appendReplacement also appends the text before the match.
        return result.substring(match.start());
    }

    /**
     * Replaces every match in a text, as one change: the part from the first match to the end of the last. Null when
     * nothing matches. Throws {@link IllegalArgumentException} as {@link #replacement} does.
     */
    public Replaced replaceAll(CharSequence text, String replace) {
        var matches = find(text, Integer.MAX_VALUE);
        if (matches.isEmpty()) {
            return null;
        }
        var start = matches.getFirst().start();
        var end = matches.getLast().end();
        var matcher = pattern().matcher(text);
        var replacement = regex ? replace : Matcher.quoteReplacement(replace);
        var result = new StringBuilder();
        var count = 0;
        try {
            while (matcher.find()) {
                // A match of no text is left as it is: the next replacement copies the text it is in.
                if (matcher.end() > matcher.start()) {
                    matcher.appendReplacement(result, replacement);
                    count++;
                }
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Cannot replace with \"" + replace + "\": " + e.getMessage(), e);
        }
        // The result holds the text from the start up to the end of the last match, replaced.
        return new Replaced(start, end, result.substring(start), count);
    }
}
