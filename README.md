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

### Running tests

Run icons beside JUnit tests and their classes run or debug them, and show afterwards how each went. **Run Current File**
runs the test at the caret; the project tree's menu runs a folder's tests. The results show each test's own output and,
for a failed comparison, the difference between what was expected and what came; the run panel's buttons run only the
failed ones again. JUnit 3 to 6 work, compiled by the project's Maven, Gradle or sbt build, or by decaf4j itself in a
project without one.

The JUnit Platform's launcher, which Maven and Gradle add only while they run tests, is taken from the cache the project's
JUnit is in. When it isn't there, Gradle or Maven downloads it.

### Documentation and parameters

**Quick Documentation** (Ctrl+Q; F1 on macOS) shows the Javadoc of the name at the caret, as does resting the mouse on a
name. **Parameter Info** (Ctrl+P) shows what a call takes, as typing its arguments does. Settings › Code Editing turns off
what shows by itself. Library classes have documentation when their sources were imported with them, and the JDK's when
the JDK has its `src.zip`.

### Writing and editing code

- **Generate** (Alt+Insert; Cmd+N on macOS) writes a constructor, getters and setters, `equals()` and `hashCode()`, or
  `toString()` for the fields you choose. **Override Methods** (Ctrl+O) and **Implement Methods** (Ctrl+I) list what the
  class inherits; type a few letters and press Enter.
- **Alt+Enter** on a name that doesn't exist yet creates it: a method, constructor, local variable, field, constant, or a
  class in a new file. On a class that lacks methods it implements them.
- **Live templates**: type an abbreviation such as `sout`, `fori`, `iter` or `ifn` and press Tab, then Tab again to go
  through what there is to fill in. Ctrl+J lists them. **Surround With** (Ctrl+Alt+T) puts the selection in an `if`, a
  `try` and so on. The templates can't be changed yet.
- **Several carets**: Alt+J adds the next place the selection is at, Ctrl+Alt+Shift+J all of them, Alt+Shift+click one
  anywhere, and a drag with Ctrl+Alt+Shift selects columns. Escape leaves one.
- **Lines**: Ctrl+D duplicates, Ctrl+Y deletes, Ctrl+Shift+J joins, and Ctrl+Shift+Up and Down move a statement or a
  method. Ctrl+W extends the selection step by step, and Ctrl+Shift+W shrinks it.

These keys are IntelliJ IDEA's Windows and Linux ones; Settings › Keymap shows yours.

### Changing a program while debugging it

**Run › Reload Changed Classes** (Ctrl+F9) saves and compiles the files changed since the program started, and puts their
code into it without a restart. A method that is running goes on with its old code until it is called again.

A JVM takes changes inside methods only. When you add or remove a method, a field or a lambda, nothing is reloaded and the
console says why. This can also happen to classes that the project's build changes after compiling them, as Ebean does.

### Local history

decaf4j keeps what each file of a project was before it changed, whether you saved it, another program or an agent wrote
it, or it was deleted, apart from git. File › Local History shows the versions of a file, of selected lines, or of the
whole project, puts back a file, a folder or a single difference, and undoes one change while keeping later ones.

- It goes back 7 days unless Settings › Code Editing says otherwise, and is kept in `~/.cache/decaf4j/local-history`,
  readable only by you. Clearing that folder clears the history.
- It includes whatever is in the project folder, files git ignores too, such as a `.env` with passwords.
- Build output (`target`, `build`, `out` and the like) is left out. Of binary files and files over 2 MB, only the times
  they changed are kept.
- Settings › Background Work, or Project Settings for one project, turns it off.

### Profiling a running program

The **Profile** menu works on any JVM you run (Java 11 or newer), whether or not decaf4j started it, with no flags or agent:

- **Threads of a Running Program** shows what each thread does second by second, with its CPU and stack. Click the
  timeline to see an earlier moment. **Locks** shows who holds up whom, and deadlocks.
- **Memory Snapshot of a Running Program** writes the heap to an `.hprof` file and opens it: likely leaks, classes, the
  objects that keep the most in memory, duplicate strings, and why an object is in memory. The program stands still while
  the file is written. The file holds whatever the program had in memory, passwords included, so take care where it goes.
- **Open Snapshot, Recording or Thread Dump** opens an `.hprof` file, or a text file with `jstack` or `jcmd Thread.print` output in it.

Reading a snapshot takes about 10 seconds and up to twice the file's size in memory for each gigabyte. That memory is not
part of the Java heap, so `-Xmx` doesn't limit it. Virtual threads that are waiting are not listed among the threads.

### Recording a program on a server

**Profile › Record a Program on a Server** shows what slows a running program: where it uses CPU, which locks, servers and
files it waits for, what it allocates, and its garbage collections. The program's own JVM (Java 11 or newer) does the
recording with its Flight Recorder. Nothing is installed on the server and the program isn't restarted. It costs about 1 %.

1. Enter the server as you would give it to `ssh`: a name from `~/.ssh/config`, or `user@host`. Leave it blank for this
   computer (Linux). A jump host in your ssh configuration is used, or enter one.
2. Choose the program and press **Record**. The first results show after 10 seconds; **Look Again** brings newer ones.
3. Drag over the timeline to see only that part of the time. Double-click a finding or a bar to open its source line.
4. **Stop**, or closing the window, ends the recording and removes its files from the server. If the connection is lost,
   it ends by itself after the time you set (30 minutes unless you change it).

What it needs, and what to know:

- `ssh` must connect without asking for anything, so use a key and an agent. Try it in a terminal once first.
- The server must be Linux, with Perl, Python or `jcmd`. A slim container without any of them needs **Use sudo there**.
- Programs of other users need **Use sudo there**, with a `sudo` that asks for no password. Programs in Docker need that, or
  a user who may run `docker`. This includes ECS on EC2 instances you can `ssh` to. ECS on Fargate isn't supported yet.
- Up to 64 MB are kept in the program's `/tmp`; the oldest goes first. It needs about 330 MB free there.
- Waits under 10 ms are not recorded. You see which line waits for a database, not the SQL it runs.
- Environment variables, system properties and command lines are left out, as passwords are often in them. If something
  else records the same JVM, its events come along, and may have them. The window says so.
- On Java 15 and older, allocations are recorded only if you ask, as they cost more there.

**Open Snapshot, Recording or Thread Dump** opens any `.jfr` file, such as one a colleague made with `jcmd`.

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
