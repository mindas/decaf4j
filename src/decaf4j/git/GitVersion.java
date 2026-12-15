package decaf4j.git;

import java.util.regex.Pattern;

/**
 * A git release number, read from {@code git version}: "git version 2.39.3 (Apple Git-145)" and
 * "git version 2.45.1.windows.1" both work.
 */
public value record GitVersion(int major, int minor, int patch) implements Comparable<GitVersion> {

    private static final Pattern NUMBER = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

    public static GitVersion parse(String text) throws GitException {
        var matcher = NUMBER.matcher(text);
        if (!matcher.find()) {
            throw new GitException("Cannot read git's version from \"" + text + "\"", null);
        }
        var patch = (matcher.group(3) == null) ? 0 : Integer.parseInt(matcher.group(3));
        return new GitVersion(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)), patch);
    }

    @Override
    public int compareTo(GitVersion other) {
        if (major != other.major) {
            return Integer.compare(major, other.major);
        }
        if (minor != other.minor) {
            return Integer.compare(minor, other.minor);
        }
        return Integer.compare(patch, other.patch);
    }

    @Override
    public String toString() {
        return major + "." + minor + "." + patch;
    }
}
