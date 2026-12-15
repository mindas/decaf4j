package decaf4j.diff;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Compares two versions of one line word by word, to show which characters changed. A line is cut into words (runs of
 * letters, digits and underscores), runs of whitespace, and single other characters; the word sequences are compared
 * with {@link EditScript}, and changed words become character ranges.
 */
public final class InlineDiff {

    /**
     * Changed character ranges of each line as (start, end) pairs, and how alike the lines are, from 0 to 1.
     */
    public value record Result(int[] left, int[] right, double similarity) {
    }

    private value record Word(int start, int end, String text) {
    }

    private InlineDiff() {
    }

    public static Result compare(String left, String right, WhitespaceMode mode) {
        var leftWords = words(left, mode);
        var rightWords = words(right, mode);
        var ids = new HashMap<String, Integer>();
        var leftIds = idsOf(leftWords, ids);
        var rightIds = idsOf(rightWords, ids);
        var hunks = EditScript.compute(leftIds, rightIds, -1);
        var leftChanged = new boolean[leftWords.size()];
        var rightChanged = new boolean[rightWords.size()];
        for (var hunk : hunks) {
            for (var i = hunk.fromStart(); i < hunk.fromEnd(); i++) {
                leftChanged[i] = true;
            }
            for (var i = hunk.toStart(); i < hunk.toEnd(); i++) {
                rightChanged[i] = true;
            }
        }
        var same = countUnchanged(leftWords, leftChanged) + countUnchanged(rightWords, rightChanged);
        var total = length(leftWords) + length(rightWords);
        var similarity = (total == 0) ? 1.0 : (double) same / total;
        return new Result(ranges(left, leftWords, leftChanged), ranges(right, rightWords, rightChanged), similarity);
    }

    private static List<Word> words(String line, WhitespaceMode mode) {
        var words = new ArrayList<Word>();
        var contentEnd = line.stripTrailing().length();
        var i = 0;
        while (i < line.length()) {
            var c = line.charAt(i);
            var end = i + 1;
            if (isWordChar(c)) {
                while ((end < line.length()) && isWordChar(line.charAt(end))) {
                    end++;
                }
            } else if (Character.isWhitespace(c)) {
                while ((end < line.length()) && Character.isWhitespace(line.charAt(end))) {
                    end++;
                }
            }
            if (mode.counts(c, i >= contentEnd)) {
                words.add(new Word(i, end, line.substring(i, end)));
            }
            i = end;
        }
        return words;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || (c == '_');
    }

    private static int[] idsOf(List<Word> words, HashMap<String, Integer> ids) {
        var result = new int[words.size()];
        for (var i = 0; i < result.length; i++) {
            var text = words.get(i).text();
            var id = ids.get(text);
            if (id == null) {
                id = ids.size();
                ids.put(text, id);
            }
            result[i] = id;
        }
        return result;
    }

    private static int countUnchanged(List<Word> words, boolean[] changed) {
        var count = 0;
        for (var i = 0; i < words.size(); i++) {
            if (!changed[i]) {
                count += words.get(i).text().length();
            }
        }
        return count;
    }

    private static int length(List<Word> words) {
        var total = 0;
        for (var word : words) {
            total += word.text().length();
        }
        return total;
    }

    /**
     * Joins changed words into ranges; a gap of whitespace between two changed words is joined too.
     */
    private static int[] ranges(String line, List<Word> words, boolean[] changed) {
        var ranges = new ArrayList<int[]>();
        for (var i = 0; i < words.size(); i++) {
            if (!changed[i]) {
                continue;
            }
            var word = words.get(i);
            if (!ranges.isEmpty() && line.substring(ranges.getLast()[1], word.start()).isBlank()) {
                ranges.getLast()[1] = word.end();
            } else {
                ranges.add(new int[] {word.start(), word.end()});
            }
        }
        var flat = new int[ranges.size() * 2];
        for (var i = 0; i < ranges.size(); i++) {
            flat[2 * i] = ranges.get(i)[0];
            flat[(2 * i) + 1] = ranges.get(i)[1];
        }
        return flat;
    }
}
