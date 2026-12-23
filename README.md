<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/logo/lockup-dark.svg">
  <img alt="decaf4j" src="assets/logo/lockup-light.svg" height="96">
</picture>

# decaf4j

A proof-of-concept Java IDE built on Swing. Its editor is drawn through Java2D's OpenGL pipeline, and FlatLaf styles
the rest of the interface. You don't need a build tool: the scripts in this folder download what decaf4j needs and
compile it with `javac`.

## Starting decaf4j on macOS

### What you need

- A Mac with Apple Silicon (M1 or later). On an Intel Mac, see [Using another JDK](#using-another-jdk).
- Internet access on the first run, to download the JDK and libraries.
- Optional: `git`, `gh`, `mvn`, `gradle` or `sbt` on your `PATH`, for decaf4j's Git, GitHub and build-import
  features.

You don't need Java installed. decaf4j runs on a JDK 28 early-access build that it downloads itself.

### From a terminal

```sh
git clone https://github.com/mindas/decaf4j.git
cd decaf4j
./run.sh
```

The first run takes a minute or so. It:

1. downloads the JDK 28 build pinned in `jdk.txt` into `~/.cache/decaf4j/jdk`, checking its SHA-256;
2. downloads the libraries listed in `deps.txt` from Maven Central into `lib/`, checking each one's SHA-1;
3. compiles `src/` into `out/`.

Later runs skip all three steps unless something changed, and the window opens almost straight away.

To open something specific:

```sh
./run.sh ~/projects/foo                            # open a folder as the project
./run.sh ~/projects/foo/pom.xml                    # the same, from its build file
./run.sh --diff LEFT RIGHT                         # compare two files, and edit the right one
./run.sh --merge BASE OURS THEIRS --output FILE    # three-way merge
```

With several monitors, the window opens on the one your terminal is on. On macOS or Wayland, or without `xprop` and
`xwininfo`, it opens on the one the mouse pointer is on.

### As a Mac app (Dock, Spotlight, Finder)

You can't keep the window that `./run.sh` opens in the Dock: macOS sees it as `java`, so the pinned icon opens
nothing. Make a real app instead:

```sh
./mac-app.sh                 # creates ~/Applications/decaf4j.app
./mac-app.sh /Applications   # or in another folder
```

Then open **decaf4j** from Spotlight, Launchpad or Finder, right-click its Dock icon and choose
**Options › Keep in Dock**.

Things to know about the app:

- It doesn't contain decaf4j. It runs `run.sh` from this folder, so it always starts the current code here and
  rebuilds when the code changes. Run `./mac-app.sh` again only if you move or rename this folder.
- It starts through your login shell, so it gets the `PATH` and `JAVA_HOME` from your `.zshrc` and finds
  `git`, `mvn` and the rest just as a terminal does.
- What decaf4j prints goes to `~/Library/Logs/decaf4j.log`. Look there first if the app doesn't open.
- It is a local launcher only. It isn't signed or notarized, so don't give it to other people.

## Options

### Using another JDK

`jdk.txt` pins JDK 28 builds for Apple Silicon Macs and for Linux. On an Intel Mac, or to try another build,
download a JDK 28 from [jdk.java.net/28](https://jdk.java.net/28) and point `BENCH_JDK` at its home folder:

```sh
BENCH_JDK=~/jdks/jdk-28.jdk/Contents/Home ./run.sh
```

`./update-jdk.sh` moves the pin in `jdk.txt` to the newest early-access build, and the next run downloads it.

### JVM flags

Extra JVM flags go in `JAVA_OPTS`. For example, to use Java2D's default drawing pipeline instead of OpenGL, which can
help if the window draws incorrectly:

```sh
JAVA_OPTS="-Dsun.java2d.opengl=false" ./run.sh
```

## Troubleshooting

- **`usage: sha1sum [-bctwz] [files ...]` on the first run.** Your copy of `build.sh` is older than the fix for the
  BSD checksum tools that newer macOS includes. Pull the latest code.
- **`jdk.txt has no JDK for macos-x64`.** You're on an Intel Mac. See [Using another JDK](#using-another-jdk).
- **A download fails halfway.** Run `./run.sh` again. It skips whatever already downloaded and passed its checksum, and downloads the rest again.
- **decaf4j uses a lot of CPU.** Click **CPU** at the right of the status bar, or choose Window › Activity Monitor. It
  lists what is using the CPU, such as Java analysis, indexing, git or a terminal's programs, and the project each one
  works for. Work marked with a box can be turned off for that project there. Right-click it to turn it off in every
  project. File › Settings › Background Work and File › Project Settings › Background Work also have these switches.
- **The Dock shows Java's icon.** Start decaf4j with `./run.sh` or `decaf4j.app`, not by running `java` yourself.

## License

See [LICENSE](LICENSE) and [NOTICE](NOTICE).
