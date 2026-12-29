package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import com.google.common.io.MoreFiles;
import decaf4j.analysis.Completions;
import decaf4j.analysis.DataFlow;
import decaf4j.analysis.Declaration;
import decaf4j.analysis.Documentation;
import decaf4j.analysis.FileAnalysis;
import decaf4j.analysis.Generate;
import decaf4j.analysis.Generated;
import decaf4j.analysis.ImportNeeds;
import decaf4j.analysis.Inspection;
import decaf4j.analysis.JavaAnalyzer;
import decaf4j.analysis.JavaSetup;
import decaf4j.analysis.ParameterInfo;
import decaf4j.buildtools.BuildTool;
import decaf4j.buildtools.Jdk;
import decaf4j.controllers.BuildController;
import decaf4j.controllers.DatabaseController;
import decaf4j.controllers.DiskController;
import decaf4j.controllers.GitController;
import decaf4j.controllers.JavaController;
import decaf4j.controllers.LocalHistoryController;
import decaf4j.controllers.NavigationController;
import decaf4j.controllers.ProjectController;
import decaf4j.controllers.ProjectWatcher;
import decaf4j.controllers.RunController;
import decaf4j.controllers.SearchController;
import decaf4j.database.DatabaseKind;
import decaf4j.debug.Breakpoints;
import decaf4j.debug.DebugSession;
import decaf4j.debug.Frame;
import decaf4j.debug.Pause;
import decaf4j.format.ImportOptimizer;
import decaf4j.format.JavaFormatter;
import decaf4j.flight.FlightRecording;
import decaf4j.git.BlameLine;
import decaf4j.git.Branch;
import decaf4j.git.ChangedFile;
import decaf4j.git.Commit;
import decaf4j.git.Git;
import decaf4j.git.GitException;
import decaf4j.git.GitHub;
import decaf4j.git.Operation;
import decaf4j.git.Repository;
import decaf4j.git.Status;
import decaf4j.models.CacheFolder;
import decaf4j.models.DiskState;
import decaf4j.models.Document;
import decaf4j.models.FileSearch;
import decaf4j.models.IdeSettings;
import decaf4j.models.IdeSettings.ReopenProjects;
import decaf4j.models.Library;
import decaf4j.models.Location;
import decaf4j.models.Pos;
import decaf4j.models.ProjectFiles;
import decaf4j.models.RecentProjects;
import decaf4j.models.Terminals;
import decaf4j.models.Work;
import decaf4j.models.Workspace;
import decaf4j.navigation.ClassSearch;
import decaf4j.navigation.LibraryIndex;
import decaf4j.navigation.Resolver;
import decaf4j.navigation.SymbolIndex;
import decaf4j.profile.StackLine;
import decaf4j.run.ConsoleLinks;
import decaf4j.run.JavaFiles;
import decaf4j.run.Launch;
import decaf4j.run.RunConfiguration;
import decaf4j.run.RunConfigurations;
import decaf4j.testing.TestResults;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.FlowLayout;
import java.awt.GraphicsConfiguration;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Taskbar;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.DefaultComboBoxModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import javax.swing.filechooser.FileFilter;

/**
 * A project window: the project tree on the left, editor tabs on the right, the git or run panel below them when
 * shown, and a status bar with the current branch at the bottom. Indexing, navigation, git, Maven or Gradle builds and
 * running programs are left to {@link ProjectController}, {@link NavigationController}, {@link GitController},
 * {@link BuildController} and {@link RunController}; this class wires them to Swing.
 *
 * <p>Several windows can be open, one per project folder (each worktree of a repository is a folder of its own); the
 * application ends when the last one closes.
 */
public final class IdeFrame extends JFrame implements CodeEditor.Host, NavigationController.Workbench {

    private static final int MENU_MASK = CodeEditor.MENU_MASK;
    private static final String WELCOME_CARD = "welcome";
    private static final String TABS_CARD = "tabs";

    /**
     * A name that may be a class's, for Alt+Enter to offer imports for.
     */
    private static final Pattern CLASS_NAME = Pattern.compile("[A-Z][A-Za-z0-9_$]*");

    private static final String NAME = "decaf4j";
    private static final int GIT_PANEL_HEIGHT = 320;
    private static final String GIT_CARD = "git";
    private static final String RUN_CARD = "run";
    private static final String SEARCH_CARD = "search";
    private static final String DATA_FLOW_CARD = "dataFlow";
    private static final String DATABASE_CARD = "database";
    private static final String TERMINAL_CARD = "terminal";
    private static final String WORKTREES_CARD = "worktrees";
    private static final String ACTIVITY_CARD = "activity";
    private static final int DATABASE_PANEL_WIDTH = 320;
    private static final int DISK_CHECK_MS = 2000;

    /**
     * How long typing must pause before javac analyses the file again.
     */
    private static final int ANALYSIS_DELAY_MS = 400;

    /**
     * How long code completion's messages stay in the status bar.
     */
    private static final int COMPLETION_MESSAGE_MS = 4000;

    private static final String COMPLETING = "Working out what fits here…";

    /**
     * Asks the user to choose one of some options, returning its index, or -1 when they chose none.
     */
    @FunctionalInterface
    interface Questions {
        int ask(String title, String message, List<String> options);
    }

    /**
     * The open project windows; touched only on the event dispatch thread.
     */
    private static final List<IdeFrame> WINDOWS = new ArrayList<>();

    /**
     * Whether File › Exit is closing every window, so their projects are opened again at the next start; touched only on
     * the event dispatch thread.
     */
    private static boolean exiting;

    /**
     * The project whose window came to the front last, so a window coming to the front again does not write the list of
     * recent projects again.
     */
    private static Path lastUsed;

    /**
     * File › Open Recent, filled in each time it opens, as another window may have opened a project since.
     */
    private final JMenu recentMenu = new JMenu("Open Recent");

    private final ProjectController project = new ProjectController(this::showMessage);
    private final BuildController build = new BuildController(new BuildView());
    private final NavigationController navigation = new NavigationController(project.index(), build::libraries, this);
    private final JTabbedPane tabs = new JTabbedPane();
    private final Map<IdeAction, JMenuItem> actionItems = new EnumMap<>(IdeAction.class);

    /**
     * The keys bound in the window beyond the menu items' accelerators, removed when the keymap changes.
     */
    private final List<KeyStroke> extraKeys = new ArrayList<>();
    private final ProjectTree tree = new ProjectTree(this::openFile, this::openLibraryType);
    private final CardLayout cards = new CardLayout();
    private final JPanel center = new JPanel(cards);
    private final JLabel message = new JLabel(" ");
    private final JLabel info = new JLabel(" ");
    private final JLabel branch = new JLabel();

    /**
     * The worktree switcher in the status bar: this window's worktree, shown when the repository has more than one.
     */
    private final JLabel worktree = new JLabel();

    /**
     * The status bar's notice of the terminals that wait for the user where they cannot see them; a click goes to one.
     */
    private final JLabel waitingNotice = new JLabel();

    /**
     * The spinning wheel in the status bar while work the user may be waiting on runs in the background.
     */
    private final ActivityIndicator activity = new ActivityIndicator();
    private final GitController git = new GitController(Git.system(), GitHub.system(), new GitView());
    private final GitActions gitActions = new GitActions(this, git);
    private final GitPanel gitPanel = new GitPanel(gitActions);
    private final RunController runs = new RunController(new RunView());
    private final TestTool tests = new TestTool(this);
    private final LocalHistoryController history = new LocalHistoryController(this::showMessage);
    private final LocalHistoryTool historyTool = new LocalHistoryTool(this, history);
    private final RunPanel runPanel = new RunPanel(new ConsoleActions(), new Debugging(), tests);
    private final SearchController searches = new SearchController();
    private final ProfilerTool profiler = new ProfilerTool(this, new ProfilerHost());
    private final DiskController disks = new DiskController();
    private final ProjectWatcher watcher = new ProjectWatcher(this::projectChanged);
    private final JavaController java = new JavaController(project.index(), build::libraries, CacheFolder.of("java-signatures"));
    private final RefactorActions refactorActions = new RefactorActions(this, java);
    private final GenerateActions generateActions = new GenerateActions(this, java, refactorActions);

    /**
     * Analyses the file in the editor once typing pauses.
     */
    private final Timer analysisTimer = new Timer(ANALYSIS_DELAY_MS, _ -> analyze(activeTab()));

    /**
     * The last problem javac reported analysing, not said again until another comes.
     */
    private String analysisProblem;

    /**
     * The menu of declarations to go to that a gutter arrow, Go to Implementation or Go to Super Method showed last.
     */
    private JPopupMenu inheritanceMenu;
    private JPopupMenu contextMenu;

    /**
     * The context actions Alt+Enter last showed, for tests.
     */
    private JPopupMenu contextActions;
    private JPopupMenu tabMenu;

    /**
     * Set while a terminal's tab is added among the editor's without being chosen, so it does not take the keyboard.
     */
    private boolean addingQuietly;

    /**
     * Takes code completion's message out of the status bar once it has been read.
     */
    private final Timer completionMessageTimer = new Timer(COMPLETION_MESSAGE_MS, _ -> clearCompletionMessage());

    /**
     * The message code completion put in the status bar, cleared when its time is up unless another replaced it.
     */
    private String completionMessage;

    /**
     * Checks the open files on disk every few seconds; a check reads only the files whose time or size changed.
     */
    private final Timer diskTimer = new Timer(DISK_CHECK_MS, _ -> checkDisk());

    /**
     * Asks the user to choose; tests answer in its place.
     */
    private Questions questions = this::askInDialog;
    private final SearchPanel searchPanel = new SearchPanel(new SearchActions());
    private final TerminalPanel terminalPanel = new TerminalPanel(() -> project.root(), new TerminalPanel.Listener() {
        @Override
        public void allClosed() {
            terminalsClosed();
        }

        @Override
        public void waitingChanged(List<TerminalView> waiting, boolean more) {
            showWaiting(waiting, more);
        }

        @Override
        public void show(TerminalView view) {
            showTerminal(view);
        }
    });
    private final WorktreesPanel worktreesPanel = new WorktreesPanel(this, gitActions, terminalPanel);

    /**
     * Writes the terminal tabs kept for the project one after another, off the event dispatch thread.
     */
    private final ExecutorService terminalWrites = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("terminals").factory());

    /**
     * What the terminal tabs showed when they were last kept, as {@link #terminalsFingerprint} tells it.
     */
    private long lastTerminals;
    private final DataFlowView dataFlowView = new DataFlowView(new DataFlowActions());
    /**
     * The status bar's share of a processor decaf4j uses; a click shows the Activity Monitor.
     */
    private final JLabel cpuLink = new JLabel("CPU");
    private final ActivityMonitorPanel activityPanel = new ActivityMonitorPanel(new ActivityHost());
    private final Consumer<ActivityMonitor.Snapshot> cpuListener = this::showCpu;

    /**
     * The IDE's settings as last read, for which background work runs; read again when they change.
     */
    private IdeSettings ideSettings = IdeSettings.DEFAULT;

    /**
     * Whether the file in the editor is analysed as it changes, and the gutter's arrows down to what implements its
     * declarations are found: background work the settings may turn off.
     */
    private boolean analysisOn = true;
    private boolean markersOn = true;

    private final CardLayout bottomCards = new CardLayout();
    private final JPanel bottom = new JPanel(bottomCards);

    /**
     * The panel below the editor and, at its right, the button that hides it.
     */
    private final JPanel bottomArea = new JPanel(new BorderLayout());
    private final JButton hideBottomButton = new JButton(Icons.CLOSE);
    private final DefaultComboBoxModel<String> runChoices = new DefaultComboBoxModel<>();
    private final JComboBox<String> runChoice = new JComboBox<>(runChoices);
    private final JSplitPane verticalSplit;

    /**
     * The split between the editor and the Database tool window on its right.
     */
    private final JSplitPane rightSplit;

    /**
     * The project tree with its header, at the left of the editor; the split it is in, and how wide it was when last
     * hidden.
     */
    private final JPanel treeArea = new JPanel(new BorderLayout());
    private final JButton hideTreeButton = new JButton(Icons.CLOSE);
    private final JSplitPane treeSplit;
    private final int treeDividerSize;
    private int treeWidth = 280;
    private final DatabaseTool databaseTool = new DatabaseTool(new DatabaseHost(), this::hideDatabasePanel, this::hideBottom);
    private String bottomCard;
    private boolean listingRunChoices;
    private String pipeline = "";
    private String lastHead;

    /**
     * The git status of the project's files, as last read, which colours their names in the tree and the tabs.
     */
    private FileStatuses fileStatuses = FileStatuses.NONE;
    private String lastClassQuery = "";
    private GoToPopup classPopup;
    private String lastFileQuery = "";
    private GoToPopup filePopup;
    private String lastEverywhereQuery = "";
    private GoToPopup everywherePopup;
    private GoToLinePopup linePopup;
    private FindInFilesDialog.Options lastFindInFiles = FindInFilesDialog.Options.DEFAULT;
    private FindInFilesDialog findInFilesDialog;

    /**
     * The tab showing the line a debugged program stopped at, and the run that stopped, or null.
     */
    private EditorTab executionTab;
    private RunController.Run executionRun;
    private String lastAttachAddress = RunConfiguration.DEFAULT_DEBUG_ADDRESS;

    public IdeFrame() {
        super(NAME, Windows.configuration());
        FontZoom.install();
        // Agents in decaf4j's terminals drive it through these tools; started with the first window.
        AgentTools.start();
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        var doubleShift = DoubleShift.install(this, this::searchEverywhere);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                doubleShift.remove();
            }

            @Override
            public void windowOpened(WindowEvent event) {
                pipeline = pipelineName(getGraphicsConfiguration());
                updateInfo();
            }

            @Override
            public void windowClosing(WindowEvent event) {
                // Closing the last window ends decaf4j, which is asked about first; closing one of several is not.
                if ((WINDOWS.size() == 1) && !confirmExit()) {
                    return;
                }
                closeWindow();
            }

            @Override
            public void windowActivated(WindowEvent event) {
                // Files may have been changed or committed elsewhere while the window was in the background.
                git.refresh();
                checkDisk();
                worktreesPanel.windowActivated();
                noteUsed();
            }

            @Override
            public void windowDeactivated(WindowEvent event) {
                // Kept each time the window goes to the background, so the open files are not lost if decaf4j is killed.
                saveWorkspace();
                saveTerminals(false);
            }
        });
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        Theme.follow(tabs, this::colorTabs);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSABLE, true);
        tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TAB_CLOSE_CALLBACK, (IntConsumer) this::closeTab);
        tabs.addChangeListener(_ -> tabSelected());
        terminalPanel.setEditorArea(new TerminalTabs());
        tabs.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                tabPopup(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                tabPopup(event);
            }
        });
        center.add(welcome(), WELCOME_CARD);
        center.add(tabs, TABS_CARD);
        var treeScroll = new JScrollPane(tree);
        treeScroll.setBorder(BorderFactory.createEmptyBorder());
        treeArea.add(treeHeader(), BorderLayout.NORTH);
        treeArea.add(treeScroll, BorderLayout.CENTER);
        treeArea.setMinimumSize(new Dimension(0, 0));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, treeArea, center);
        split.setDividerLocation(treeWidth);
        treeSplit = split;
        treeDividerSize = split.getDividerSize();
        split.setBorder(BorderFactory.createEmptyBorder());
        DebugView.withoutF8(split);
        bottom.add(gitPanel, GIT_CARD);
        bottom.add(runPanel, RUN_CARD);
        bottom.add(searchPanel, SEARCH_CARD);
        bottom.add(dataFlowView, DATA_FLOW_CARD);
        bottom.add(databaseTool.results(), DATABASE_CARD);
        bottom.add(terminalPanel, TERMINAL_CARD);
        bottom.add(worktreesPanel, WORKTREES_CARD);
        bottom.add(activityPanel, ACTIVITY_CARD);
        bottom.setMinimumSize(new Dimension(0, 0));
        bottomArea.add(bottom, BorderLayout.CENTER);
        bottomArea.add(hideStrip(), BorderLayout.EAST);
        bottomArea.setMinimumSize(new Dimension(0, 0));
        bottomArea.setVisible(false);
        var databasePanel = databaseTool.panel();
        databasePanel.setMinimumSize(new Dimension(0, 0));
        databasePanel.setVisible(false);
        rightSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, split, databasePanel);
        rightSplit.setResizeWeight(1);
        rightSplit.setBorder(BorderFactory.createEmptyBorder());
        rightSplit.setDividerSize(0);
        DebugView.withoutF8(rightSplit);
        verticalSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, rightSplit, bottomArea);
        verticalSplit.setResizeWeight(1);
        verticalSplit.setBorder(BorderFactory.createEmptyBorder());
        verticalSplit.setDividerSize(0);
        DebugView.withoutF8(verticalSplit);
        add(verticalSplit, BorderLayout.CENTER);
        add(statusBar(), BorderLayout.SOUTH);
        ideSettings = readIdeSettings();
        ActivityMonitor.listen(cpuListener);
        followActivities();
        tree.onMenu(this::treeMenu);
        runs.useSourceRoots(() -> java.setup().sourceRoots());
        runs.useClasspath(() -> java.setup().classpath());
        setJMenuBar(menuBar());
        Keymap.follow(getRootPane(), this::applyKeymap);
        setSize(1400, 900);
        Windows.centreOnOpener(this);
        setIconImages(Logo.icons());
        WINDOWS.add(this);
        diskTimer.start();
        analysisTimer.setRepeats(false);
        completionMessageTimer.setRepeats(false);
    }

    /**
     * Opens a folder in a window of its own, or brings forward the window that already has it open.
     */
    public static IdeFrame openWindow(Path folder) {
        return openWindow(folder, false);
    }

    /**
     * Opens a folder in a window of its own, or brings forward the window that already has it open; with
     * {@code importAgreed} its Maven or Gradle build is imported without asking.
     */
    private static IdeFrame openWindow(Path folder, boolean importAgreed) {
        var root = folder.toAbsolutePath().normalize();
        for (var window : WINDOWS) {
            if (root.equals(window.project.root())) {
                window.toFront();
                window.requestFocus();
                if (importAgreed) {
                    window.build.reload();
                }
                return window;
            }
        }
        var window = new IdeFrame();
        var opener = Windows.opener(window);
        if (opener != null) {
            // Next to the window it was opened from, on its monitor, which the window was made for.
            window.setLocation(opener.getX() + 40, opener.getY() + 40);
        }
        window.setVisible(true);
        window.openProject(root, importAgreed);
        return window;
    }

    /**
     * Opens the project of a Maven, Gradle or sbt build and imports it without asking, since the user picked it to import:
     * {@code chosen} is its build file or its folder. It opens in this window when no project is open here (or this
     * one is that project), and in a window of its own otherwise.
     */
    void importProject(Path chosen) {
        var folder = (Files.isDirectory(chosen) ? chosen : chosen.getParent()).toAbsolutePath().normalize();
        if (BuildTool.of(folder) == null) {
            showText(
                "No Build to Import",
                folder + " has no Maven, Gradle or sbt build: no pom.xml, build.gradle, settings.gradle or build.sbt."
            );
            return;
        }
        if (folder.equals(project.root())) {
            build.reload();
        } else if (project.root() == null) {
            openProject(folder, true);
        } else {
            openWindow(folder, true);
        }
    }

    /**
     * Closes the windows whose project is in {@code folder}, as before deleting it; they ask about unsaved files.
     */
    static void closeWindowsUnder(Path folder) {
        for (var window : List.copyOf(WINDOWS)) {
            var root = window.project.root();
            if ((root != null) && root.startsWith(folder.toAbsolutePath().normalize())) {
                window.closeWindow();
            }
        }
    }

    public ProjectController project() {
        return project;
    }

    public NavigationController navigation() {
        return navigation;
    }

    GitActions gitActions() {
        return gitActions;
    }

    /**
     * The status bar's message, for tests.
     */
    String statusText() {
        return message.getText();
    }

    /**
     * The status bar's information about the file in the editor (caret, problems, language), for tests.
     */
    String infoText() {
        return info.getText();
    }

    /**
     * Shows this window's worktree in the status bar, when the repository has more than one.
     */
    private void showWorktree() {
        var rows = worktreesPanel.rows();
        var root = project.root();
        var mine = (root == null) ? null : worktreesPanel.rowOf(root);
        worktree.setVisible((rows.size() > 1) && (mine != null));
        if (mine != null) {
            worktree.setText(mine.name());
        }
    }

    /**
     * The worktree switcher's menu: each worktree of the repository with its branch and what its terminals do, this
     * window's checked; choosing another brings its window forward, opening one if need be.
     */
    JPopupMenu worktreePopup() {
        var menu = new JPopupMenu();
        var root = project.root();
        for (var row : worktreesPanel.rows()) {
            var label = row.name() + ((row.branch() == null) ? "" : "  [" + row.branch() + "]");
            var item = new JCheckBoxMenuItem(label, row.folder().equals(root));
            var urgent = worktreesPanel.mostUrgent(row);
            if (urgent != null) {
                item.setIcon(TerminalPanel.iconOf(urgent.state(), urgent.activity().exitCode()));
            }
            item.setEnabled(!row.git().prunable());
            item.addActionListener(_ -> {
                if (!row.folder().equals(root)) {
                    openWindow(row.folder());
                }
            });
            menu.add(item);
        }
        menu.addSeparator();
        menu.add(item(IdeAction.WORKTREES_PANEL.label(), null, this::showWorktrees));
        menu.add(item(IdeAction.NEW_WORKTREE.label(), null, () -> newWorktree(null, null)));
        return menu;
    }

    /**
     * What the status bar says about this window's worktree, empty when it is not shown.
     */
    String worktreeText() {
        return worktree.isVisible() ? worktree.getText() : "";
    }

    /**
     * What the status bar says about the branch, empty outside a repository.
     */
    String branchText() {
        return branch.isVisible() ? branch.getText() : "";
    }

    /**
     * The icon beside the branch in the status bar, for tests.
     */
    Icon branchIcon() {
        return branch.getIcon();
    }

    public EditorTab activeTab() {
        return (tabs.getSelectedComponent() instanceof EditorTab tab) ? tab : null;
    }

    /**
     * Shows a folder in the project tree and indexes its sources in the background. A Maven or Gradle build in it is
     * imported, after asking the first time.
     */
    public void openProject(Path folder) {
        openProject(folder, false);
    }

    /**
     * Opens a window listing the files that differ between {@code from} and the project's working tree, each opening
     * its diff, for the {@code --changes} start option.
     */
    public void showChangesSince(String from) {
        var root = project().root();
        Thread.ofVirtual().name("git-read").start(() -> {
            try {
                var files = Repository.find(Git.system(), root).changes(from, null);
                SwingUtilities.invokeLater(() -> new ChangesWindow(
                    from + " ↔ working tree",
                    gitActions,
                    files,
                    from,
                    null,
                    from,
                    "Working tree"
                ).setVisible(true));
            } catch (GitException e) {
                SwingUtilities.invokeLater(() -> showMessage("Git: " + e.getMessage()));
            }
        });
    }

    /**
     * Opens a project; {@code importAgreed} says the user already asked for its build to be imported.
     */
    void openProject(Path folder, boolean importAgreed) {
        var previous = project.root();
        if (previous != null) {
            saveWorkspace();
        }
        var root = project.open(folder);
        tree.setRoot(root);
        watcher.watch(root);
        lastHead = null;
        updateTitle();
        git.open(root);
        build.open(root, importAgreed, project.settings());
        terminalPanel.cpuOwner().rename(String.valueOf(root.getFileName()));
        history.open(root, ideSettings.historyDays(), project.settings().runs(Work.LOCAL_HISTORY, ideSettings));
        applyBackground();
        configureJava();
        tests.clear();
        runs.open(root);
        searches.open(root);
        runs.projectChanged(project.settings(), build.customClasspath());
        worktreesPanel.open(root);
        lastTerminals = 0;
        databaseTool.open(root);
        if (project.settingsProblem() != null) {
            showMessage(project.settingsProblem());
        }
        updateRecentProjects(recent -> {
            var changed = ((previous != null) && !previous.equals(root)) ? recent.withClosed(previous) : recent;
            return changed.withOpened(root);
        });
        restoreWorkspace(root);
        restoreTerminals(root);
    }

    /**
     * Opens the projects that were open when decaf4j last ended, as the IDE settings say: all of them, only the one used
     * last, or none ({@link ReopenProjects}). The first opens in {@code first} and the others in windows of their own,
     * each with the files it had open; those whose folder is gone are skipped. Returns false when none was opened.
     */
    public static boolean restoreSession(IdeFrame first) {
        ReopenProjects which;
        try {
            which = IdeSettings.load().reopenProjects();
        } catch (IOException | RuntimeException _) {
            which = ReopenProjects.ALL;
        }
        return restoreSession(first, which);
    }

    /**
     * Opens the projects that were open when decaf4j last ended, as {@code which} says; those it leaves closed are not
     * opened again at the next start either.
     */
    static boolean restoreSession(IdeFrame first, ReopenProjects which) {
        var recent = RecentProjects.load();
        var folders = switch (which) {
            case ALL -> recent.open();
            case LAST -> usedLast(recent);
            case NONE -> List.<Path>of();
        };
        if (which != ReopenProjects.ALL) {
            updateRecentProjects(now -> {
                var kept = now;
                for (var folder : now.open()) {
                    if (!folders.contains(folder)) {
                        kept = kept.withClosed(folder);
                    }
                }
                return kept;
            });
        }
        var opened = false;
        for (var folder : folders) {
            if (!Files.isDirectory(folder)) {
                continue;
            }
            if (!opened && (first.project.root() == null)) {
                first.openProject(folder);
            } else {
                openWindow(folder);
            }
            opened = true;
        }
        return opened;
    }

    /**
     * The project used last of those open when decaf4j ended, as a list of it alone, or none when none of their folders
     * is there: the first of them in the recent projects, which are in the order they were last used.
     */
    private static List<Path> usedLast(RecentProjects recent) {
        for (var folder : recent.projects()) {
            if (recent.open().contains(folder) && Files.isDirectory(folder)) {
                return List.of(folder);
            }
        }
        return recent.open().reversed().stream().filter(Files::isDirectory).limit(1).toList();
    }

    /**
     * Puts this window's project first among the recent projects, as the one used last, when its window comes to the
     * front; not while decaf4j ends, as windows come to the front only because others close.
     */
    private void noteUsed() {
        var root = project.root();
        if (exiting || (root == null) || root.equals(lastUsed)) {
            return;
        }
        lastUsed = root;
        updateRecentProjects(recent -> recent.open().contains(root) ? recent.withOpened(root) : recent);
    }

    /**
     * Opens again the files the project had open, at their carets, and chooses the tab that was chosen; files that are
     * gone are skipped.
     */
    private void restoreWorkspace(Path root) {
        var workspace = Workspace.load(root);
        EditorTab chosen = null;
        for (var open : workspace.files()) {
            if (!Files.isRegularFile(open.file())) {
                continue;
            }
            var tab = openFile(open.file(), false);
            if (tab == null) {
                continue;
            }
            restoreCaret(tab, open.caret());
            if (open.file().equals(workspace.selected())) {
                chosen = tab;
            }
        }
        if (chosen != null) {
            tabs.setSelectedComponent(chosen);
        }
    }

    /**
     * Puts a tab's caret back, scrolled into view once the tab is first shown: a tab not chosen is not laid out yet.
     */
    private static void restoreCaret(EditorTab tab, Pos caret) {
        var editor = tab.editor();
        editor.moveCaretTo(caret);
        if (editor.isShowing()) {
            // The first tab opened is shown at once; showPosition waits until it is laid out.
            editor.showPosition(caret, false);
            return;
        }
        editor.addHierarchyListener(new HierarchyListener() {
            @Override
            public void hierarchyChanged(HierarchyEvent event) {
                if (((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) && editor.isShowing()) {
                    editor.removeHierarchyListener(this);
                    editor.showPosition(editor.caret(), false);
                }
            }
        });
    }

    /**
     * Keeps the terminal tabs in the project's {@code .decaf4j} folder, to open them again with the project, or forgets
     * them when the user turned that off (Settings › Terminal). Going to the background, {@code closing} false, only
     * tabs that changed since they were last kept are kept again, and the file is written off the event dispatch thread;
     * closing, it is written before this returns.
     */
    private void saveTerminals(boolean closing) {
        var root = project.root();
        if ((root == null) || terminalWrites.isShutdown()) {
            // The window closing goes to the background too, after its terminals were kept.
            return;
        }
        if (!reopensTerminals()) {
            terminalWrites.execute(() -> forgetTerminals(root));
            return;
        }
        var fingerprint = terminalsFingerprint();
        if (closing || (fingerprint != lastTerminals)) {
            lastTerminals = fingerprint;
            var snapshot = terminalPanel.snapshot(worktreesPanel::againFor);
            terminalWrites.execute(() -> {
                try {
                    snapshot.save(root);
                } catch (IOException _) {
                    // A read-only project: its terminals are not opened again, which is all that is lost.
                }
            });
        }
        if (closing) {
            terminalWrites.shutdown();
            try {
                terminalWrites.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void forgetTerminals(Path root) {
        try {
            Terminals.forget(root);
        } catch (IOException _) {
            // A read-only project has no file to forget.
        }
    }

    /**
     * What the terminal tabs show, as a number that changes when they change.
     */
    private long terminalsFingerprint() {
        var fingerprint = 1L + terminalPanel.tabCount() + (31L * terminalPanel.views().size());
        for (var view : terminalPanel.views()) {
            fingerprint = (fingerprint * 31) + view.terminal().changes() + view.title().hashCode();
        }
        return fingerprint;
    }

    /**
     * Whether a project's terminal tabs are opened again with it, as the user chose in Settings › Terminal.
     */
    private static boolean reopensTerminals() {
        try {
            return IdeSettings.load().reopenTerminals();
        } catch (IOException | RuntimeException _) {
            return IdeSettings.DEFAULT.reopenTerminals();
        }
    }

    /**
     * Opens again the terminal tabs the project had when its window last closed, each under the lines it showed: a
     * shell in its folder, with the program it was running typed at its prompt, and an agent's running again where it
     * left off; the tool window shows if it showed.
     */
    private void restoreTerminals(Path root) {
        if (!reopensTerminals()) {
            return;
        }
        var kept = Terminals.load(root);
        var selected = -1;
        for (var i = 0; i < kept.tabs().size(); i++) {
            var tab = kept.tabs().get(i);
            TerminalView view;
            if (tab.agent()) {
                view = worktreesPanel.restore(tab.folder(), tab.running(), tab.history(), tab.editor());
            } else {
                view = terminalPanel.restoreShell(tab.name(), tab.folder(), tab.history(), tab.running());
                if ((view != null) && tab.editor()) {
                    terminalPanel.moveToEditor(view, false);
                }
            }
            if ((view != null) && !tab.editor() && ((i <= kept.selected()) || (selected < 0))) {
                selected = terminalPanel.tabCount() - 1;
            }
        }
        terminalPanel.selectIndex(selected);
        if (kept.shown() && (terminalPanel.tabCount() > 0)) {
            showBottom(TERMINAL_CARD);
        }
    }

    /**
     * Keeps the files open in this window, with their carets, in the project's {@code .decaf4j} folder; nothing is kept
     * when the project cannot be written.
     */
    void saveWorkspace() {
        var root = project.root();
        if (root == null) {
            return;
        }
        var files = new ArrayList<Workspace.OpenFile>();
        for (var i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof EditorTab tab) {
                files.add(new Workspace.OpenFile(tab.path(), tab.editor().caret()));
            }
        }
        var active = activeTab();
        try {
            new Workspace(files, (active == null) ? null : active.path()).save(root);
        } catch (IOException _) {
            // A read-only project: its files are not opened again, which is all that is lost.
        }
    }

    /**
     * Changes the list of recent projects as it is in the file now, as another window or another decaf4j may have
     * changed it; a list that cannot be written is left as it was.
     */
    private static void updateRecentProjects(UnaryOperator<RecentProjects> change) {
        try {
            change.apply(RecentProjects.load()).save();
        } catch (IOException _) {
            // The config folder cannot be written: the list stays as it was.
        }
    }

    /**
     * Fills File › Open Recent with the projects opened lately, most recent first, and Clear List.
     */
    private void fillRecentMenu() {
        recentMenu.removeAll();
        var recent = RecentProjects.load().projects();
        if (recent.isEmpty()) {
            var none = new JMenuItem("No recent projects");
            none.setEnabled(false);
            recentMenu.add(none);
            return;
        }
        var home = Path.of(System.getProperty("user.home"));
        for (var folder : recent) {
            var shown = folder.startsWith(home) ? "~/" + home.relativize(folder) : folder.toString();
            var name = (folder.getFileName() == null) ? shown : folder.getFileName().toString();
            var item = new JMenuItem("<html><b>" + SearchPanel.escape(name) + "</b>&nbsp;&nbsp;" + SearchPanel.escape(shown) + "</html>");
            item.setToolTipText(folder.toString());
            item.addActionListener(_ -> openRecent(folder));
            recentMenu.add(item);
        }
        recentMenu.addSeparator();
        var clear = new JMenuItem("Clear List");
        clear.setToolTipText("Forgets the projects opened lately, but for those open now");
        clear.addActionListener(_ -> {
            var openNow = new HashSet<Path>();
            for (var window : WINDOWS) {
                if (window.project.root() != null) {
                    openNow.add(window.project.root());
                }
            }
            updateRecentProjects(list -> list.clearedBut(openNow));
        });
        recentMenu.add(clear);
    }

    /**
     * Opens a recent project: in this window when it has none, else in a window of its own, or the window that has it
     * open already. A project whose folder is gone leaves the list.
     */
    void openRecent(Path folder) {
        if (!Files.isDirectory(folder)) {
            updateRecentProjects(recent -> recent.without(folder));
            showMessage("There is no folder " + folder + " any more: it is taken off the list");
            return;
        }
        if (project.root() == null) {
            openProject(folder);
        } else {
            openWindow(folder);
        }
    }

    JMenu recentMenu() {
        fillRecentMenu();
        return recentMenu;
    }

    /**
     * The libraries listed under "External Libraries", for tests.
     */
    ProjectTree projectTree() {
        return tree;
    }

    /**
     * What the project tree's menu offers for a file or folder.
     */
    JPopupMenu treeMenu(Path path) {
        var menu = new JPopupMenu();
        if (project.root() != null) {
            tests.addItems(menu, project.root(), path);
            if (menu.getComponentCount() > 0) {
                menu.addSeparator();
            }
            var item = new JMenuItem("Show Local History", Icons.HISTORY);
            item.addActionListener(_ -> historyTool.show(path));
            menu.add(item);
        }
        return menu;
    }

    /**
     * File › Local History: that of the file in the editor, or of the project when there is none.
     */
    LocalHistoryWindow showLocalHistory() {
        var tab = activeTab();
        return historyTool.show((tab == null) ? projectRoot() : tab.path());
    }

    LocalHistoryWindow showSelectionHistory() {
        var tab = activeTab();
        if (tab == null) {
            showMessage("Open a file to see the history of lines in it");
            return null;
        }
        return historyTool.showSelection(tab);
    }

    /**
     * The project's folder, absolute, or null.
     */
    Path projectRoot() {
        return (project.root() == null) ? null : project.root().toAbsolutePath().normalize();
    }

    String shorten(Path file) {
        return project.shorten(file).toString();
    }

    boolean isOpen(Path file) {
        return editorTabs().stream().anyMatch(tab -> tab.path().equals(file));
    }

    /**
     * Asks the user to choose; returns the choice's place among the options, or -1.
     */
    int ask(String title, String message, List<String> options) {
        return questions.ask(title, message, options);
    }

    /**
     * Keeps a file's unsaved edits, if it is open with any, in the local history, before they are given up.
     */
    void giveUpEdits(Path file) {
        for (var tab : editorTabs()) {
            if (tab.path().equals(file) && tab.document().isModified()) {
                history.discarded(file, tab.document().text());
            }
        }
    }

    /**
     * Shows in their tabs what files hold now, edits not saved given up.
     */
    void reloadOpen(Collection<Path> files) {
        for (var tab : editorTabs()) {
            if (files.contains(tab.path()) && Files.isRegularFile(tab.path())) {
                readAgain(tab);
            }
        }
        checkDisk();
        git.refresh();
    }

    LocalHistoryTool localHistory() {
        return historyTool;
    }

    /**
     * A tab for a file, whose gutter menu annotates it with git blame; a Java file's gutter also takes breakpoints, and
     * they move with its lines as it is edited.
     */
    private EditorTab newTab(Path path, Document document) {
        var tab = new EditorTab(path, document, this);
        tab.onChoice(this::previewChosen);
        tab.gutter().onToggleBlame(() -> toggleBlame(tab));
        tab.diskBar().setActions(new DiskBar.Actions() {
            @Override
            public void reload() {
                reloadFromDisk(tab);
            }

            @Override
            public void compare() {
                compareWithDisk(tab);
            }

            @Override
            public void keep(DiskState.Change change) {
                if (change instanceof DiskState.Changed changed) {
                    // A save then writes over the file without asking.
                    tab.setDiskState(changed.state());
                }
            }

            @Override
            public void close() {
                closeTab(tabs.indexOfComponent(tab));
            }
        });
        if (path.getFileName().toString().endsWith(".java")) {
            tab.gutter().onToggleBreakpoint(line -> runs.toggleBreakpoint(tab.path(), line + 1));
            tab.gutter().onEditBreakpoint(line -> editBreakpoint(tab.path(), line + 1));
            tab.gutter().onInheritanceClick((arrows, up, point) -> inheritanceClicked(tab, arrows, up, point));
            document.addListener((first, removed, inserted) -> runs.linesChanged(tab.path(), first, removed, inserted));
            tab.setBreakpoints(runs.breakpoints().conditions(path));
            tests.attach(tab);
        }
        databaseTool.attach(tab);
        if (CodeStyles.foldImports()) {
            tab.editor().foldImports();
        }
        return tab;
    }

    /**
     * Shows who last changed each line of a tab's file beside its line numbers, or closes those annotations.
     */
    void toggleBlame(EditorTab tab) {
        if (tab.gutter().hasBlame()) {
            tab.gutter().clearBlame();
        } else {
            annotate(tab, true);
        }
    }

    /**
     * Runs git blame on a tab's file, as it is in the tab (so unsaved edits show as not committed), and shows the
     * result in its gutter. {@code asked} says the user asked, so the status bar explains what happens; otherwise the
     * annotations are being brought up to date.
     */
    private void annotate(EditorTab tab, boolean asked) {
        var repo = git.repository();
        var path = tab.path();
        var name = path.getFileName().toString();
        if ((repo == null) || !path.startsWith(repo.workTree()) || build.libraries().isLibraryFile(path)) {
            if (asked) {
                showMessage(name + " is not in the project's git repository: there is nothing to annotate");
            }
            return;
        }
        var relative = repo.relative(path);
        var document = tab.document();
        var version = document.version();
        var contents = document.isModified() ? document.text() : null;
        if (asked) {
            showMessage("Annotating " + name + " with git blame…");
        }
        git.read(tab, repository -> repository.blame(relative, contents), lines -> {
            if (tabs.indexOfComponent(tab) < 0) {
                return;
            }
            if (document.version() != version) {
                // Edited while git ran: the lines no longer match.
                annotate(tab, false);
                return;
            }
            if (lines.isEmpty()) {
                tab.gutter().clearBlame();
                showMessage(name + " has nothing committed yet: there is nothing to annotate");
                return;
            }
            tab.gutter().setBlame(lines, this::showBlameCommit);
            if (asked) {
                showMessage("Annotated " + name + ": hover over a line's author for its commit, click to open it");
            }
        });
    }

    /**
     * Shows the commit that last changed a line in the git panel.
     */
    private void showBlameCommit(BlameLine line) {
        git.read(repository -> repository.log(List.of(line.commit()), 1, null), commits -> {
            if (!commits.isEmpty()) {
                gitActions.showCommitInPanel(commits.getFirst());
            }
        });
    }

    /**
     * Opens the git panel on a commit's changed files, with its author, time and message.
     */
    void showCommitInPanel(Commit commit, String message, List<ChangedFile> files) {
        gitPanel.showCommit(commit, message, files);
        showGitPanel(GitPanel.COMMIT);
    }

    /**
     * The git panel at the bottom, for tests.
     */
    GitPanel gitPanel() {
        return gitPanel;
    }

    /**
     * Opens a library type's source, copied out of its sources jar, or the outline of its class when it has none.
     */
    void openLibraryType(LibraryIndex.Type type) {
        try {
            openFile(build.libraries().open(type));
        } catch (IOException e) {
            showMessage("Cannot open " + type.qualifiedName() + ": " + e.getMessage());
        }
    }

    /**
     * Opens a file in a tab, or selects its tab if it is already open. Returns null when the file cannot be read.
     */
    public EditorTab openFile(Path file) {
        return openFile(file, true);
    }

    /**
     * Opens a file in a tab, or finds its tab if it is already open; with {@code select}, the tab is chosen and takes
     * the keyboard. Returns null when the file cannot be read, or is a heap dump, which opens in a window of its own.
     */
    private EditorTab openFile(Path file, boolean select) {
        var path = file.toAbsolutePath().normalize();
        if (ProfilerTool.isHeapDump(path) || FlightRecording.isRecording(path)) {
            profiler.open(path);
            return null;
        }
        for (var i = 0; i < tabs.getTabCount(); i++) {
            if ((tabs.getComponentAt(i) instanceof EditorTab tab) && tab.path().equals(path)) {
                if (select) {
                    tabs.setSelectedIndex(i);
                }
                return tab;
            }
        }
        try {
            var contents = DiskState.read(path);
            var tab = newTab(path, Document.fromText(contents.text()));
            tab.setDiskState(contents.state());
            var libraries = build.libraries();
            var library = libraries.libraryOf(path);
            var outline = (library != null) && libraries.isOutline(path);
            if (outline) {
                tab.showAs(MoreFiles.getNameWithoutExtension(path) + ".class");
                // An outline's lines are not the class's: a breakpoint on one would stop elsewhere.
                tab.gutter().onToggleBreakpoint(null);
                tab.gutter().onEditBreakpoint(null);
            }
            if (library != null) {
                // A library's file is not analysed, so nothing is found to inherit from it.
                tab.gutter().onInheritanceClick(null);
            }
            tabs.addTab(tab.title(), tab);
            var index = tabs.indexOfComponent(tab);
            tabs.setToolTipTextAt(index, path.toString());
            tabs.setForegroundAt(index, fileStatuses.color(path));
            if (library != null) {
                // A library's source is for reading: it was copied out of a jar the build tool owns.
                tab.editor().setEditable(false);
                var what = outline ? "read-only outline of the compiled class, as it publishes no sources" : "read-only library source";
                tabs.setToolTipTextAt(index, libraries.label(library) + " (" + what + ")");
            }
            cards.show(center, TABS_CARD);
            if (select) {
                tabs.setSelectedIndex(index);
                SwingUtilities.invokeLater(() -> tab.editor().requestFocusInWindow());
            }
            return tab;
        } catch (IOException | RuntimeException e) {
            showMessage("Cannot open " + path.getFileName() + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Whether the name at a position has a declaration to go to: as javac resolved it, in a Java file it has analysed
     * as it is; else as names are matched in other files.
     */
    @Override
    public boolean canNavigate(CodeEditor editor, Pos pos) {
        var tab = tabOf(editor);
        if (tab == null) {
            return false;
        }
        var reference = reference(tab, pos);
        return (reference != null) ? !reference.declaring() : navigation.canNavigate(tab, pos);
    }

    /**
     * Goes to the declaration of the name at a position. In a Java file it is where javac resolved the name to, so an
     * overload is told apart by its arguments and a method by the type it is called on; when javac has not analysed
     * the file since it changed, it is analysed first. Names javac could not resolve, and other languages, are matched
     * by name.
     */
    @Override
    public void navigate(CodeEditor editor, Pos pos, Point point) {
        var tab = tabOf(editor);
        if (tab == null) {
            return;
        }
        var caret = editor.caret();
        if (analysable(tab) && (tab.currentAnalysis() == null)) {
            showMessage("javac is analysing " + tab.path().getFileName() + "…");
            var version = tab.document().version();
            java.analyze(tab.path(), version, tab.document().text(), unsaved(tab), result -> SwingUtilities.invokeLater(() -> {
                applyAnalysis(tab, result);
                if (tab.document().version() == version) {
                    navigate(tab, pos, caret, point);
                }
            }));
            return;
        }
        navigate(tab, pos, caret, point);
    }

    private void navigate(EditorTab tab, Pos pos, Pos caret, Point point) {
        var reference = reference(tab, pos);
        if (reference == null) {
            var editor = tab.editor();
            navigation.goToDeclaration(tab, pos, caret, (name, targets, chosen) -> choose(editor, point, name, targets, chosen));
        } else if (reference.declaring()) {
            showMessage(reference.declaration().description() + " is declared here");
        } else {
            navigation.goTo(reference.declaration(), new Location(tab.path(), caret));
        }
    }

    /**
     * The name at a position as javac resolved it, when javac has analysed the file as it is now; else null.
     */
    private static FileAnalysis.Reference reference(EditorTab tab, Pos pos) {
        var analysis = tab.currentAnalysis();
        return (analysis == null) ? null : analysis.referenceAt(pos);
    }

    @Override
    public void caretMoved(CodeEditor editor) {
        updateInfo();
        var tab = tabOf(editor);
        if (tab != null) {
            updateBulb(tab);
        }
    }

    /**
     * Puts a light bulb on the caret's line when Alt+Enter offers something there: a red one when it can fix an error,
     * an amber one otherwise.
     */
    private void updateBulb(EditorTab tab) {
        var analysis = tab.currentAnalysis();
        Icon bulb = null;
        if ((analysis != null) && analysable(tab)) {
            var here = problemsAt(analysis.problems(), tab.editor().caret());
            var fixesError = unresolvedClass(tab, here) != null;
            var offers = fixesError;
            for (var problem : here) {
                if (isMissing(problem) || isUnimplemented(problem)) {
                    offers = true;
                    fixesError = true;
                }
                if (!problem.fixes().isEmpty() || (problem.inspection() != null)) {
                    offers = true;
                    fixesError = fixesError || (problem.error() && !problem.fixes().isEmpty());
                }
            }
            if (offers) {
                bulb = fixesError ? Icons.QUICK_FIX : Icons.INTENTION;
            }
        }
        tab.editor().setBulb(bulb);
    }

    @Override
    public void documentChanged(CodeEditor editor) {
        var tab = tabOf(editor);
        if (tab != null) {
            refreshTitle(tab);
            updateBulb(tab);
            if (analysable(tab) && (tab == activeTab())) {
                analysisTimer.restart();
            }
        }
    }

    /**
     * Has javac work out what fits at the caret, and shows it in the editor's completion list. Typing a dot asks too,
     * and then says nothing when nothing fits. Asked for, the status bar says javac is at it, as the first completion
     * after opening a project can take some seconds.
     */
    @Override
    public void complete(CodeEditor editor, boolean explicit) {
        var tab = tabOf(editor);
        if ((tab != null) && databaseTool.complete(tab, explicit)) {
            return;
        }
        if ((tab == null) || !analysable(tab)) {
            if (explicit) {
                completionMessage("Code completion works in the project's Java files", true);
            }
            return;
        }
        if (explicit) {
            completionMessage(COMPLETING, false);
        }
        var version = tab.document().version();
        Consumer<JavaController.Completed> done = completed -> SwingUtilities.invokeLater(() -> showCompletions(tab, completed, explicit));
        java.complete(tab.path(), version, tab.document().text(), editor.caret(), unsaved(tab), done);
    }

    /**
     * Shows what javac found fits, unless the tab has gone or the caret has left the name since (the user moved on:
     * nothing is said then).
     */
    private void showCompletions(EditorTab tab, JavaController.Completed completed, boolean explicit) {
        clearCompletionMessage();
        if ((tabs.indexOfComponent(tab) < 0) || (tab != activeTab())) {
            return;
        }
        var completions = completed.completions();
        if (completions == null) {
            if (explicit) {
                completionMessage("javac could not work out what fits here", true);
            }
            return;
        }
        if (!tab.editor().isTypingAt(completions.start())) {
            return;
        }
        var spot = completions.importSpot();
        var items = new ArrayList<CompletionPopup.Item>();
        for (var completion : completions.items()) {
            var importText = (completion.importName() == null) ? null : spot.text(completion.importName());
            items.add(new CompletionPopup.Item(completion, importText));
        }
        if (!tab.editor().showCompletions(completions.start(), items, spot.line()) && explicit) {
            completionMessage("Nothing to complete here", true);
        }
    }

    /**
     * Has javac find what the call at the caret takes, and shows it over the call.
     */
    @Override
    public void parameterInfo(CodeEditor editor, boolean explicit) {
        var tab = tabOf(editor);
        if ((tab == null) || !analysable(tab)) {
            if (explicit) {
                showMessage("Parameter Info works in the project's Java files");
            }
            return;
        }
        var version = tab.document().version();
        var text = tab.document().text();
        var caret = editor.caret();
        var open = unsaved(tab);
        java.<ParameterInfo>insight(
            JavaController.Insight.PARAMETERS,
            tab.path(),
            text,
            (analyzer, libraries) -> analyzer.parameterInfo(tab.path(), text, caret, open, libraries),
            found -> SwingUtilities.invokeLater(() -> {
                if ((tab != activeTab()) || (tab.document().version() != version)) {
                    return;
                }
                if (found != null) {
                    editor.showParameters(found);
                } else if (explicit) {
                    showMessage("The caret is in no call whose parameters are known");
                }
            })
        );
    }

    /**
     * Has javac find what the name at a position is, or what is called there, and shows its documentation.
     */
    @Override
    public void documentation(CodeEditor editor, Pos pos, boolean hover) {
        var tab = tabOf(editor);
        if ((tab == null) || !JavaSetup.isJava(tab.path())) {
            if (!hover) {
                showMessage("Quick Documentation works in Java files");
            }
            return;
        }
        var version = tab.document().version();
        var text = tab.document().text();
        var open = unsaved(tab);
        java.<Documentation>insight(
            JavaController.Insight.DOCUMENTATION,
            tab.path(),
            text,
            (analyzer, libraries) -> analyzer.documentation(tab.path(), text, pos, open, libraries),
            found -> SwingUtilities.invokeLater(() -> {
                if ((tab != activeTab()) || (tab.document().version() != version)) {
                    return;
                }
                if (found != null) {
                    editor.showDocumentation(pos, found, hover);
                } else if (!hover) {
                    showMessage("Nothing here has documentation");
                }
            })
        );
    }

    @Override
    public void documentation(CodeEditor editor, String key, Consumer<Documentation> done) {
        var tab = tabOf(editor);
        if (tab == null) {
            return;
        }
        var text = tab.document().text();
        var open = unsaved(tab);
        java.<Documentation>insight(
            JavaController.Insight.DOCUMENTATION,
            tab.path(),
            text,
            (analyzer, libraries) -> analyzer.documentation(tab.path(), text, key, open, libraries),
            found -> SwingUtilities.invokeLater(() -> done.accept(found))
        );
    }

    @Override
    public void openSource(CodeEditor editor, Documentation documentation) {
        var tab = tabOf(editor);
        if ((tab != null) && (documentation.declaration() != null)) {
            navigation.goTo(documentation.declaration(), new Location(tab.path(), editor.caret()));
        }
    }

    /**
     * Puts a message of code completion's in the status bar: {@code brief}, it goes after a few seconds; otherwise it
     * stays until completion clears it.
     */
    private void completionMessage(String text, boolean brief) {
        showMessage(text);
        completionMessage = text;
        if (brief) {
            completionMessageTimer.restart();
        } else {
            completionMessageTimer.stop();
        }
    }

    private void clearCompletionMessage() {
        completionMessageTimer.stop();
        if ((completionMessage != null) && completionMessage.equals(message.getText())) {
            showMessage(" ");
        }
        completionMessage = null;
    }

    /**
     * Whether javac analyses a tab's file: a Java file of the user's, not a library's source or outline.
     */
    boolean analysable(EditorTab tab) {
        return JavaSetup.isJava(tab.path()) && tab.editor().isEditable() && !build.libraries().isLibraryFile(tab.path());
    }

    /**
     * Has javac analyse a tab's file as it is in the editor, if it is a Java file, to underline its problems.
     */
    private void analyze(EditorTab tab) {
        if (!analysisOn || (tab == null) || !analysable(tab) || (tabs.indexOfComponent(tab) < 0)) {
            return;
        }
        var version = tab.document().version();
        Consumer<JavaController.Result> done = result -> SwingUtilities.invokeLater(() -> applyAnalysis(tab, result));
        tab.analysisAsked(version);
        java.analyze(tab.path(), version, tab.document().text(), unsaved(tab), done);
    }

    /**
     * The text of the Java files open in the editor with changes not yet saved, but {@code except}'s, for javac to read
     * in place of the files on disk.
     */
    Map<Path, String> unsaved(EditorTab except) {
        var unsaved = new HashMap<Path, String>();
        for (var tab : editorTabs()) {
            if ((tab != except) && JavaSetup.isJava(tab.path()) && tab.document().isModified()) {
                unsaved.put(tab.path(), tab.document().text());
            }
        }
        return unsaved;
    }

    /**
     * Shows what javac made of a tab's file, unless the tab was closed or its text changed since.
     */
    private void applyAnalysis(EditorTab tab, JavaController.Result result) {
        if (tabs.indexOfComponent(tab) < 0) {
            return;
        }
        if (result.version() != tab.document().version()) {
            tab.analysisAnswered(result.version());
            return;
        }
        showAnalysis(tab, result);
        // Answered after the search for inheritors is asked for, so the badge goes on from one to the other.
        tab.analysisAnswered(result.version());
    }

    private void showAnalysis(EditorTab tab, JavaController.Result result) {
        switch (result) {
            case JavaController.Analysed(_, var version, var analysis) -> {
                tab.setAnalysis(analysis, version);
                updateBulb(tab);
                analysisProblem = null;
                findInheritors(tab, version);
            }
            case JavaController.Failed(_, _, var problem) -> {
                if (!problem.equals(analysisProblem)) {
                    analysisProblem = problem;
                    showMessage(problem);
                }
            }
        }
        if (tab == activeTab()) {
            updateInfo();
        }
    }

    /**
     * Finds what extends, implements or overrides the types and methods of a tab's file, at {@code version} of its text,
     * for the gutter's arrows; it is shown even when the text has changed since, as the arrows are matched with the
     * declarations by their names.
     */
    private void findInheritors(EditorTab tab, int version) {
        if (!markersOn) {
            return;
        }
        tab.inheritorsAsked(version);
        java.inheritors(tab.path(), version, tab.document().text(), unsaved(tab), found -> SwingUtilities.invokeLater(() -> {
            if ((tabs.indexOfComponent(tab) >= 0) && (found.inheritors() != null)) {
                tab.setInheritors(found.inheritors());
            }
            tab.inheritorsAnswered(found.version());
        }));
    }

    /**
     * Goes where a gutter arrow points: up, to what the type or method beside it implements or overrides; down, to what
     * extends, implements or overrides it. When there are several, offers them in a menu.
     */
    private void inheritanceClicked(EditorTab tab, Gutter.Inheritance arrows, boolean up, Point point) {
        List<? extends Declaration> targets;
        if (up) {
            var member = tab.member(arrows.key());
            targets = (member == null) ? List.of() : member.supers();
        } else {
            targets = (tab.inheritors() == null) ? List.of() : tab.inheritors().of(arrows.key());
        }
        var title = up ? arrows.implementing() : arrows.implemented();
        goToOneOf(tab, tab.gutter(), point, title, targets);
    }

    /**
     * Goes to a declaration, or offers a menu of them at {@code point} in {@code over} when there are several.
     */
    private void goToOneOf(EditorTab tab, JComponent over, Point point, String title, List<? extends Declaration> targets) {
        if (targets.isEmpty()) {
            return;
        }
        var origin = new Location(tab.path(), tab.editor().caret());
        if (targets.size() == 1) {
            navigation.goTo(targets.getFirst(), origin);
            return;
        }
        var menu = new JPopupMenu(title);
        for (var target : targets) {
            var item = new JMenuItem(describe(target));
            item.addActionListener(_ -> navigation.goTo(target, origin));
            menu.add(item);
        }
        menu.show(over, point.x, point.y);
        inheritanceMenu = menu;
    }

    /**
     * A declaration as a menu offers it: what it is, and where, for one in the project.
     */
    private String describe(Declaration declaration) {
        return switch (declaration) {
            case Declaration.InSource(var file, var pos, var description) -> {
                yield "%s — %s:%d".formatted(description, project.shorten(file), pos.line() + 1);
            }
            case Declaration.InLibrary(_, _, var description) -> description;
        };
    }

    /**
     * Goes to what extends or implements the type at the caret, or overrides or implements the method there, as javac
     * finds them in the project's files; offers a menu when there are several.
     */
    private void goToImplementationAtCaret() {
        var tab = activeTab();
        if ((tab == null) || !analysable(tab)) {
            showMessage("Go to Implementation works in the project's Java files");
            return;
        }
        var editor = tab.editor();
        var caret = editor.caret();
        var version = tab.document().version();
        showMessage("Finding implementations…");
        java.implementations(tab.path(), tab.document().text(), caret, unsaved(tab), new JavaController.ImplementationResults() {
            @Override
            public void found(FileAnalysis.Implementations implementations) {
                SwingUtilities.invokeLater(() -> {
                    if ((tabs.indexOfComponent(tab) < 0) || (tab.document().version() != version)) {
                        return;
                    }
                    var found = implementations.found();
                    if (found.isEmpty()) {
                        showMessage("No implementations of " + implementations.description() + " found");
                        return;
                    }
                    var count = (found.size() == 1) ? "1 implementation" : found.size() + " implementations";
                    showMessage(count + " of " + implementations.description());
                    goToOneOf(tab, editor, editor.pointBelow(caret), "Implementations of " + implementations.description(), found);
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> showMessage(problem));
            }
        });
    }

    /**
     * Goes to what the method at the caret overrides or implements, or to what the type there extends or implements;
     * offers a menu when there are several. When javac has not analysed the file since it changed, it is analysed first.
     */
    private void goToSuperMethodAtCaret() {
        var tab = activeTab();
        if ((tab == null) || !analysable(tab)) {
            showMessage("Go to Super Method works in the project's Java files");
            return;
        }
        if (tab.currentAnalysis() == null) {
            showMessage("javac is analysing " + tab.path().getFileName() + "…");
            var version = tab.document().version();
            java.analyze(tab.path(), version, tab.document().text(), unsaved(tab), result -> SwingUtilities.invokeLater(() -> {
                applyAnalysis(tab, result);
                if ((tab.document().version() == version) && (tab.currentAnalysis() != null)) {
                    goToSuperMethodAtCaret();
                }
            }));
            return;
        }
        var editor = tab.editor();
        var member = tab.currentAnalysis().memberAt(editor.caret());
        if ((member == null) || member.supers().isEmpty()) {
            showMessage((member == null) ? "Go to Super Method: the caret is not in a type or method" : "Nothing above it to go to");
            return;
        }
        goToOneOf(tab, editor, editor.pointBelow(editor.caret()), "Supers", member.supers());
    }

    /**
     * The menu of declarations to go to that an arrow or Go to Implementation showed last, for tests; null before.
     */
    JPopupMenu inheritanceMenu() {
        return inheritanceMenu;
    }

    /**
     * Tells javac where the project's sources, libraries and Java release are, and analyses the file in the editor
     * again with them.
     */
    private void configureJava() {
        var libraries = new ArrayList<Library>(build.importedLibraries());
        libraries.addAll(build.customLibraries());
        java.configure(project.root(), libraries, project.settings());
        analyze(activeTab());
    }

    @Override
    public void show(Location location) {
        var tab = openFile(location.file());
        if (tab != null) {
            // A place in the file is shown in its source, whatever was chosen for the file.
            tab.showPreview(false);
            SwingUtilities.invokeLater(() -> tab.editor().showPosition(location.pos(), true));
        }
    }

    @Override
    public Location currentLocation() {
        var tab = activeTab();
        return (tab == null) ? null : new Location(tab.path(), tab.editor().caret());
    }

    @Override
    public void showMessage(String text) {
        message.setText(text);
    }

    private void choose(CodeEditor editor,
                        Point point,
                        String name,
                        List<Resolver.Target> targets,
                        Consumer<Resolver.Target> chosen) {
        var menu = new JPopupMenu();
        for (var target : targets) {
            var item = new JMenuItem(describe(name, target));
            item.addActionListener(_ -> chosen.accept(target));
            menu.add(item);
        }
        menu.show(editor, point.x, point.y);
    }

    /**
     * Opens the find bar of the file in the editor, with the Replace row when {@code replacing}.
     */
    void find(boolean replacing) {
        var tab = activeTab();
        if (tab == null) {
            showMessage("Open a file to find text in it");
            return;
        }
        tab.findBar().open(replacing);
    }

    /**
     * Goes to the next or previous match of what the file's find bar looks for, opening the bar if nothing is.
     */
    void findAgain(boolean forward) {
        var tab = activeTab();
        if (tab == null) {
            return;
        }
        if (forward) {
            tab.findBar().next();
        } else {
            tab.findBar().previous();
        }
    }

    /**
     * Opens Find in Files, starting from the editor's selection when it is on one line, else from what was looked for
     * last; in the folder selected in the project tree when the tree has the keyboard, else where the last search was.
     */
    void findInFiles() {
        openFindInFiles(false);
    }

    /**
     * Opens Replace in Files, which starts as Find in Files does, with what was replaced with last.
     */
    void replaceInFiles() {
        openFindInFiles(true);
    }

    private void openFindInFiles(boolean replacing) {
        var root = project.root();
        if (root == null) {
            showMessage("Open a project folder first: File › Open Folder…");
            return;
        }
        var options = lastFindInFiles;
        var tab = activeTab();
        if (tab != null) {
            var start = tab.editor().selectionStart();
            var end = tab.editor().selectionEnd();
            if (!start.equals(end) && (start.line() == end.line())) {
                options = options.withQuery(tab.document().text(start, end));
            }
        }
        var folder = tree.hasFocus() ? tree.selectedFolder() : null;
        if ((folder != null) && folder.startsWith(root)) {
            options = options.withFolder(root.relativize(folder).toString());
        }
        if (findInFilesDialog != null) {
            findInFilesDialog.dispose();
        }
        findInFilesDialog = new FindInFilesDialog(this, root, options, replacing, this::startSearch);
        findInFilesDialog.setAutoRequestFocus(isAutoRequestFocus());
        findInFilesDialog.setVisible(true);
    }

    /**
     * Searches the project's files as the Find in Files dialog says, into the search panel, which it shows.
     */
    void startSearch(FindInFilesDialog.Options options) {
        startSearch(new FindInFilesDialog.Start(options, false, false));
    }

    /**
     * Searches the project's files as the Find in Files or Replace in Files dialog says, into the search panel, which
     * it shows; with Replace All, replaces what it finds once it ends.
     */
    void startSearch(FindInFilesDialog.Start start) {
        var root = project.root();
        if (root == null) {
            return;
        }
        var options = start.options();
        lastFindInFiles = options;
        var replace = start.replacing() ? options.replace() : null;
        var mask = new FileSearch.FileMask(options.mask());
        var request = new SearchController.Request(options.folderIn(root), mask, options.search(), replace);
        var query = new SearchPanel.FilesQuery(request);
        var results = searchPanel.begin(query, options.label(start.replacing()), root);
        runSearch(results, query, start.replaceAll());
        showBottom(SEARCH_CARD);
        searchPanel.tree().requestFocusInWindow();
    }

    /**
     * Runs a search into its results, with the files open in the editor searched as they are there; with
     * {@code replaceAll}, replaces every match it found once it ends, unless it was stopped.
     */
    private void runSearch(SearchPanel.Results results, SearchPanel.FilesQuery query, boolean replaceAll) {
        var open = new HashMap<Path, List<String>>();
        for (var i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof EditorTab tab) {
                open.put(tab.path(), List.copyOf(tab.document().lines()));
            }
        }
        searches.start(query.request(), open, new SearchController.Results() {
            @Override
            public void found(List<FileSearch.FileHits> files, int searched, int total) {
                SwingUtilities.invokeLater(() -> searchPanel.found(results, files, searched, total));
            }

            @Override
            public void finished(SearchController.Summary summary) {
                SwingUtilities.invokeLater(() -> {
                    searchPanel.finished(results, summary);
                    if (replaceAll && !summary.stopped()) {
                        searchPanel.replaceAll(results);
                    }
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> searchPanel.failed(results, problem));
            }
        });
    }

    /**
     * Replaces matches a Replace in Files search found, after asking when it is all of them. An open file is changed in
     * its editor, as one change that undo takes back, and saved unless it had unsaved changes; the others are written
     * in the background. A file that changed since the search, so that its matches are no longer where they were, is
     * left as it was.
     */
    private void replaceInFiles(SearchPanel.Results results, List<FileSearch.FileHits> files, boolean all) {
        if (!(results.query() instanceof SearchPanel.FilesQuery(var request)) || (request.replace() == null)) {
            return;
        }
        if (all && !confirmReplace(request, files)) {
            return;
        }
        var done = new ArrayList<FileSearch.FileHits>();
        var problems = new ArrayList<String>();
        var onDisk = new ArrayList<SearchController.FileReplace>();
        var byFile = new HashMap<Path, FileSearch.FileHits>();
        for (var file : files) {
            var hits = hits(file);
            var tab = openTab(file.file());
            if (tab == null) {
                onDisk.add(new SearchController.FileReplace(file.file(), hits));
                byFile.put(file.file(), file);
                continue;
            }
            var name = file.file().getFileName();
            if (!tab.editor().isEditable()) {
                problems.add(name + " is read-only");
                continue;
            }
            try {
                var replacement = FileSearch.replace(tab.document().lines(), hits, request.search(), request.replace());
                var unsaved = tab.document().isModified();
                tab.editor().replace(replacement.start(), replacement.end(), replacement.text());
                if (!unsaved && !saveTab(tab)) {
                    problems.add(name + " was changed in the editor but not saved");
                }
                done.add(file);
            } catch (IllegalArgumentException e) {
                problems.add(name + ": " + e.getMessage());
            }
        }
        if (onDisk.isEmpty()) {
            searchPanel.replaced(results, done, problems);
            git.refresh();
            return;
        }
        searchPanel.replacing(results);
        searches.replace(onDisk, request.search(), request.replace(), outcomes -> SwingUtilities.invokeLater(() -> {
            for (var outcome : outcomes) {
                switch (outcome) {
                    case SearchController.Done(var file, var _) -> done.add(byFile.get(file));
                    case SearchController.Failed(var file, var problem) -> problems.add(file.getFileName() + ": " + problem);
                }
            }
            searchPanel.replaced(results, done, problems);
            git.refresh();
        }));
    }

    private static List<FileSearch.Hit> hits(FileSearch.FileHits file) {
        var hits = new ArrayList<FileSearch.Hit>();
        for (var line : file.lines()) {
            hits.addAll(line.hits());
        }
        return hits;
    }

    /**
     * Asks before replacing every match listed, saying how many there are and which files undo cannot take them back
     * in: those not open, which are written at once.
     */
    private boolean confirmReplace(SearchController.Request request, List<FileSearch.FileHits> files) {
        var matches = 0;
        var closed = 0;
        for (var file : files) {
            matches += file.count();
            if (openTab(file.file()) == null) {
                closed++;
            }
        }
        var question = new StringBuilder("Replace %,d %s in %,d %s with “%s”?".formatted(
            matches,
            (matches == 1) ? "match" : "matches",
            files.size(),
            (files.size() == 1) ? "file" : "files",
            request.replace()
        ));
        if (closed > 0) {
            var which = (closed == files.size()) ? "None of the files is" : "%,d of the files are not".formatted(closed);
            question.append("\n").append(which).append(" open in the editor: they are written at once, and undo cannot take their")
                .append(" changes back.");
        }
        var choice = JOptionPane.showConfirmDialog(this, question.toString(), "Replace in Files", JOptionPane.OK_CANCEL_OPTION);
        return choice == JOptionPane.OK_OPTION;
    }

    /**
     * The tab a file is open in, or null when it is not open.
     */
    EditorTab openTab(Path file) {
        var path = file.toAbsolutePath().normalize();
        for (var i = 0; i < tabs.getTabCount(); i++) {
            if ((tabs.getComponentAt(i) instanceof EditorTab tab) && tab.path().equals(path)) {
                return tab;
            }
        }
        return null;
    }

    /**
     * Shows a file in place of a tab whose file a refactoring moved there, without asking about the tab's changes, which
     * the moved file has: the caret stays where it was.
     */
    void replaceTab(EditorTab moved, Path file) {
        var caret = moved.editor().caret();
        var selected = tabs.getSelectedComponent() == moved;
        var index = tabs.indexOfComponent(moved);
        if (index >= 0) {
            tabs.removeTabAt(index);
            databaseTool.detach(moved);
        }
        var tab = openFile(file, selected);
        if (tab != null) {
            tab.editor().moveCaretTo(caret);
        }
    }

    RefactorActions refactorActions() {
        return refactorActions;
    }

    /**
     * Generate, Override Methods and Implement Methods, for tests.
     */
    GenerateActions generateActions() {
        return generateActions;
    }

    /**
     * Finds where the declaration named at the caret is used, as javac resolves names, into the search panel.
     */
    void findUsages() {
        var tab = activeTab();
        if ((tab == null) || !analysable(tab)) {
            showMessage("Find Usages works in the project's Java files");
            return;
        }
        var caret = tab.editor().caret();
        var analysis = tab.currentAnalysis();
        var reference = (analysis == null) ? null : analysis.referenceAt(caret);
        if ((analysis != null) && (reference == null)) {
            showMessage("Find Usages: put the caret on a name javac can resolve");
            return;
        }
        var name = (reference == null) ? wordAt(tab, caret) : reference.declaration().description();
        var root = (project.root() == null) ? tab.path().getParent() : project.root();
        var query = new SearchPanel.UsagesQuery(tab.path(), caret, name);
        var results = searchPanel.begin(query, "Usages of " + name, root);
        runUsages(results, query);
        showBottom(SEARCH_CARD);
        searchPanel.tree().requestFocusInWindow();
    }

    private static String wordAt(EditorTab tab, Pos pos) {
        var text = tab.document().line(pos.line());
        var start = Math.min(pos.column(), text.length());
        var end = start;
        while ((start > 0) && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        while ((end < text.length()) && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        return (start == end) ? "the name at the caret" : text.substring(start, end);
    }

    /**
     * Finds usages into their results, with the files open in the editor read as they are there; the file they were
     * asked from is read from its tab when it is open.
     */
    private void runUsages(SearchPanel.Results results, SearchPanel.UsagesQuery query) {
        EditorTab origin = null;
        for (var tab : editorTabs()) {
            if (tab.path().equals(query.file())) {
                origin = tab;
            }
        }
        String text;
        try {
            text = (origin == null) ? Files.readString(query.file()) : origin.document().text();
        } catch (IOException e) {
            searchPanel.failed(results, "Cannot read " + query.file().getFileName() + ": " + e.getMessage());
            return;
        }
        java.usages(query.file(), text, query.pos(), unsaved(origin), new JavaController.UsageResults() {
            @Override
            public void found(String description, List<FileSearch.FileHits> files, int analysed, int total) {
                SwingUtilities.invokeLater(() -> {
                    searchPanel.relabel(results, "Usages of " + description);
                    searchPanel.found(results, files, analysed, total);
                });
            }

            @Override
            public void finished(SearchController.Summary summary) {
                SwingUtilities.invokeLater(() -> searchPanel.finished(results, summary));
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> searchPanel.failed(results, problem));
            }
        });
    }

    private void toggleSearchPanel() {
        if (bottomArea.isVisible() && SEARCH_CARD.equals(bottomCard)) {
            hideBottom();
        } else {
            showBottom(SEARCH_CARD);
            searchPanel.tree().requestFocusInWindow();
        }
    }

    FindInFilesDialog findInFilesDialog() {
        return findInFilesDialog;
    }

    SearchPanel searchPanel() {
        return searchPanel;
    }

    /**
     * Opens Go to Class, starting from the editor's selection when it is a name, else from what was typed last time.
     */
    void goToClass() {
        var root = project.root();
        if (root == null) {
            showMessage("Open a project folder first: File › Open Folder…");
            return;
        }
        var text = lastClassQuery;
        var tab = activeTab();
        if ((tab != null) && tab.editor().hasSelection()) {
            var selected = tab.editor().selectedTextOrWord().strip();
            if (selected.matches("[\\w$.]+")) {
                text = selected;
            }
        }
        var source = new GoToPopup.Source() {
            @Override
            public List<ClassSearch.Entry> entries(boolean withLibraries, boolean withWorktrees, BooleanSupplier cancelled) {
                return navigation.classes(root, withLibraries);
            }

            @Override
            public void open(ClassSearch.Entry entry, String query) {
                navigation.goToClass(entry);
            }
        };
        var popup = new GoToPopup(this, GoToPopup.Kind.CLASS, source, text);
        popup.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                lastClassQuery = popup.field().getText();
            }
        });
        classPopup = popup;
        // A window that does not take the focus when shown (as in tests) opens its popup the same way.
        popup.setAutoRequestFocus(isAutoRequestFocus());
        popup.ask();
    }

    /**
     * Opens Go to File, starting from the editor's selection when it looks like a file's name or path, else from what
     * was typed last time.
     */
    void goToFile() {
        var root = project.root();
        if (root == null) {
            showMessage("Open a project folder first: File › Open Folder…");
            return;
        }
        var text = lastFileQuery;
        var tab = activeTab();
        if ((tab != null) && tab.editor().hasSelection()) {
            var selected = tab.editor().selectedTextOrWord().strip();
            if (selected.matches("[\\w$.\\-/:]+")) {
                text = selected;
            }
        }
        var source = new GoToPopup.Source() {
            @Override
            public List<ClassSearch.Entry> entries(boolean withIgnored, boolean withWorktrees, BooleanSupplier cancelled)
                    throws IOException {
                return navigation.files(root, withIgnored, withWorktrees, cancelled);
            }

            @Override
            public void open(ClassSearch.Entry entry, String query) {
                if (entry instanceof ClassSearch.ProjectFile(var file, _, _)) {
                    openFound(file, ClassSearch.position(query));
                }
            }
        };
        var popup = new GoToPopup(this, GoToPopup.Kind.FILE, source, text);
        popup.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                lastFileQuery = popup.field().getText();
            }
        });
        filePopup = popup;
        // A window that does not take the focus when shown (as in tests) opens its popup the same way.
        popup.setAutoRequestFocus(isAutoRequestFocus());
        popup.ask();
    }

    /**
     * Opens Search Everywhere, which Shift pressed twice opens too: the project's classes and files at once, starting
     * from the editor's selection when it is a name, else from what was typed last time.
     */
    void searchEverywhere() {
        var root = project.root();
        if (root == null) {
            showMessage("Open a project folder first: File › Open Folder…");
            return;
        }
        var text = lastEverywhereQuery;
        var tab = activeTab();
        if ((tab != null) && tab.editor().hasSelection()) {
            var selected = tab.editor().selectedTextOrWord().strip();
            if (selected.matches("[\\w$.\\-/:]+")) {
                text = selected;
            }
        }
        var source = new GoToPopup.Source() {
            @Override
            public List<ClassSearch.Entry> entries(boolean wider, boolean withWorktrees, BooleanSupplier cancelled)
                    throws IOException {
                var entries = new ArrayList<>(navigation.classes(root, wider));
                entries.addAll(navigation.files(root, wider, withWorktrees, cancelled));
                return entries;
            }

            @Override
            public void open(ClassSearch.Entry entry, String query) {
                if (entry instanceof ClassSearch.ProjectFile(var file, _, _)) {
                    openFound(file, ClassSearch.position(query));
                } else {
                    navigation.goToClass(entry);
                }
            }
        };
        var popup = new GoToPopup(this, GoToPopup.Kind.EVERYWHERE, source, text);
        popup.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                lastEverywhereQuery = popup.field().getText();
            }
        });
        everywherePopup = popup;
        // A window that does not take the focus when shown (as in tests) opens its popup the same way.
        popup.setAutoRequestFocus(isAutoRequestFocus());
        popup.ask();
    }

    /**
     * Opens a file Go to File found, at the position typed, or where its caret is when it is open already, remembering
     * where the caret was for going back.
     */
    private void openFound(Path file, Pos typed) {
        var pos = typed;
        if (pos == null) {
            pos = new Pos(0, 0);
            var path = file.toAbsolutePath().normalize();
            for (var i = 0; i < tabs.getTabCount(); i++) {
                if ((tabs.getComponentAt(i) instanceof EditorTab tab) && tab.path().equals(path)) {
                    pos = tab.editor().caret();
                }
            }
        }
        navigation.goTo(new Location(file, pos));
    }

    /**
     * Opens Go to Line for the active editor, starting from its caret's line and column. The line chosen is gone to as
     * Go to Declaration goes, so Back returns to where the caret was.
     */
    void goToLine() {
        withTab(tab -> {
            var editor = tab.editor();
            var lineCount = editor.document().lineCount();
            var popup = new GoToLinePopup(this, editor.caret(), lineCount, pos -> navigation.goTo(new Location(tab.path(), pos)));
            linePopup = popup;
            // A window that does not take the focus when shown (as in tests) opens its popup the same way.
            popup.setAutoRequestFocus(isAutoRequestFocus());
            popup.ask();
        });
    }

    /**
     * The Go to Line popup opened last, for tests.
     */
    GoToLinePopup linePopup() {
        return linePopup;
    }

    /**
     * The Go to Class popup opened last, for tests.
     */
    GoToPopup classPopup() {
        return classPopup;
    }

    /**
     * The Go to File popup opened last, for tests.
     */
    GoToPopup filePopup() {
        return filePopup;
    }

    /**
     * The Search Everywhere popup opened last, for tests.
     */
    GoToPopup everywherePopup() {
        return everywherePopup;
    }

    private void goToDeclarationAtCaret() {
        var tab = activeTab();
        if (tab != null) {
            var editor = tab.editor();
            navigate(editor, editor.caret(), editor.pointBelow(editor.caret()));
        }
    }

    private String describe(String name, Resolver.Target target) {
        var kind = target.kind().name().toLowerCase(Locale.ROOT);
        var shown = project.shorten(target.location().file());
        return "%s %s — %s:%d".formatted(kind, name, shown, target.location().pos().line() + 1);
    }

    /**
     * The editor's context menu: running and debugging the test or program at the caret; Find Usages, enabled when the caret is on a name javac resolved in a Java file it has
     * analysed as it is now, so that there are usages to look for; the data flow; the Refactor menu, in the project's
     * Java files; and the Git menu.
     */
    @Override
    public void showContextMenu(CodeEditor editor, Point point) {
        var tab = tabOf(editor);
        if (tab == null) {
            return;
        }
        var menu = new JPopupMenu();
        var toRun = tests.runPoint(tab);
        if (toRun != null) {
            tests.addItems(menu, tab, toRun);
            menu.addSeparator();
        }
        var usages = popupItem(IdeAction.FIND_USAGES, this::findUsages);
        usages.setEnabled(canFindUsages(tab));
        menu.add(usages);
        for (var direction : DataFlow.Direction.values()) {
            var action = (direction == DataFlow.Direction.TO_HERE) ? IdeAction.DATA_FLOW_TO_HERE : IdeAction.DATA_FLOW_FROM_HERE;
            var flow = popupItem(action, () -> dataFlow(direction));
            flow.setEnabled(canFollowDataFlow(tab, direction));
            menu.add(flow);
        }
        menu.addSeparator();
        menu.add(refactorMenu(tab));
        menu.add(gitMenu(tab));
        menu.add(historyMenu(tab));
        contextMenu = menu;
        menu.show(editor, point.x, point.y);
    }

    /**
     * What Alt+Enter offers at the caret of a Java file javac has analysed as it is now, for the problems at the caret,
     * or on its line when none is at it: their fixes; the classes to import for a class name javac could not resolve;
     * Optimize Imports for an unused import; and turning off, for the project, the inspection a warning comes from.
     */
    @Override
    public void showContextActions(CodeEditor editor) {
        var tab = tabOf(editor);
        if (tab == null) {
            return;
        }
        if (!analysable(tab)) {
            showMessage("Context actions work in the project's Java files");
            return;
        }
        var analysis = tab.currentAnalysis();
        if (analysis == null) {
            showMessage("Analysing " + tab.path().getFileName() + "… try again in a moment");
            return;
        }
        var here = problemsAt(analysis.problems(), editor.caret());
        var version = tab.document().version();
        var unresolved = unresolvedClass(tab, here);
        if (unresolved == null) {
            withCreations(tab, here, created -> showContextActions(tab, version, here, List.of(), created));
            return;
        }
        Consumer<List<String>> found = classes -> SwingUtilities.invokeLater(() -> {
            withCreations(tab, here, created -> showContextActions(tab, version, here, classes, created));
        });
        java.importCandidates(tab.path(), tab.document().text(), unresolved, found);
    }

    /**
     * Has javac work out what could be created for the name of the first problem that is one it could not resolve, when
     * there is one, and hands it on, on the event dispatch thread.
     */
    private void withCreations(EditorTab tab, List<FileAnalysis.Problem> here, Consumer<List<Generated>> done) {
        var missing = here.stream().filter(IdeFrame::isMissing).findFirst().orElse(null);
        if (missing == null) {
            done.accept(List.of());
            return;
        }
        var text = tab.document().text();
        var unsaved = unsaved(tab);
        // A call's problem may start at what it is called on; the name is where the caret is, when it is in the problem.
        var caret = tab.editor().caret();
        var at = missing.covers(caret) ? caret : missing.start();
        java.insight(
            JavaController.Insight.CREATIONS,
            tab.path(),
            text,
            (analyzer, _) -> {
                var found = analyzer.creations(tab.path(), text, at, unsaved, () -> false);
                return found.isEmpty() ? analyzer.creations(tab.path(), text, missing.start(), unsaved, () -> false) : found;
            },
            found -> SwingUtilities.invokeLater(() -> done.accept((found == null) ? List.of() : found))
        );
    }

    /**
     * Whether a problem is that something the code names is not there, or does not take what it is given.
     */
    private static boolean isMissing(FileAnalysis.Problem problem) {
        var code = (problem.code() == null) ? "" : problem.code();
        return problem.error() && (code.startsWith("compiler.err.cant.resolve") || code.startsWith("compiler.err.cant.apply"));
    }

    /**
     * Whether a problem is that a class lacks methods it must implement.
     */
    private static boolean isUnimplemented(FileAnalysis.Problem problem) {
        return problem.error() && JavaAnalyzer.UNIMPLEMENTED.equals(problem.code());
    }

    /**
     * The problems at a position, errors first; those on its line when none is at it.
     */
    private static List<FileAnalysis.Problem> problemsAt(List<FileAnalysis.Problem> problems, Pos at) {
        var covering = new ArrayList<FileAnalysis.Problem>();
        var onLine = new ArrayList<FileAnalysis.Problem>();
        for (var problem : problems) {
            if (problem.covers(at)) {
                covering.add(problem);
            } else if (problem.start().line() == at.line()) {
                onLine.add(problem);
            }
        }
        var found = covering.isEmpty() ? onLine : covering;
        found.sort(Comparator.comparing((FileAnalysis.Problem problem) -> !problem.error()));
        return found;
    }

    /**
     * The class name javac could not resolve among the problems, which an import may supply, or null.
     */
    private static String unresolvedClass(EditorTab tab, List<FileAnalysis.Problem> problems) {
        for (var problem : problems) {
            var code = (problem.code() == null) ? "" : problem.code();
            if (!problem.error() || !code.startsWith("compiler.err.cant.resolve") || (problem.start().line() != problem.end().line())) {
                continue;
            }
            var line = tab.document().line(problem.start().line());
            var name = line.substring(Math.min(problem.start().column(), line.length()), Math.min(problem.end().column(), line.length()));
            if (CLASS_NAME.matcher(name).matches()) {
                return name;
            }
        }
        return null;
    }

    private void showContextActions(EditorTab tab,
                                    int version,
                                    List<FileAnalysis.Problem> here,
                                    List<String> imports,
                                    List<Generated> created) {
        if ((tabs.indexOfComponent(tab) < 0) || (tab.document().version() != version)) {
            return;
        }
        var menu = new JPopupMenu();
        for (var qualified : imports) {
            menu.add(contextAction("Import class " + qualified, Icons.QUICK_FIX, () -> importClass(tab, version, qualified)));
        }
        for (var each : created) {
            menu.add(contextAction(each.title(), Icons.QUICK_FIX, () -> refactorActions.insert(each)));
        }
        var inspections = new LinkedHashSet<Inspection>();
        for (var problem : here) {
            if (isUnimplemented(problem)) {
                Runnable implement = () -> generateActions.implement(tab, problem.end());
                menu.add(contextAction("Implement methods", Icons.QUICK_FIX, implement));
            }
            for (var fix : problem.fixes()) {
                var icon = problem.error() ? Icons.QUICK_FIX : Icons.INTENTION;
                menu.add(contextAction(fix.title(), icon, () -> applyFix(tab, version, fix)));
            }
            if (problem.inspection() != null) {
                inspections.add(problem.inspection());
            }
        }
        if (inspections.contains(Inspection.UNUSED_IMPORT)) {
            var optimize = IdeAction.OPTIMIZE_IMPORTS;
            menu.add(contextAction(optimize.label(), Icons.forAction(optimize), () -> optimizeImports(tab)));
        }
        if (!inspections.isEmpty()) {
            if (menu.getComponentCount() > 0) {
                menu.addSeparator();
            }
            for (var inspection : inspections) {
                menu.add(contextAction("Turn off “" + inspection.title() + "” for this project", null, () -> turnOff(inspection)));
            }
            Runnable edit = () -> openProjectSettings(ProjectSettingsDialog.INSPECTIONS_PAGE);
            menu.add(contextAction("Edit inspection settings…", Icons.SETTINGS, edit));
        }
        if (menu.getComponentCount() == 0) {
            showMessage("No context actions here");
            return;
        }
        contextActions = menu;
        var editor = tab.editor();
        var at = editor.pointBelow(editor.caret());
        menu.show(editor, at.x, at.y);
        MenuSelectionManager.defaultManager().setSelectedPath(new MenuElement[] {menu, (MenuElement) menu.getComponent(0)});
    }

    private static JMenuItem contextAction(String label, Icon icon, Runnable run) {
        var item = new JMenuItem(label, icon);
        item.addActionListener(_ -> {
            MenuSelectionManager.defaultManager().clearSelectedPath();
            run.run();
        });
        return item;
    }

    private void applyFix(EditorTab tab, int version, FileAnalysis.Fix fix) {
        var changes = new ArrayList<Document.Change>();
        for (var edit : fix.edits()) {
            changes.add(new Document.Change(edit.start(), edit.end(), edit.text()));
        }
        applyChanges(tab, version, changes, fix.title());
    }

    private void importClass(EditorTab tab, int version, String qualified) {
        var spot = Completions.ImportSpot.in(tab.document().lines());
        var at = new Pos(Math.min(spot.line(), tab.document().lineCount()), 0);
        applyChanges(tab, version, List.of(new Document.Change(at, at, spot.text(qualified))), "Imported " + qualified);
    }

    /**
     * Makes changes to a tab's text at {@code version} as one undoable edit, unless the tab has gone or its text has
     * changed since, which is said instead.
     */
    private void applyChanges(EditorTab tab, int version, List<Document.Change> changes, String message) {
        if (tabs.indexOfComponent(tab) < 0) {
            return;
        }
        if (tab.document().version() != version) {
            showMessage(tab.path().getFileName() + " changed meanwhile, so it was left as it is: try again");
            return;
        }
        if (!tab.editor().applyChanges(changes)) {
            showMessage(tab.path().getFileName() + " is read-only");
            return;
        }
        showMessage(message);
    }

    /**
     * Turns an inspection off in the project's settings, and analyses the file being edited again without it.
     */
    private void turnOff(Inspection inspection) {
        var settings = project.settings();
        var chosen = new HashMap<>(settings.inspections());
        if (inspection.enabledByDefault()) {
            chosen.put(inspection.id(), false);
        } else {
            chosen.remove(inspection.id());
        }
        var changed = settings.withInspections(chosen);
        try {
            project.saveSettings(changed);
            var how = "File › Project Settings › Inspections turns it on";
            showMessage("Turned off “" + inspection.title() + "” for this project; " + how);
        } catch (IOException e) {
            showMessage("Cannot keep the project settings: " + e.getMessage());
        }
        java.useInspections(changed.inspections());
        analyze(activeTab());
    }

    /**
     * Whether the caret is on a name whose data flow can be followed that way: to here, a variable or method declared
     * in the sources; from here, any variable or method; as javac resolved it in a Java file it has analysed as it is.
     */
    private boolean canFollowDataFlow(EditorTab tab, DataFlow.Direction direction) {
        var analysis = tab.currentAnalysis();
        if (!analysable(tab) || (analysis == null)) {
            return false;
        }
        var reference = analysis.referenceAt(tab.editor().caret());
        if (reference == null) {
            return false;
        }
        return (direction == DataFlow.Direction.TO_HERE) ? reference.dataFlowTo() : reference.dataFlowFrom();
    }

    /**
     * Shows in the data flow panel where the value of the variable, method or expression at the caret comes from, or
     * where it goes.
     */
    void dataFlow(DataFlow.Direction direction) {
        var tab = activeTab();
        if ((tab == null) || !analysable(tab)) {
            showMessage("Data flow works in the project's Java files");
            return;
        }
        if ((tab.currentAnalysis() != null) && !canFollowDataFlow(tab, direction)) {
            showMessage("Data flow: put the caret on a variable or a method");
            return;
        }
        dataFlowView.show(tab.path(), tab.editor().caret(), direction);
        showBottom(DATA_FLOW_CARD);
        dataFlowView.tree().requestFocusInWindow();
    }

    /**
     * The data flow panel, for tests.
     */
    DataFlowView dataFlowView() {
        return dataFlowView;
    }

    private boolean canFindUsages(EditorTab tab) {
        var analysis = tab.currentAnalysis();
        return analysable(tab) && (analysis != null) && (analysis.referenceAt(tab.editor().caret()) != null);
    }

    /**
     * A tab's context menu, on a right-click on its title (Ctrl+click on a Mac): closing it or the others, and git for
     * its file.
     */
    private void tabPopup(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        var index = tabs.indexAtLocation(event.getX(), event.getY());
        var terminal = (index < 0) ? null : terminalPanel.viewOf(tabs.getComponentAt(index));
        if (terminal != null) {
            tabMenu = terminalPanel.tabMenu(terminal);
            tabMenu.show(tabs, event.getX(), event.getY());
            return;
        }
        if ((index < 0) || !(tabs.getComponentAt(index) instanceof EditorTab tab)) {
            return;
        }
        var menu = new JPopupMenu();
        menu.add(popupItem(IdeAction.CLOSE_TAB, () -> closeTab(tabs.indexOfComponent(tab))));
        var others = item("Close Other Tabs", null, () -> closeTabs(each -> each != tab));
        others.setEnabled(tabs.getTabCount() > 1);
        menu.add(others);
        menu.add(item("Close All Tabs", null, () -> closeTabs(_ -> true)));
        menu.addSeparator();
        menu.add(gitMenu(tab));
        menu.add(historyMenu(tab));
        tabMenu = menu;
        menu.show(tabs, event.getX(), event.getY());
    }

    /**
     * Closes the tabs {@code closing} picks, asking about each one's unsaved changes.
     */
    private void closeTabs(Predicate<EditorTab> closing) {
        for (var index = tabs.getTabCount() - 1; index >= 0; index--) {
            if ((tabs.getComponentAt(index) instanceof EditorTab each) && closing.test(each)) {
                closeTab(index);
            }
        }
    }

    /**
     * The context menu's Refactor menu, as the main menu's; disabled outside the project's Java files.
     */
    private JMenu refactorMenu(EditorTab tab) {
        var menu = new JMenu("Refactor");
        if (!analysable(tab)) {
            menu.setEnabled(false);
            menu.setToolTipText("Refactorings work in the project's Java files");
            return menu;
        }
        menu.add(popupItem(IdeAction.RENAME, refactorActions::rename));
        menu.add(popupItem(IdeAction.CHANGE_SIGNATURE, refactorActions::changeSignature));
        menu.add(popupItem(IdeAction.MOVE, refactorActions::move));
        menu.addSeparator();
        menu.add(popupItem(IdeAction.EXTRACT_VARIABLE, refactorActions::extractVariable));
        menu.add(popupItem(IdeAction.EXTRACT_CONSTANT, refactorActions::extractConstant));
        menu.add(popupItem(IdeAction.EXTRACT_FIELD, refactorActions::extractField));
        menu.add(popupItem(IdeAction.EXTRACT_PARAMETER, refactorActions::extractParameter));
        menu.add(popupItem(IdeAction.EXTRACT_METHOD, refactorActions::extractMethod));
        menu.addSeparator();
        menu.add(popupItem(IdeAction.INLINE, refactorActions::inline));
        return menu;
    }

    /**
     * The Local History menu for a tab's file.
     */
    private JMenu historyMenu(EditorTab tab) {
        var menu = new JMenu("Local History");
        menu.setIcon(Icons.HISTORY);
        menu.add(popupItem(IdeAction.LOCAL_HISTORY, () -> historyTool.show(tab.path())));
        menu.add(popupItem(IdeAction.LOCAL_HISTORY_SELECTION, () -> historyTool.showSelection(tab)));
        return menu;
    }

    /**
     * Git for a tab's file, as IntelliJ IDEA's editor and tab menus have it: commit, add it, annotate it, compare it
     * with HEAD or a branch, its history and rolling back its changes; then the repository's push, pull, fetch, branches
     * and stash. Disabled for a file outside the repository.
     */
    private JMenu gitMenu(EditorTab tab) {
        var menu = new JMenu("Git");
        if (!gitActions.inRepository(tab.path())) {
            menu.setEnabled(false);
            menu.setToolTipText("The file is not in a git repository");
            return menu;
        }
        var unstaged = gitActions.change(tab.path(), false);
        var staged = gitActions.change(tab.path(), true);
        menu.add(popupItem(IdeAction.COMMIT, () -> showGitPanel(GitPanel.CHANGES)));
        var add = item("Add", null, () -> gitActions.stage(List.of(unstaged)));
        add.setEnabled(unstaged != null);
        add.setToolTipText("Stage the file's changes for the next commit");
        menu.add(add);
        menu.addSeparator();
        var blame = popupItem(IdeAction.BLAME, () -> toggleBlame(tab));
        if (tab.gutter().hasBlame()) {
            blame.setText("Close Annotations");
        }
        menu.add(blame);
        menu.add(popupItem(IdeAction.COMPARE_WITH_HEAD, () -> gitActions.compareWithRevision(tab, "HEAD", "HEAD")));
        menu.add(popupItem(IdeAction.COMPARE_WITH_BRANCH, () -> gitActions.compareWithBranch(tab)));
        menu.add(popupItem(IdeAction.FILE_HISTORY, () -> gitActions.history(tab)));
        var change = (unstaged != null) ? unstaged : staged;
        var rollback = item("Rollback…", null, () -> gitActions.discard(List.of(change)));
        rollback.setEnabled(change != null);
        rollback.setToolTipText("Discard the file's changes, staged or not");
        menu.add(rollback);
        menu.addSeparator();
        menu.add(popupItem(IdeAction.PUSH, () -> gitActions.push(false)));
        menu.add(popupItem(IdeAction.PULL_MERGE, () -> gitActions.pull(false)));
        menu.add(popupItem(IdeAction.FETCH, gitActions::fetch));
        menu.addSeparator();
        menu.add(popupItem(IdeAction.BRANCHES, () -> showBranchPopup(branch, 0, 0)));
        menu.add(popupItem(IdeAction.NEW_BRANCH, () -> gitActions.newBranch(null)));
        menu.add(popupItem(IdeAction.STASH, gitActions::stash));
        return menu;
    }

    /**
     * An action's item for a context menu, showing the action's first key; unlike the menu bar's, the keymap does not
     * bind it.
     */
    private static JMenuItem popupItem(IdeAction action, Runnable run) {
        var keys = Keymap.current().keys(action);
        return item(action.label(), keys.isEmpty() ? null : keys.getFirst(), run);
    }

    /**
     * The editor tabs, for tests.
     */
    JTabbedPane tabbedPane() {
        return tabs;
    }

    /**
     * The tab context menu last shown, for tests.
     */
    JPopupMenu tabMenu() {
        return tabMenu;
    }

    /**
     * The editor's context menu last shown, for tests.
     */
    JPopupMenu contextMenu() {
        return contextMenu;
    }

    /**
     * The context actions Alt+Enter last showed, for tests.
     */
    JPopupMenu contextActions() {
        return contextActions;
    }

    private static EditorTab tabOf(CodeEditor editor) {
        return (EditorTab) SwingUtilities.getAncestorOfClass(EditorTab.class, editor);
    }

    private void chooseFile() {
        var chooser = new JFileChooser(startFolder());
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        var file = chooser.getSelectedFile().toPath();
        if (project.root() == null) {
            openProject(file.toAbsolutePath().getParent());
        }
        openFile(file);
    }

    /**
     * Shows the active file's unsaved changes: the file on disk on the left, the editor's text on the right.
     */
    private void compareWithSaved() {
        var tab = activeTab();
        if (tab == null) {
            showMessage("Open a file to compare it");
            return;
        }
        compareWithDisk(tab);
    }

    /**
     * Shows a tab's file as it is on disk on the left, and the editor's text on the right.
     */
    private void compareWithDisk(EditorTab tab) {
        try {
            new DiffFrame(new DiffFrame.Fixed(Version.read("On disk", tab.path())), diffSide("Editor", tab.path())).setVisible(true);
        } catch (IOException e) {
            showMessage("Cannot read " + tab.path().getFileName() + ": " + e.getMessage());
        }
    }

    private void compareWithFile() {
        var tab = activeTab();
        if (tab == null) {
            showMessage("Open a file to compare it");
            return;
        }
        var other = chooseOne("Compare " + tab.path().getFileName() + " with");
        if (other == null) {
            return;
        }
        try {
            new DiffFrame(diffSide("Editor", tab.path()), new DiffFrame.Fixed(Version.read("Other", other))).setVisible(true);
        } catch (IOException e) {
            showMessage("Cannot read " + other.getFileName() + ": " + e.getMessage());
        }
    }

    /**
     * A file as a diff shows it now, to edit there: the document of its editor tab, with Save saving the tab. A file not
     * open is opened in a tab, without choosing it, so its edits are kept and saved as any editor's are, and the diff
     * and the editor never hold two texts of one file. A file that cannot be edited (a library's, one that is not
     * there) is shown read-only, as the editor or the disk has it.
     */
    DiffFrame.Side diffSide(String label, Path file) {
        var path = file.toAbsolutePath().normalize();
        var tab = Files.isRegularFile(path) ? openFile(path, false) : null;
        if ((tab != null) && tab.editor().isEditable()) {
            var tooltip = path + " — editable: edits are made in the file's editor tab, and Save saves the file";
            return new DiffFrame.Editable(label, path, tab.document(), () -> saveAndSay(tab), tooltip);
        }
        if (tab != null) {
            return new DiffFrame.Fixed(editorVersion(tab));
        }
        try {
            return new DiffFrame.Fixed(Version.read(label, path));
        } catch (IOException e) {
            var nothing = new Document.Text("", StandardCharsets.UTF_8, false);
            return new DiffFrame.Fixed(new Version(label + " (cannot be read)", nothing, path));
        }
    }

    private void compareTwoFiles() {
        var first = chooseOne("Compare: left file");
        var second = (first == null) ? null : chooseOne("Compare " + first.getFileName() + " with");
        if (second == null) {
            return;
        }
        try {
            new DiffFrame(Version.read("Left", first), Version.read("Right", second)).setVisible(true);
        } catch (IOException e) {
            showMessage("Cannot compare: " + e.getMessage());
        }
    }

    /**
     * Merges two versions of a file that share a base. The result is saved over our version, whose tab, if open and
     * unchanged, then shows the merged text.
     */
    private void mergeThreeFiles() {
        var base = chooseOne("Merge: the common ancestor (base)");
        var ours = (base == null) ? null : chooseOne("Merge: our version (the result is saved over it)");
        var theirs = (ours == null) ? null : chooseOne("Merge: their version");
        if (theirs == null) {
            return;
        }
        try {
            var frame = new MergeFrame(
                Version.read("Base", base),
                Version.read("Ours", ours),
                Version.read("Theirs", theirs),
                ours,
                _ -> checkDisk(),
                () -> { }
            );
            frame.setVisible(true);
        } catch (IOException e) {
            showMessage("Cannot merge: " + e.getMessage());
        }
    }

    static Version editorVersion(EditorTab tab) {
        var text = String.join("\n", tab.document().lines());
        return new Version("Editor", new Document.Text(text, StandardCharsets.UTF_8, false), tab.path());
    }

    private Path chooseOne(String title) {
        var chooser = new JFileChooser(startFolder());
        chooser.setDialogTitle(title);
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return null;
        }
        return chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
    }

    private void chooseFolder() {
        var chooser = new JFileChooser(startFolder());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            openProject(chooser.getSelectedFile().toPath());
        }
    }

    private File startFolder() {
        return (project.root() != null) ? project.root().toFile() : new File(System.getProperty("user.home"));
    }

    private void save() {
        var tab = activeTab();
        if (tab != null) {
            saveAndSay(tab);
        }
    }

    /**
     * Saves a tab's file, says so in the status bar, and reads the git status again.
     */
    private void saveAndSay(EditorTab tab) {
        if (saveTab(tab)) {
            showMessage("Saved " + tab.path().getFileName());
            git.refresh();
        }
    }

    private boolean saveTab(EditorTab tab) {
        if (!mayOverwrite(tab)) {
            return false;
        }
        try {
            tab.save();
            history.saved(tab.path());
            project.reindex(tab);
            refreshTitle(tab);
            build.fileSaved(tab.path());
            if (tab.gutter().hasBlame()) {
                annotate(tab, false);
            }
            return true;
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Cannot save " + tab.path() + ":\n" + e.getMessage(), "Save", JOptionPane.ERROR_MESSAGE);
            return false;
        }
    }

    private void closeTab(int index) {
        if (index < 0) {
            return;
        }
        var terminal = terminalPanel.viewOf(tabs.getComponentAt(index));
        if (terminal != null) {
            terminalPanel.closeAsked(terminal);
            return;
        }
        if (!(tabs.getComponentAt(index) instanceof EditorTab tab)) {
            return;
        }
        if (tab.document().isModified()) {
            var choice = JOptionPane.showConfirmDialog(
                this,
                "Save changes to " + tab.path().getFileName() + "?",
                "Close",
                JOptionPane.YES_NO_CANCEL_OPTION
            );
            if ((choice == JOptionPane.CANCEL_OPTION) || (choice == JOptionPane.CLOSED_OPTION)) {
                return;
            }
            if ((choice == JOptionPane.YES_OPTION) && !saveTab(tab)) {
                return;
            }
            // Answered No: the edits can still be found in the local history.
            giveUpEdits(tab.path());
        }
        tabs.removeTabAt(index);
        databaseTool.detach(tab);
        if (tabs.getTabCount() == 0) {
            cards.show(center, WELCOME_CARD);
            updateInfo();
        }
    }

    /**
     * Closes this window after asking about unsaved files; returns false if that was cancelled. The application ends
     * when its last window closes.
     */
    boolean closeWindow() {
        return closeWindow(exiting || (WINDOWS.size() == 1));
    }

    /**
     * Closes this window after asking about unsaved files, keeping the files it has open for the next time its project
     * opens; returns false if that was cancelled. With {@code reopen}, as when decaf4j ends, its project is opened again
     * at the next start; otherwise it is only listed among the recent ones.
     */
    boolean closeWindow(boolean reopen) {
        if (!saveAllFor("closing the window") || !databaseTool.canClose()) {
            return false;
        }
        saveWorkspace();
        saveTerminals(true);
        var root = project.root();
        if ((root != null) && !reopen) {
            updateRecentProjects(recent -> recent.withClosed(root));
        }
        dispose();
        ActivityMonitor.unlisten(cpuListener);
        git.close();
        build.close();
        runs.close();
        databaseTool.close();
        terminalPanel.closeAll();
        searches.stop();
        diskTimer.stop();
        analysisTimer.stop();
        completionMessageTimer.stop();
        java.close();
        history.close();
        disks.close();
        watcher.close();
        project.close();
        WINDOWS.remove(this);
        if (WINDOWS.isEmpty()) {
            System.exit(0);
        }
        return true;
    }

    /**
     * Closes every window, stopping at the first whose unsaved files the user does not want to leave.
     */
    private static void exitAll() {
        var asking = WINDOWS.stream().filter(Window::isActive).findFirst().orElse(WINDOWS.getFirst());
        if (!asking.confirmExit()) {
            return;
        }
        exiting = true;
        for (var window : List.copyOf(WINDOWS)) {
            if (!window.closeWindow()) {
                exiting = false;
                return;
            }
        }
    }

    /**
     * Offers to save modified files before something that needs them saved: a git command that reads or rewrites
     * files, or closing. Returns false if the user cancelled, or saving failed.
     */
    boolean saveAllFor(String what) {
        var unsaved = new ArrayList<EditorTab>();
        for (var i = 0; i < tabs.getTabCount(); i++) {
            if ((tabs.getComponentAt(i) instanceof EditorTab tab) && tab.document().isModified()) {
                unsaved.add(tab);
            }
        }
        if (unsaved.isEmpty()) {
            return true;
        }
        var closing = what.startsWith("closing");
        var options = closing ? new Object[] {"Save All", "Discard", "Cancel"} : new Object[] {"Save All", "Cancel"};
        var names = unsaved.size() == 1 ? unsaved.getFirst().path().getFileName().toString() : unsaved.size() + " files";
        var choice = JOptionPane.showOptionDialog(
            this,
            names + " " + ((unsaved.size() == 1) ? "has" : "have") + " unsaved changes. Save before " + what + "?",
            NAME,
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            options,
            "Save All"
        );
        if (choice == 0) {
            for (var tab : unsaved) {
                if (!saveTab(tab)) {
                    return false;
                }
            }
            return true;
        }
        if (!closing || (choice != 1)) {
            return false;
        }
        unsaved.forEach(tab -> giveUpEdits(tab.path()));
        return true;
    }

    private void tabSelected() {
        updateInfo();
        checkDisk();
        // Files open in other tabs may have changed since it was analysed.
        analyze(activeTab());
        var tab = activeTab();
        if (tab != null) {
            // An HTML or Markdown file shows what the user last chose, in this tab or another.
            tab.showPreview(EditorTab.previewPreferred());
            SwingUtilities.invokeLater(() -> {
                if (tab.previewShown()) {
                    tab.preview().panel().requestFocusInWindow();
                } else {
                    tab.editor().requestFocusInWindow();
                }
            });
        }
        var terminal = (tabs.getSelectedComponent() == null) ? null : terminalPanel.viewOf(tabs.getSelectedComponent());
        if ((terminal != null) && !addingQuietly) {
            SwingUtilities.invokeLater(terminal::requestFocusInWindow);
        }
    }

    /**
     * The editor's tabs as the terminal panel puts terminals among them.
     */
    private final class TerminalTabs implements TerminalPanel.EditorArea {

        @Override
        public void add(Component component, String title, Icon icon, boolean select) {
            // The first tab is chosen as it is added; one not asked to be chosen does not take the keyboard then.
            addingQuietly = !select;
            try {
                tabs.addTab(title, icon, component);
            } finally {
                addingQuietly = false;
            }
            cards.show(center, TABS_CARD);
            if (select) {
                tabs.setSelectedComponent(component);
            }
        }

        @Override
        public void remove(Component component) {
            var index = tabs.indexOfComponent(component);
            if (index < 0) {
                return;
            }
            tabs.removeTabAt(index);
            if (tabs.getTabCount() == 0) {
                cards.show(center, WELCOME_CARD);
                updateInfo();
            }
        }

        @Override
        public void select(Component component) {
            var index = tabs.indexOfComponent(component);
            if (index >= 0) {
                tabs.setSelectedIndex(index);
            }
        }

        @Override
        public void update(Component component, String title, Icon icon, String tooltip) {
            var index = tabs.indexOfComponent(component);
            if (index < 0) {
                return;
            }
            if (!title.equals(tabs.getTitleAt(index))) {
                tabs.setTitleAt(index, title);
            }
            if (tabs.getIconAt(index) != icon) {
                tabs.setIconAt(index, icon);
            }
            if ((tooltip != null) && !tooltip.equals(tabs.getToolTipTextAt(index))) {
                tabs.setToolTipTextAt(index, tooltip);
            }
        }

        @Override
        public boolean isSeen(Component component) {
            return (tabs.getSelectedComponent() == component) && tabs.isShowing() && isActive();
        }
    }

    /**
     * Draws each editor tab's title in the colour of its file's git status, or in the tabs' own when it has none.
     */
    private void colorTabs() {
        for (var i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof EditorTab tab) {
                tabs.setForegroundAt(i, fileStatuses.color(tab.path()));
            }
        }
    }

    /**
     * The colour a tab's title is drawn in, for tests: its file's status's, or the tabs' own when it has none.
     */
    Color tabColor(EditorTab tab) {
        var index = tabs.indexOfComponent(tab);
        return (index < 0) ? null : tabs.getForegroundAt(index);
    }

    private void refreshTitle(EditorTab tab) {
        var index = tabs.indexOfComponent(tab);
        if ((index >= 0) && !tabs.getTitleAt(index).equals(tab.title())) {
            tabs.setTitleAt(index, tab.title());
        }
    }

    private void updateInfo() {
        var parts = new ArrayList<String>();
        var tab = activeTab();
        if (tab != null) {
            var caret = tab.editor().caret();
            var carets = tab.editor().selections().size();
            parts.add((carets > 1) ? carets + " carets" : "Ln %d, Col %d".formatted(caret.line() + 1, caret.column() + 1));
            var analysis = tab.lastAnalysis();
            if (analysis != null) {
                parts.add(problems(analysis.errorCount(), analysis.warningCount()));
            } else if (!analysisOn && analysable(tab)) {
                parts.add("Java analysis off");
            }
            parts.add(tab.language().name());
            parts.add(tab.document().charsetName());
            parts.add(tab.document().lineSeparatorName());
        }
        if (!pipeline.isEmpty()) {
            parts.add("Java2D: " + pipeline);
        }
        info.setText(String.join("    ", parts));
    }

    /**
     * The problems javac found, for the status bar: {@code 2 errors, 1 warning}, or {@code No problems}.
     */
    static String problems(long errors, long warnings) {
        if ((errors == 0) && (warnings == 0)) {
            return "No problems";
        }
        var parts = new ArrayList<String>();
        if (errors > 0) {
            parts.add(errors + ((errors == 1) ? " error" : " errors"));
        }
        if (warnings > 0) {
            parts.add(warnings + ((warnings == 1) ? " warning" : " warnings"));
        }
        return String.join(", ", parts);
    }

    /**
     * Names the Java2D rendering pipeline from the class of the window's graphics configuration.
     */
    static String pipelineName(GraphicsConfiguration configuration) {
        var name = configuration.getClass().getSimpleName();
        if (name.startsWith("GLX") || name.startsWith("WGL") || name.startsWith("CGL")) {
            return "OpenGL";
        }
        if (name.startsWith("XR")) {
            return "XRender";
        }
        if (name.startsWith("D3D")) {
            return "Direct3D";
        }
        if (name.startsWith("MTL")) {
            return "Metal";
        }
        return name;
    }

    private JPanel welcome() {
        var logo = Logo.welcome();
        var heading = (logo == null) ? "<p style='font-size:16pt'>decaf4j</p>" : "";
        var text = """
            <html><div style='text-align:center'>
            %s
            <p>An IDE for the agentic era.</p><br>
            <p>Open a folder: Ctrl+Shift+O &nbsp;&nbsp; Open a file: Ctrl+O</p><br>
            <p>Ctrl+click a name, or press Ctrl+B, to go to its declaration.<br>Alt+Left goes back.</p>
            </div></html>
            """.formatted(heading);
        var label = new JLabel(text, SwingConstants.CENTER);
        label.setIcon(logo);
        label.setHorizontalTextPosition(SwingConstants.CENTER);
        label.setVerticalTextPosition(SwingConstants.BOTTOM);
        label.setIconTextGap(28);
        var panel = new JPanel(new BorderLayout());
        panel.add(label, BorderLayout.CENTER);
        return panel;
    }

    private JPanel statusBar() {
        var bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createEmptyBorder(3, 10, 3, 10));
        // A size smaller than the interface font, which FlatLaf derives again when the interface font changes.
        message.putClientProperty(FlatClientProperties.STYLE_CLASS, "medium");
        info.putClientProperty(FlatClientProperties.STYLE_CLASS, "medium");
        branch.putClientProperty(FlatClientProperties.STYLE_CLASS, "medium");
        branch.setIcon(Icons.BRANCH);
        branch.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        branch.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 16));
        branch.setVisible(false);
        branch.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                showBranchPopup(branch, 0, 0);
            }
        });
        worktree.putClientProperty(FlatClientProperties.STYLE_CLASS, "medium");
        worktree.setIcon(Icons.WORKTREE);
        worktree.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        worktree.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 16));
        worktree.setToolTipText("This window's worktree: click to go to another");
        worktree.setVisible(false);
        worktree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                var menu = worktreePopup();
                menu.show(worktree, 0, -menu.getPreferredSize().height);
            }
        });
        worktreesPanel.onRows(this::showWorktree);
        var left = new JPanel(new BorderLayout());
        left.setOpaque(false);
        left.add(worktree, BorderLayout.WEST);
        left.add(branch, BorderLayout.CENTER);
        bar.add(left, BorderLayout.WEST);
        bar.add(message, BorderLayout.CENTER);
        var right = new JPanel(new BorderLayout(16, 0));
        right.setOpaque(false);
        waitingNotice.putClientProperty(FlatClientProperties.STYLE_CLASS, "medium");
        waitingNotice.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        waitingNotice.setVisible(false);
        waitingNotice.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                goToWaiting();
            }
        });
        var notices = new JPanel(new BorderLayout(16, 0));
        notices.setOpaque(false);
        notices.add(waitingNotice, BorderLayout.WEST);
        notices.add(activity, BorderLayout.EAST);
        right.add(notices, BorderLayout.WEST);
        right.add(info, BorderLayout.CENTER);
        cpuLink.putClientProperty(FlatClientProperties.STYLE_CLASS, "medium");
        cpuLink.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        cpuLink.setToolTipText("The share of a processor decaf4j and the programs it started use: click for the Activity Monitor");
        cpuLink.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                toggleActivityMonitor();
            }
        });
        right.add(cpuLink, BorderLayout.EAST);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    /**
     * Shows in the status bar the work the controllers report while it runs.
     */
    private void followActivities() {
        var all = List.of(
            project.activities(),
            build.activities(),
            git.activities(),
            runs.activities(),
            searches.activities(),
            java.activities(),
            history.activities(),
            databaseTool.controller().activities()
        );
        Runnable changed = () -> SwingUtilities.invokeLater(() -> {
            var running = new ArrayList<String>();
            for (var each : all) {
                running.addAll(each.running());
            }
            activity.setRunning(running);
        });
        for (var each : all) {
            each.onChange(changed);
        }
    }

    /**
     * The status bar's activity indicator, for tests.
     */
    ActivityIndicator activityIndicator() {
        return activity;
    }

    private JMenuBar menuBar() {
        var file = new JMenu("File");
        file.add(item(IdeAction.OPEN_FILE, this::chooseFile));
        file.add(item(IdeAction.OPEN_FOLDER, this::chooseFolder));
        recentMenu.addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent event) {
                fillRecentMenu();
            }

            @Override
            public void menuDeselected(MenuEvent event) {
            }

            @Override
            public void menuCanceled(MenuEvent event) {
            }
        });
        fillRecentMenu();
        file.add(recentMenu);
        file.add(item(IdeAction.SAVE, this::save));
        file.add(item(IdeAction.CLOSE_TAB, () -> closeTab(tabs.getSelectedIndex())));
        file.addSeparator();
        var localHistory = new JMenu("Local History");
        localHistory.setIcon(Icons.HISTORY);
        localHistory.add(item(IdeAction.LOCAL_HISTORY, this::showLocalHistory));
        localHistory.add(item(IdeAction.LOCAL_HISTORY_SELECTION, this::showSelectionHistory));
        localHistory.addSeparator();
        localHistory.add(item(IdeAction.RECENT_CHANGES, () -> historyTool.show((project.root() == null) ? Path.of("") : project.root())));
        Runnable labelled = () -> showMessage("The project's local history has the label");
        localHistory.add(item(IdeAction.PUT_LABEL, () -> historyTool.putLabel(labelled)));
        file.add(localHistory);
        file.addSeparator();
        file.add(item(IdeAction.SETTINGS, this::openSettings));
        file.add(item(IdeAction.PROJECT_SETTINGS, this::openProjectSettings));
        file.addSeparator();
        file.add(item(IdeAction.CLOSE_WINDOW, this::closeWindow));
        file.add(item(IdeAction.EXIT, IdeFrame::exitAll));
        var edit = new JMenu("Edit");
        edit.add(item(IdeAction.FIND, () -> find(false)));
        edit.add(item(IdeAction.REPLACE, () -> find(true)));
        edit.add(item(IdeAction.FIND_NEXT, () -> findAgain(true)));
        edit.add(item(IdeAction.FIND_PREVIOUS, () -> findAgain(false)));
        edit.addSeparator();
        edit.add(item(IdeAction.FIND_IN_FILES, this::findInFiles));
        edit.add(item(IdeAction.REPLACE_IN_FILES, this::replaceInFiles));
        edit.add(item(IdeAction.NEXT_RESULT, searchPanel::next));
        edit.add(item(IdeAction.PREVIOUS_RESULT, searchPanel::previous));
        edit.add(item(IdeAction.FIND_USAGES, this::findUsages));
        edit.add(item(IdeAction.DATA_FLOW_TO_HERE, () -> dataFlow(DataFlow.Direction.TO_HERE)));
        edit.add(item(IdeAction.DATA_FLOW_FROM_HERE, () -> dataFlow(DataFlow.Direction.FROM_HERE)));
        edit.add(item(IdeAction.SEARCH_PANEL, this::toggleSearchPanel));
        edit.addSeparator();
        edit.add(item(IdeAction.TOGGLE_LINE_COMMENT, () -> withTab(tab -> tab.editor().toggleLineComment())));
        edit.add(item(IdeAction.COMPLETE, () -> withTab(tab -> complete(tab.editor(), true))));
        edit.addSeparator();
        var lines = new JMenu("Lines");
        lines.add(editorItem(IdeAction.DUPLICATE, editor -> editor.commands().duplicate()));
        lines.add(editorItem(IdeAction.DELETE_LINE, editor -> editor.commands().deleteLines()));
        lines.add(editorItem(IdeAction.JOIN_LINES, editor -> editor.commands().joinLines()));
        lines.add(editorItem(IdeAction.MOVE_LINE_UP, editor -> editor.commands().moveLines(false)));
        lines.add(editorItem(IdeAction.MOVE_LINE_DOWN, editor -> editor.commands().moveLines(true)));
        lines.add(editorItem(IdeAction.MOVE_STATEMENT_UP, editor -> editor.commands().moveStatement(false)));
        lines.add(editorItem(IdeAction.MOVE_STATEMENT_DOWN, editor -> editor.commands().moveStatement(true)));
        edit.add(lines);
        var carets = new JMenu("Selection and Carets");
        carets.add(editorItem(IdeAction.EXTEND_SELECTION, editor -> editor.commands().extendSelection()));
        carets.add(editorItem(IdeAction.SHRINK_SELECTION, editor -> editor.commands().shrinkSelection()));
        carets.addSeparator();
        carets.add(editorItem(IdeAction.SELECT_NEXT_OCCURRENCE, editor -> editor.commands().selectNextOccurrence()));
        carets.add(editorItem(IdeAction.UNSELECT_OCCURRENCE, editor -> editor.commands().unselectOccurrence()));
        carets.add(editorItem(IdeAction.SELECT_ALL_OCCURRENCES, editor -> editor.commands().selectAllOccurrences()));
        carets.add(editorItem(IdeAction.CARET_PER_LINE, editor -> editor.commands().caretPerLine()));
        carets.add(editorItem(IdeAction.CLONE_CARET_ABOVE, editor -> editor.cloneCaret(-1)));
        carets.add(editorItem(IdeAction.CLONE_CARET_BELOW, editor -> editor.cloneCaret(1)));
        edit.add(carets);
        var folding = new JMenu("Folding");
        folding.add(item(IdeAction.FOLD, () -> withTab(tab -> tab.editor().foldAtCaret())));
        folding.add(item(IdeAction.UNFOLD, () -> withTab(tab -> tab.editor().unfoldAtCaret())));
        folding.add(item(IdeAction.FOLD_ALL, () -> withTab(tab -> tab.editor().foldAll())));
        folding.add(item(IdeAction.UNFOLD_ALL, () -> withTab(tab -> tab.editor().unfoldAll())));
        edit.add(folding);
        edit.addSeparator();
        edit.add(item(IdeAction.EDITOR_ONLY, () -> showPreview(false)));
        edit.add(item(IdeAction.PREVIEW_ONLY, () -> showPreview(true)));
        var navigate = new JMenu("Navigate");
        navigate.add(item(IdeAction.SEARCH_EVERYWHERE, this::searchEverywhere));
        navigate.add(item(IdeAction.GO_TO_CLASS, this::goToClass));
        navigate.add(item(IdeAction.GO_TO_FILE, this::goToFile));
        navigate.add(item(IdeAction.GO_TO_DECLARATION, this::goToDeclarationAtCaret));
        navigate.add(item(IdeAction.GO_TO_IMPLEMENTATION, this::goToImplementationAtCaret));
        navigate.add(item(IdeAction.GO_TO_SUPER_METHOD, this::goToSuperMethodAtCaret));
        navigate.add(item(IdeAction.GO_TO_LINE, this::goToLine));
        navigate.add(item(IdeAction.MATCHING_BRACKET, () -> withTab(tab -> tab.editor().goToMatchingBracket())));
        navigate.add(item(IdeAction.NEXT_PROBLEM, () -> withTab(tab -> tab.editor().goToNextProblem())));
        navigate.add(item(IdeAction.PREVIOUS_PROBLEM, () -> withTab(tab -> tab.editor().goToPreviousProblem())));
        navigate.add(item(IdeAction.BACK, navigation::back));
        navigate.add(item(IdeAction.FORWARD, navigation::forward));
        var code = new JMenu("Code");
        code.add(item(IdeAction.SHOW_CONTEXT_ACTIONS, () -> withTab(tab -> showContextActions(tab.editor()))));
        code.addSeparator();
        code.add(item(IdeAction.GENERATE, generateActions::choose));
        code.add(item(IdeAction.OVERRIDE_METHODS, () -> generateActions.generate(Generate.Kind.OVERRIDE)));
        code.add(item(IdeAction.IMPLEMENT_METHODS, () -> generateActions.generate(Generate.Kind.IMPLEMENT)));
        code.add(editorItem(IdeAction.SURROUND_WITH, editor -> editor.commands().surround()));
        code.add(editorItem(IdeAction.INSERT_LIVE_TEMPLATE, editor -> editor.commands().chooseTemplate()));
        code.addSeparator();
        code.add(item(IdeAction.REFORMAT_CODE, () -> withTab(this::reformatCode)));
        code.add(item(IdeAction.OPTIMIZE_IMPORTS, () -> withTab(this::optimizeImports)));
        var refactor = new JMenu("Refactor");
        refactor.add(item(IdeAction.RENAME, refactorActions::rename));
        refactor.add(item(IdeAction.CHANGE_SIGNATURE, refactorActions::changeSignature));
        refactor.add(item(IdeAction.MOVE, refactorActions::move));
        refactor.addSeparator();
        refactor.add(item(IdeAction.EXTRACT_VARIABLE, refactorActions::extractVariable));
        refactor.add(item(IdeAction.EXTRACT_CONSTANT, refactorActions::extractConstant));
        refactor.add(item(IdeAction.EXTRACT_FIELD, refactorActions::extractField));
        refactor.add(item(IdeAction.EXTRACT_PARAMETER, refactorActions::extractParameter));
        refactor.add(item(IdeAction.EXTRACT_METHOD, refactorActions::extractMethod));
        refactor.addSeparator();
        refactor.add(item(IdeAction.INLINE, refactorActions::inline));
        var compare = new JMenu("Compare");
        compare.add(item(IdeAction.COMPARE_WITH_SAVED, this::compareWithSaved));
        compare.add(item(IdeAction.COMPARE_WITH_FILE, this::compareWithFile));
        compare.add(item(IdeAction.COMPARE_TWO_FILES, this::compareTwoFiles));
        compare.addSeparator();
        compare.add(item(IdeAction.MERGE_THREE_FILES, this::mergeThreeFiles));
        compare.addSeparator();
        compare.add(item(IdeAction.COMPARE_WITH_HEAD, () -> withTab(tab -> gitActions.compareWithRevision(tab, "HEAD", "HEAD"))));
        compare.add(item(IdeAction.COMPARE_WITH_BRANCH, () -> withTab(gitActions::compareWithBranch)));
        var bar = new JMenuBar();
        bar.add(file);
        bar.add(edit);
        bar.add(navigate);
        bar.add(code);
        bar.add(refactor);
        bar.add(compare);
        bar.add(gitMenu());
        bar.add(buildMenu());
        bar.add(runMenu());
        bar.add(profileMenu());
        bar.add(databaseMenu());
        var window = new JMenu("Window");
        window.add(item(IdeAction.PROJECT_PANEL, this::toggleProjectPanel));
        window.add(item(IdeAction.TERMINAL_PANEL, this::toggleTerminalPanel));
        window.add(item(IdeAction.WORKTREES_PANEL, this::toggleWorktreesPanel));
        window.add(item(IdeAction.AGENT_NEEDING_YOU, this::goToWaiting));
        window.add(item(IdeAction.ACTIVITY_MONITOR, this::toggleActivityMonitor));
        window.add(item(IdeAction.HIDE_TOOL_WINDOW, this::hideToolWindow));
        bar.add(window);
        bar.add(Box.createHorizontalGlue());
        bar.add(runToolbar());
        return bar;
    }

    /**
     * The Database menu: running a console's statements and explaining them, the history, transactions, consoles,
     * connections and the Database tool window.
     */
    private JMenu databaseMenu() {
        var menu = new JMenu("Database");
        menu.add(item(IdeAction.DB_EXECUTE, () -> withConsole(bar -> databaseTool.execute(bar, DatabaseController.Kind.EXECUTE))));
        menu.add(item(IdeAction.DB_EXPLAIN, () -> withConsole(bar -> databaseTool.execute(bar, DatabaseController.Kind.EXPLAIN))));
        Runnable analyze = () -> withConsole(bar -> databaseTool.execute(bar, DatabaseController.Kind.EXPLAIN_ANALYZE));
        menu.add(item(IdeAction.DB_EXPLAIN_ANALYZE, analyze));
        menu.add(item(IdeAction.DB_HISTORY, () -> databaseTool.showHistory(activeTab())));
        menu.addSeparator();
        menu.add(item(IdeAction.DB_COMMIT, () -> withConsole(databaseTool::commit)));
        menu.add(item(IdeAction.DB_ROLLBACK, () -> withConsole(databaseTool::rollback)));
        menu.addSeparator();
        menu.add(item(IdeAction.DB_NEW_CONSOLE, this::newConsole));
        menu.add(item(IdeAction.DB_CONNECTIONS, () -> databaseTool.editConnections(null)));
        var add = new JMenu("New Connection");
        for (var kind : DatabaseKind.choices()) {
            add.add(item(kind.label(), null, () -> databaseTool.addConnection(kind)));
        }
        menu.add(add);
        menu.add(item(IdeAction.DB_PANEL, this::toggleDatabasePanel));
        return menu;
    }

    /**
     * Runs a database action on the console in the editor; says so when the file in the editor is not SQL.
     */
    private void withConsole(Consumer<SqlBar> action) {
        var tab = activeTab();
        var bar = (tab == null) ? null : databaseTool.bar(tab);
        if (bar == null) {
            showMessage("Open an SQL file or a console to run statements (Database › New Console)");
            return;
        }
        action.accept(bar);
    }

    /**
     * Opens a console on the connection of the SQL file in the editor, or the one chosen in the tool window, or the only
     * one; asks for a connection when there is none.
     */
    private void newConsole() {
        if (project.root() == null) {
            showMessage("Open a project folder first");
            return;
        }
        var profiles = databaseTool.controller().profiles().profiles();
        if (profiles.isEmpty()) {
            databaseTool.editConnections(null);
            return;
        }
        var tab = activeTab();
        var bar = (tab == null) ? null : databaseTool.bar(tab);
        var profileId = (bar == null) ? null : bar.profileId();
        if (profileId == null) {
            profileId = databaseTool.panel().selectedProfileId();
        }
        if (profileId == null) {
            profileId = profiles.getFirst().id();
        }
        databaseTool.newConsole(profileId, "");
    }

    void toggleDatabasePanel() {
        if (databaseTool.panel().isVisible()) {
            hideDatabasePanel();
        } else {
            showDatabasePanel();
        }
    }

    void showDatabasePanel() {
        var panel = databaseTool.panel();
        if (!panel.isVisible()) {
            panel.setVisible(true);
            rightSplit.setDividerSize(6);
            rightSplit.setDividerLocation(Math.max(300, rightSplit.getWidth() - DATABASE_PANEL_WIDTH));
        }
        databaseTool.panel().tree().requestFocusInWindow();
    }

    void hideDatabasePanel() {
        databaseTool.panel().setVisible(false);
        rightSplit.setDividerSize(0);
    }

    /**
     * The database client, for tests.
     */
    DatabaseTool databaseTool() {
        return databaseTool;
    }

    /**
     * What the database client needs of the window.
     */
    private final class DatabaseHost implements DatabaseTool.Host {

        @Override
        public Component window() {
            return IdeFrame.this;
        }

        @Override
        public void showResults() {
            showBottom(DATABASE_CARD);
        }

        @Override
        public void showDatabasePanel() {
            IdeFrame.this.showDatabasePanel();
        }

        @Override
        public void showMessage(String text) {
            IdeFrame.this.showMessage(text);
        }

        @Override
        public EditorTab openFile(Path file) {
            return IdeFrame.this.openFile(file);
        }
    }

    private JMenu profileMenu() {
        var menu = new JMenu("Profile");
        menu.add(item(IdeAction.PROFILE_THREADS, profiler::chooseForThreads));
        menu.add(item(IdeAction.PROFILE_MEMORY, profiler::chooseForMemory));
        menu.add(item(IdeAction.PROFILE_RECORD, profiler::chooseForRecording));
        menu.addSeparator();
        menu.add(item(IdeAction.PROFILE_OPEN, profiler::chooseFile));
        return menu;
    }

    /**
     * Shows in the editor what the profiler's windows name.
     */
    private final class ProfilerHost implements HeapFrame.Host {

        @Override
        public void openLine(StackLine line) {
            if (line.file() == null) {
                showMessage("No source found for " + line);
                return;
            }
            var path = new ConsoleLinks.ClassLine(line.className(), line.file(), line.line()).sourcePath();
            var file = sourceOf(new Frame(0, line.className(), "", path, line.line()));
            if (file == null) {
                showMessage("No source found for " + line);
                return;
            }
            show(new Location(file, new Pos(Math.max(0, line.line() - 1), 0)));
            toFront();
        }

        @Override
        public boolean isOwn(String className) {
            var outermost = className.replaceFirst("[$/].*", "");
            var file = Path.of(outermost.replace('.', '/') + ".java");
            return project.index().lookup(outermost.substring(outermost.lastIndexOf('.') + 1)).stream()
                .anyMatch(symbol -> symbol.file().endsWith(file));
        }

        @Override
        public void openClass(String className) {
            var path = className.replaceFirst("[$/].*", "").replace('.', '/') + ".java";
            var file = sourceOf(new Frame(0, className, "", path, 1));
            if (file == null) {
                showMessage("No source found for " + className);
                return;
            }
            var name = className.substring(Math.max(className.lastIndexOf('.'), className.lastIndexOf('$')) + 1);
            var place = project.index().lookup(name).stream()
                .filter(symbol -> symbol.file().equals(file))
                .findFirst()
                .map(symbol -> new Pos(symbol.line(), symbol.column()))
                .orElse(new Pos(0, 0));
            show(new Location(file, place));
            toFront();
        }
    }

    private JMenu runMenu() {
        var menu = new JMenu("Run");
        var runSelected = item(IdeAction.RUN, this::runSelected);
        menu.add(runSelected);
        menu.add(item(IdeAction.RUN_CURRENT_FILE, this::runCurrentFile));
        menu.add(item(IdeAction.EDIT_CONFIGURATIONS, () -> editRunConfigurations(false)));
        menu.addSeparator();
        var debugSelected = item(IdeAction.DEBUG, this::debugSelected);
        menu.add(debugSelected);
        menu.add(item(IdeAction.DEBUG_CURRENT_FILE, this::debugCurrentFile));
        menu.add(item(IdeAction.ATTACH_DEBUGGER, this::attachDebugger));
        menu.addSeparator();
        var rerunTests = item(IdeAction.RERUN_TESTS, tests::rerunLast);
        menu.add(rerunTests);
        var rerunFailed = item(IdeAction.RERUN_FAILED_TESTS, tests::rerunLastFailed);
        menu.add(rerunFailed);
        menu.addSeparator();
        var stop = item(IdeAction.STOP, this::stopRun);
        menu.add(stop);
        menu.add(item(IdeAction.RUN_PANEL, this::toggleRunPanel));
        menu.addSeparator();
        menu.add(item(IdeAction.TOGGLE_BREAKPOINT, this::toggleBreakpointAtCaret));
        menu.add(item(IdeAction.VIEW_BREAKPOINTS, this::viewBreakpoints));
        var stepping = new ArrayList<JMenuItem>();
        stepping.add(item(IdeAction.RESUME, () -> withDebugRun(runs::resume)));
        var pause = item(IdeAction.PAUSE, () -> withDebugRun(runs::pause));
        stepping.add(item(IdeAction.STEP_OVER, () -> step(DebugSession.Step.OVER)));
        stepping.add(item(IdeAction.STEP_INTO, () -> step(DebugSession.Step.INTO)));
        stepping.add(item(IdeAction.STEP_OUT, () -> step(DebugSession.Step.OUT)));
        stepping.add(item(IdeAction.RUN_TO_CURSOR, this::runToCursor));
        stepping.add(item(IdeAction.EVALUATE, this::evaluateExpression));
        menu.add(stepping.getFirst());
        menu.add(pause);
        for (var each : stepping.subList(1, stepping.size())) {
            menu.add(each);
        }
        var reload = item(IdeAction.RELOAD_CLASSES, () -> withDebugRun(this::reloadClasses));
        menu.add(reload);
        menu.addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent event) {
                var selected = runs.configurations().selectedConfiguration();
                runSelected.setText((selected == null) ? "Run" : "Run '" + selected.name() + "'");
                runSelected.setEnabled(selected != null);
                debugSelected.setText((selected == null) ? "Debug" : "Debug '" + selected.name() + "'");
                debugSelected.setEnabled(selected != null);
                var last = tests.last();
                rerunTests.setEnabled(last != null);
                rerunFailed.setEnabled((last != null) && !last.isRunning() && !last.tests().failures().isEmpty());
                stop.setEnabled(!runs.active().isEmpty());
                var debugRun = debugRun();
                var stopped = (debugRun != null) && (debugRun.pause() != null);
                for (var each : stepping) {
                    each.setEnabled(stopped);
                }
                // Evaluate shows the debugger even while the program runs, to set up watches.
                stepping.getLast().setEnabled(debugRun != null);
                reload.setEnabled(debugRun != null);
                pause.setEnabled((debugRun != null) && !stopped && debugRun.isDebuggerConnected());
            }

            @Override
            public void menuDeselected(MenuEvent event) {
                // An item left disabled would leave its key dead until the menu is opened again.
                stepping.forEach(each -> each.setEnabled(true));
                List.of(pause, reload, stop).forEach(each -> each.setEnabled(true));
            }

            @Override
            public void menuCanceled(MenuEvent event) {
                // Nothing to do.
            }
        });
        return menu;
    }

    /**
     * The configuration to run and buttons that run and stop it, at the right end of the menu bar.
     */
    private JPanel runToolbar() {
        var panel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        panel.setOpaque(false);
        Keymap.tooltip(runChoice, IdeAction.RUN, "The run configuration Run", " runs");
        runChoice.setPrototypeDisplayValue("A run configuration name");
        runChoice.addActionListener(_ -> {
            if (!listingRunChoices && (runChoice.getSelectedItem() instanceof String name)) {
                runs.select(name);
            }
        });
        var run = toolbarButton(Icons.RUN);
        Keymap.tooltip(run, IdeAction.RUN, "Run", "");
        run.setFocusable(false);
        run.addActionListener(_ -> runSelected());
        var debug = toolbarButton(Icons.DEBUG);
        Keymap.tooltip(debug, IdeAction.DEBUG, "Debug", "");
        debug.setFocusable(false);
        debug.addActionListener(_ -> debugSelected());
        var stop = toolbarButton(Icons.STOP);
        Keymap.tooltip(stop, IdeAction.STOP, "Stop", "");
        stop.setFocusable(false);
        stop.addActionListener(_ -> stopRun());
        var edit = toolbarButton(Icons.SETTINGS);
        edit.setToolTipText("Edit Configurations…");
        edit.setFocusable(false);
        edit.addActionListener(_ -> editRunConfigurations(false));
        panel.add(runChoice);
        panel.add(run);
        panel.add(debug);
        panel.add(stop);
        panel.add(edit);
        listRunChoices(runs.configurations());
        return panel;
    }

    private static JButton toolbarButton(Icon icon) {
        var button = new JButton(icon);
        button.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        return button;
    }

    private void listRunChoices(RunConfigurations configurations) {
        listingRunChoices = true;
        try {
            runChoices.removeAllElements();
            for (var each : configurations.list()) {
                runChoices.addElement(each.name());
            }
            runChoices.setSelectedItem(configurations.selected());
            runChoice.setEnabled(!configurations.list().isEmpty());
        } finally {
            listingRunChoices = false;
        }
    }

    private void runSelected() {
        if (project.root() == null) {
            showMessage("Open a project folder first");
            return;
        }
        saveModifiedTabs();
        runs.runSelected();
    }

    /**
     * Runs the test at the caret of the file in the editor, or the file, with the configuration made for it, or a new one.
     */
    void runCurrentFile() {
        var tab = runnableTab();
        if (tab != null) {
            tests.runAtCaret(tab, false);
        }
    }

    /**
     * Debugs what {@link #runCurrentFile} runs.
     */
    void debugCurrentFile() {
        var tab = runnableTab();
        if (tab != null) {
            tests.runAtCaret(tab, true);
        }
    }

    /**
     * Has javac analyse a tab's file as it is; {@code done} gets the result on another thread. One javac does not analyse,
     * as in a project with Java analysis off, is analysed for this once.
     */
    void analyze(EditorTab tab, Consumer<JavaController.Result> done) {
        java.analyze(tab.path(), tab.document().version(), tab.document().text(), unsaved(tab), done);
    }

    SymbolIndex symbolIndex() {
        return project.index();
    }

    /**
     * The tests of this window.
     */
    TestTool tests() {
        return tests;
    }

    /**
     * The tab on screen when it holds a Java file of the project, else null, saying why.
     */
    private EditorTab runnableTab() {
        var tab = activeTab();
        if ((tab == null) || !tab.path().getFileName().toString().endsWith(".java")) {
            showMessage("Open a .java file to run it");
            return null;
        }
        return isRunnable(tab) ? tab : null;
    }

    /**
     * Whether a tab's file is one of the project; says that only those run when it is not.
     */
    boolean isRunnable(EditorTab tab) {
        if ((project.root() == null) || !tab.path().toAbsolutePath().startsWith(project.root().toAbsolutePath())) {
            showMessage("Only files of the open project can be run");
            return false;
        }
        return true;
    }

    private void debugSelected() {
        if (project.root() == null) {
            showMessage("Open a project folder first");
            return;
        }
        saveModifiedTabs();
        runs.debugSelected();
    }

    /**
     * Asks for the address of a JVM listening for a debugger, and attaches to it.
     */
    void attachDebugger() {
        if (project.root() == null) {
            showMessage("Open a project folder first");
            return;
        }
        var message = """
            <html>The JVM must be running with a debug port open, started with:<br>
            <code>-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005</code><br><br>
            Attach to (host:port, or a port on this machine):</html>""";
        var answer = JOptionPane.showInputDialog(
            this,
            message,
            "Attach Debugger",
            JOptionPane.QUESTION_MESSAGE,
            null,
            null,
            lastAttachAddress
        );
        if ((answer == null) || answer.toString().isBlank()) {
            return;
        }
        attachDebugger(answer.toString().strip());
    }

    /**
     * Attaches the debugger to a JVM listening at an address.
     */
    void attachDebugger(String address) {
        lastAttachAddress = address;
        runs.attach(address);
    }

    /**
     * The debugged run the debugger commands work on: the one on screen in the run panel, else the last one started
     * that still runs; null when nothing is debugged.
     */
    RunController.Run debugRun() {
        var shown = runPanel.selectedRun();
        if ((shown != null) && shown.isDebug() && shown.isRunning()) {
            return shown;
        }
        var active = runs.active().stream().filter(RunController.Run::isDebug).toList();
        return active.isEmpty() ? null : active.getLast();
    }

    private void withDebugRun(Consumer<RunController.Run> action) {
        var run = debugRun();
        if (run == null) {
            showMessage(Keymap.withKey("Nothing is debugged: Run › Debug", IdeAction.DEBUG) + " starts the debugger");
            return;
        }
        action.accept(run);
    }

    /**
     * Steps the thread chosen in the debugger.
     */
    void step(DebugSession.Step how) {
        withDebugRun(run -> {
            var view = runPanel.debugViewOf(run);
            if (view != null) {
                view.step(how);
            }
        });
    }

    /**
     * Adds a breakpoint on the caret's line, or removes the one there.
     */
    void toggleBreakpointAtCaret() {
        var tab = activeTab();
        if ((tab == null) || !tab.path().getFileName().toString().endsWith(".java")) {
            showMessage("Breakpoints go in .java files");
            return;
        }
        if (build.libraries().isOutline(tab.path())) {
            showMessage("An outline of a compiled class takes no breakpoints: its lines are not the class's");
            return;
        }
        runs.toggleBreakpoint(tab.path(), tab.editor().caret().line() + 1);
    }

    /**
     * Opens the IDE's settings.
     */
    void openSettings() {
        settingsDialog().ask();
    }

    /**
     * The settings dialog, before it is shown; tests drive it without showing it. Settings that cannot be read are
     * shown as the defaults, and said so.
     */
    SettingsDialog settingsDialog() {
        var settings = IdeSettings.DEFAULT;
        try {
            settings = IdeSettings.load();
        } catch (IOException e) {
            showMessage(e.getMessage() + ": the settings dialog starts from the defaults");
        }
        return new SettingsDialog(this, ColorSchemes.standard(), settings);
    }

    /**
     * Opens the open project's settings; says so when no project is open.
     */
    void openProjectSettings() {
        openProjectSettings(null);
    }

    /**
     * Opens the open project's settings at a page of them, or at the first for null.
     */
    void openProjectSettings(String page) {
        var dialog = projectSettingsDialog();
        if (dialog != null) {
            if (page != null) {
                dialog.showPage(page);
            }
            dialog.ask();
        }
    }

    /**
     * The project settings dialog, before it is shown, or null when no project is open; tests drive it without showing
     * it. What it applies is kept in the project's {@code .decaf4j} folder and takes effect at once: the libraries are
     * listed again, Maven resolving those it has not before, and the next run uses the JDK and language level.
     */
    ProjectSettingsDialog projectSettingsDialog() {
        var root = project.root();
        if (root == null) {
            showMessage("Open a project folder first: File › Open Folder…");
            return null;
        }
        Jdk defaultJdk = null;
        try {
            defaultJdk = Launch.jdk(RunConfiguration.of("", RunConfiguration.Kind.SOURCE_FILE, ""), Map.of());
        } catch (IOException _) {
            // No default JDK to name.
        }
        var tool = build.tool();
        return new ProjectSettingsDialog(
            this,
            root,
            project.settings(),
            Jdk.installed(Map.of()),
            defaultJdk,
            (tool == null) ? null : tool.label(),
            build.importedLibraries(),
            changed -> {
                try {
                    project.saveSettings(changed);
                } finally {
                    build.settingsChanged(changed);
                    runs.projectChanged(changed, build.customClasspath());
                    applyBackground();
                    configureJava();
                }
            }
        );
    }

    /**
     * Opens the breakpoints dialog, with the caret line's breakpoint selected when it has one.
     */
    void viewBreakpoints() {
        var tab = activeTab();
        var selected = (tab == null) ? null : runs.breakpoints().at(tab.path(), tab.editor().caret().line() + 1);
        showBreakpoints(runs.breakpoints(), selected);
    }

    /**
     * Opens the breakpoints dialog on a line's breakpoint, to edit its condition; one that is added there when the line
     * has none is kept only on OK.
     */
    void editBreakpoint(Path file, int line) {
        var breakpoints = runs.breakpoints();
        var shown = breakpoints.has(file, line) ? breakpoints : breakpoints.toggle(file, line);
        showBreakpoints(shown, shown.at(file, line));
    }

    private void showBreakpoints(Breakpoints shown, Object selected) {
        var edited = breakpointsDialog(shown, selected).ask();
        if (edited != null) {
            runs.setBreakpoints(edited);
        }
    }

    /**
     * The breakpoints dialog, before it is shown; tests drive it without showing it.
     */
    BreakpointsDialog breakpointsDialog(Breakpoints shown, Object selected) {
        return new BreakpointsDialog(this, project.root(), shown, selected);
    }

    private void runToCursor() {
        var tab = activeTab();
        if (tab == null) {
            showMessage("Open the file to run to");
            return;
        }
        withDebugRun(run -> runs.runToLine(run, tab.path(), tab.editor().caret().line() + 1));
    }

    /**
     * Saves what is edited, and puts the code of the classes changed since into a debugged program.
     */
    void reloadClasses(RunController.Run run) {
        saveModifiedTabs();
        runs.reload(run);
    }

    /**
     * Shows the debugger's expression field, holding the editor's selection or the name at the caret.
     */
    private void evaluateExpression() {
        withDebugRun(run -> {
            var view = runPanel.debugViewOf(run);
            if (view == null) {
                return;
            }
            showRunPanel();
            var tab = activeTab();
            view.evaluate((tab == null) ? null : tab.editor().selectedTextOrWord());
        });
    }

    /**
     * Stops the run in the console on screen when it is still running, else the last run started.
     */
    void stopRun() {
        var tab = activeTab();
        if ((tab != null) && databaseTool.cancelRunning(tab)) {
            return;
        }
        var shown = runPanel.selectedRun();
        if ((shown != null) && shown.isRunning()) {
            runs.stop(shown);
            return;
        }
        var active = runs.active();
        if (active.isEmpty()) {
            showMessage("Nothing is running");
            return;
        }
        runs.stop(active.getLast());
    }

    /**
     * Shows the Run Configurations dialog; with {@code addForCurrentFile}, a configuration for the file in the editor
     * is added first when there is none.
     */
    void editRunConfigurations(boolean addForCurrentFile) {
        var root = project.root();
        if (root == null) {
            showMessage("Open a project folder first");
            return;
        }
        var tab = activeTab();
        var current = ((tab != null) && tab.path().toString().endsWith(".java")) ? JavaFiles.relative(root, tab.path()) : null;
        var configurations = runs.configurations();
        if (addForCurrentFile && (tab != null) && (current != null)) {
            configurations = configurations.put(runs.configurationFor(tab.path()));
        }
        var dialog = new RunConfigurationsDialog(this, root, configurations, configurations.selected(), current, Jdk.installed(Map.of()));
        var result = dialog.ask();
        if (result == null) {
            return;
        }
        runs.update(result.configurations());
        if (result.debug()) {
            debugSelected();
        } else if (result.run()) {
            runSelected();
        }
    }

    /**
     * Saves every file with unsaved changes, as running a program should see what the editor shows.
     */
    void saveModifiedTabs() {
        for (var i = 0; i < tabs.getTabCount(); i++) {
            if ((tabs.getComponentAt(i) instanceof EditorTab tab) && tab.document().isModified()) {
                saveTab(tab);
            }
        }
    }

    /**
     * Shows the run panel, on the console on screen.
     */
    void showRunPanel() {
        showBottom(RUN_CARD);
    }

    private void toggleRunPanel() {
        if (bottomArea.isVisible() && RUN_CARD.equals(bottomCard)) {
            hideBottom();
        } else {
            showRunPanel();
        }
    }

    RunPanel runPanel() {
        return runPanel;
    }

    /**
     * Window › Terminal Tool Window, as IntelliJ IDEA's Alt+F12: shows the terminal and gives it the keyboard, starting a
     * shell when it has none; hides it when it shows and has the keyboard already.
     */
    void toggleTerminalPanel() {
        var focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        var showing = bottomArea.isVisible() && TERMINAL_CARD.equals(bottomCard);
        if (showing && (focused != null) && SwingUtilities.isDescendingFrom(focused, terminalPanel)) {
            hideBottom();
            return;
        }
        showBottom(TERMINAL_CARD);
        terminalPanel.showTerminal();
    }

    /**
     * The last terminal has closed: the tool window hides, if it is the one showing.
     */
    private void terminalsClosed() {
        if (bottomArea.isVisible() && TERMINAL_CARD.equals(bottomCard)) {
            hideBottom();
        }
    }

    /**
     * The open project windows, for agents' tools.
     */
    static List<IdeFrame> windows() {
        return List.copyOf(WINDOWS);
    }

    RunController runController() {
        return runs;
    }

    /**
     * The files open in tabs, in order.
     */
    List<EditorTab> openTabs() {
        return editorTabs();
    }

    /**
     * Settings › Terminal › Type It in a Terminal: opens a terminal with the command that tells Claude Code about
     * decaf4j's tools typed at its prompt, for the user to run.
     */
    void typeAgentSetup() {
        var root = project.root();
        var view = terminalPanel.newShell("Set up agents", (root == null) ? Path.of(System.getProperty("user.home")) : root);
        if (view != null) {
            showTerminal(view);
            view.typeWhenReady(AgentTools.setupCommand());
        }
    }

    /**
     * Opens a file in a tab without choosing the tab, or finds its tab; null when it cannot be read.
     */
    EditorTab openInBackground(Path file) {
        return openFile(file, false);
    }

    /**
     * Has javac analyse a tab's file, as when it changes, so its problems are known.
     */
    void analyzeTab(EditorTab tab) {
        analyze(tab);
    }

    TerminalPanel terminalPanel() {
        return terminalPanel;
    }

    /**
     * Shows a terminal's tab, with the keyboard: in the Terminal tool window, or among the editor's tabs when it is there.
     */
    void showTerminal(TerminalView view) {
        if (!terminalPanel.isInEditor(view)) {
            showBottom(TERMINAL_CARD);
        }
        terminalPanel.select(view);
    }

    /**
     * Window › Activity Monitor, and the status bar's CPU: shows where decaf4j's CPU goes, or hides it when it shows.
     */
    void toggleActivityMonitor() {
        if (bottomArea.isVisible() && ACTIVITY_CARD.equals(bottomCard)) {
            hideBottom();
            return;
        }
        activityPanel.show(ActivityMonitor.latest());
        showBottom(ACTIVITY_CARD);
        activityPanel.table().requestFocusInWindow();
    }

    /**
     * The Activity Monitor, for tests.
     */
    ActivityMonitorPanel activityPanel() {
        return activityPanel;
    }

    /**
     * The status bar's CPU, for tests.
     */
    JLabel cpuLink() {
        return cpuLink;
    }

    private void showCpu(ActivityMonitor.Snapshot snapshot) {
        cpuLink.setText("CPU " + ActivityMonitorPanel.percent(snapshot.percent()));
        activityPanel.show(snapshot);
    }

    /**
     * Starts or stops the background work the project's and the IDE's settings turn on or off, as they say now.
     */
    void applyBackground() {
        var settings = project.settings();
        java.useSignatures(settings.runs(Work.JAVA_SIGNATURES, ideSettings));
        history.configure(ideSettings.historyDays(), settings.runs(Work.LOCAL_HISTORY, ideSettings));
        git.watchRepository(settings.runs(Work.GIT_STATUS, ideSettings));
        worktreesPanel.countAutomatically(settings.runs(Work.WORKTREE_COUNTS, ideSettings));
        build.importAutomatically(settings.runs(Work.BUILD_IMPORT, ideSettings));
        var analysing = settings.runs(Work.JAVA_ANALYSIS, ideSettings);
        var marking = settings.runs(Work.IMPLEMENTATION_MARKERS, ideSettings);
        var changed = (analysing != analysisOn) || (marking != markersOn);
        analysisOn = analysing;
        markersOn = marking;
        if (changed) {
            for (var tab : editorTabs()) {
                if (!analysisOn) {
                    tab.clearAnalysis();
                } else if (!markersOn) {
                    tab.setInheritors(null);
                }
            }
            analyze(activeTab());
            updateInfo();
        }
        activityPanel.switchesChanged();
    }

    /**
     * After the IDE's settings changed, has every window read them again and start or stop its background work.
     */
    static void backgroundChanged() {
        for (var window : WINDOWS) {
            window.ideSettings = readIdeSettings();
            window.applyBackground();
        }
    }

    private static IdeSettings readIdeSettings() {
        try {
            return IdeSettings.load();
        } catch (IOException | RuntimeException _) {
            return IdeSettings.DEFAULT;
        }
    }

    /**
     * What the Activity Monitor asks of the window: its project, and turning background work on or off.
     */
    private final class ActivityHost implements ActivityMonitorPanel.Host {

        @Override
        public String project() {
            var root = project.root();
            return (root == null) ? "" : String.valueOf(root.getFileName());
        }

        @Override
        public boolean runs(Work work) {
            return project.settings().runs(work, ideSettings);
        }

        @Override
        public Boolean projectChoice(Work work) {
            return project.settings().work().get(work);
        }

        @Override
        public void choose(Work work, Boolean on) {
            try {
                project.saveSettings(project.settings().withWork(work, on));
            } catch (IOException e) {
                showMessage("Cannot keep the project's settings: " + e.getMessage());
            }
            applyBackground();
        }

        @Override
        public void chooseEverywhere(Work work, boolean on) {
            try {
                readIdeSettings().withWork(work, on).save();
            } catch (IOException e) {
                showMessage("Cannot keep the settings: " + e.getMessage());
            }
            backgroundChanged();
        }

        @Override
        public void openSettings() {
            openProjectSettings(ProjectSettingsDialog.BACKGROUND_PAGE);
        }
    }

    /**
     * Window › Worktrees Tool Window: shows the repository's worktrees, or hides them when they show.
     */
    void toggleWorktreesPanel() {
        if (bottomArea.isVisible() && WORKTREES_CARD.equals(bottomCard)) {
            hideBottom();
            return;
        }
        showWorktrees();
    }

    /**
     * Git › Show Worktrees: shows the repository's worktrees, read again.
     */
    void showWorktrees() {
        // A panel that comes into view reads them itself.
        var showing = worktreesPanel.isShowing();
        showBottom(WORKTREES_CARD);
        if (showing) {
            worktreesPanel.refresh();
        }
        worktreesPanel.requestFocusInWindow();
    }

    /**
     * Git › New Worktree, and New Worktree in the Log and Branches: shows the worktrees and asks for a new one, named
     * {@code name} (a branch) and starting from {@code start} when they are given.
     */
    void newWorktree(String name, String start) {
        showBottom(WORKTREES_CARD);
        worktreesPanel.newWorktree(name, start);
    }

    WorktreesPanel worktreesPanel() {
        return worktreesPanel;
    }

    /**
     * Every terminal of every window.
     */
    static List<TerminalView> terminalsEverywhere() {
        var all = new ArrayList<TerminalView>();
        for (var window : WINDOWS) {
            all.addAll(window.terminalPanel.views());
        }
        return all;
    }

    /**
     * Shows a terminal in the window it is in, bringing that window forward.
     */
    static void reveal(TerminalView view) {
        for (var window : WINDOWS) {
            if (window.terminalPanel.contains(view)) {
                window.toFront();
                window.showTerminal(view);
                return;
            }
        }
    }

    /**
     * Closes, in every window, the terminals started in {@code folder} or under it, ending their programs.
     */
    static void closeTerminalsUnder(Path folder) {
        var under = folder.toAbsolutePath().normalize();
        for (var window : WINDOWS) {
            for (var view : window.terminalPanel.views()) {
                if (view.folder().toAbsolutePath().normalize().startsWith(under)) {
                    window.terminalPanel.close(view);
                }
            }
        }
    }

    /**
     * Window › Go to Terminal That Needs You: shows the first terminal that waits for the user, or finished, where they
     * could not see it; again, the next.
     */
    void goToWaiting() {
        var waiting = terminalPanel.waiting();
        if (waiting.isEmpty()) {
            showMessage("No terminal needs you");
            return;
        }
        showTerminal(waiting.getFirst());
    }

    /**
     * Says in the status bar which terminals wait for the user; when one more does and the window is in the
     * background, asks the desktop to draw the user's attention to it.
     */
    private void showWaiting(List<TerminalView> waiting, boolean more) {
        if (waiting.isEmpty()) {
            waitingNotice.setVisible(false);
            return;
        }
        var first = waiting.getFirst();
        if (waiting.size() == 1) {
            waitingNotice.setText(terminalPanel.nameOf(first) + ": " + TerminalPanel.describe(first, first.state()));
        } else {
            waitingNotice.setText(waiting.size() + " terminals need you");
        }
        waitingNotice.setIcon(TerminalPanel.iconOf(first.state(), null));
        waitingNotice.setToolTipText(Keymap.withKey("Go to it", IdeAction.AGENT_NEEDING_YOU));
        waitingNotice.setVisible(true);
        if (more && !isActive() && Taskbar.isTaskbarSupported()) {
            var taskbar = Taskbar.getTaskbar();
            if (taskbar.isSupported(Taskbar.Feature.USER_ATTENTION_WINDOW)) {
                taskbar.requestWindowUserAttention(this);
            }
        }
    }

    /**
     * The status bar's notice of terminals waiting for the user, for tests.
     */
    JLabel waitingNotice() {
        return waitingNotice;
    }

    /**
     * The configurations the menu bar offers to run, and the one chosen, for tests.
     */
    JComboBox<String> runChoice() {
        return runChoice;
    }

    private JMenu buildMenu() {
        var menu = new JMenu("Build");
        menu.add(item(IdeAction.IMPORT_BUILD, this::chooseBuildToImport));
        var reload = menu.add(item(IdeAction.RELOAD_BUILD, build::reload));
        menu.addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent event) {
                reload.setEnabled(build.tool() != null);
            }

            @Override
            public void menuDeselected(MenuEvent event) {
                // Nothing to do.
            }

            @Override
            public void menuCanceled(MenuEvent event) {
                // Nothing to do.
            }
        });
        return menu;
    }

    /**
     * Asks for a build file (pom.xml, build.gradle, settings.gradle, build.sbt...) or a folder with one, then imports it.
     */
    private void chooseBuildToImport() {
        var chooser = new JFileChooser(startFolder());
        chooser.setDialogTitle("Import Maven, Gradle or sbt Project");
        chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.setFileFilter(new FileFilter() {
            @Override
            public boolean accept(File file) {
                return file.isDirectory() || BuildTool.isProjectFile(file.toPath());
            }

            @Override
            public String getDescription() {
                return "Maven, Gradle or sbt build (pom.xml, build.gradle, settings.gradle, build.sbt) or its folder";
            }
        });
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            importProject(chooser.getSelectedFile().toPath());
        }
    }

    private JMenu gitMenu() {
        var menu = new JMenu("Git");
        menu.add(item(IdeAction.COMMIT, () -> showGitPanel(GitPanel.CHANGES)));
        menu.add(item(IdeAction.PUSH, () -> gitActions.push(false)));
        menu.add(item(IdeAction.FORCE_PUSH, () -> gitActions.push(true)));
        menu.add(item(IdeAction.PULL_MERGE, () -> gitActions.pull(false)));
        menu.add(item(IdeAction.PULL_REBASE, () -> gitActions.pull(true)));
        menu.add(item(IdeAction.FETCH, gitActions::fetch));
        menu.addSeparator();
        menu.add(item(IdeAction.BRANCHES, () -> showBranchPopup(branch, 0, 0)));
        menu.add(item(IdeAction.NEW_BRANCH, () -> gitActions.newBranch(null)));
        menu.add(item(IdeAction.STASH, gitActions::stash));
        menu.addSeparator();
        var conflicts = item(IdeAction.RESOLVE_CONFLICTS, gitActions::showConflicts);
        var continueItem = item(IdeAction.CONTINUE, gitActions::continueOperation);
        var skip = item(IdeAction.SKIP_COMMIT, gitActions::skipStep);
        var abort = item(IdeAction.ABORT, gitActions::abortOperation);
        menu.add(conflicts);
        menu.add(continueItem);
        menu.add(skip);
        menu.add(abort);
        menu.addSeparator();
        menu.add(item(IdeAction.NEW_WORKTREE, () -> newWorktree(null, null)));
        menu.add(item(IdeAction.SHOW_WORKTREES, this::showWorktrees));
        menu.add(item(IdeAction.SHOW_PULL_REQUESTS, () -> showGitPanel(GitPanel.PULL_REQUESTS)));
        menu.add(item(IdeAction.CREATE_PULL_REQUEST, () -> gitActions.createPullRequest(() -> { })));
        menu.addSeparator();
        menu.add(item(IdeAction.FILE_HISTORY, () -> withTab(gitActions::history)));
        var blame = item(IdeAction.BLAME, () -> withTab(this::toggleBlame));
        menu.add(blame);
        menu.add(item(IdeAction.SHOW_LOG, () -> showGitPanel(GitPanel.LOG)));
        menu.add(item(IdeAction.GIT_PANEL, this::toggleGitPanel));
        menu.addMenuListener(new MenuListener() {
            @Override
            public void menuSelected(MenuEvent event) {
                var tab = activeTab();
                var annotated = (tab != null) && tab.gutter().hasBlame();
                blame.setText(annotated ? "Close Annotations" : "Annotate with Git Blame");
                var status = git.status();
                var operation = (status == null) ? Operation.NONE : status.operation();
                conflicts.setEnabled((status != null) && ((operation != Operation.NONE) || !status.conflicts().isEmpty()));
                continueItem.setEnabled(operation != Operation.NONE);
                continueItem.setText((operation == Operation.NONE) ? "Continue" : "Continue " + operation.title());
                skip.setEnabled(operation.canSkip());
                abort.setEnabled(operation != Operation.NONE);
                abort.setText((operation == Operation.NONE) ? "Abort" : "Abort " + operation.title());
            }

            @Override
            public void menuDeselected(MenuEvent event) {
                // Nothing to do.
            }

            @Override
            public void menuCanceled(MenuEvent event) {
                // Nothing to do.
            }
        });
        return menu;
    }

    /**
     * Reformat Code: lays out the selected lines of a Java file, or all of it when nothing is selected, as the code
     * style in the settings says. The work is done in the background; one undo takes it back.
     */
    void reformatCode(EditorTab tab) {
        var name = tab.path().getFileName().toString();
        if (!JavaSetup.isJava(tab.path())) {
            showMessage("Reformat Code lays out Java files only");
            return;
        }
        if (!tab.editor().isEditable()) {
            showMessage(name + " is read-only");
            return;
        }
        var editor = tab.editor();
        var text = String.join("\n", tab.document().lines());
        var version = tab.document().version();
        var selected = editor.hasSelection();
        var from = selected ? offset(text, editor.selectionStart()) : 0;
        var end = editor.selectionEnd();
        if (selected && (end.column() == 0) && (end.line() > editor.selectionStart().line())) {
            // A selection that ends at the start of a line leaves that line out.
            end = new Pos(end.line() - 1, tab.document().line(end.line() - 1).length());
        }
        var to = selected ? offset(text, end) : text.length();
        var style = CodeStyles.java();
        Thread.ofVirtual().name("reformat-code").start(() -> {
            try {
                var result = JavaFormatter.format(text, style, from, to);
                var what = selected ? "the selected lines of " + name : name;
                var done = result.changes().isEmpty() ? "Nothing to reformat: " + what + " is laid out already" : "Reformatted " + what;
                var message = (result.note() == null) ? done : done + "; " + result.note();
                SwingUtilities.invokeLater(() -> applyChanges(tab, version, text, result.changes(), message));
            } catch (JavaFormatter.FormatException e) {
                SwingUtilities.invokeLater(() -> showMessage(e.getMessage()));
            } catch (RuntimeException e) {
                SwingUtilities.invokeLater(() -> showMessage("Reformat Code left " + name + " as it was: " + e.getMessage()));
            }
        });
    }

    /**
     * Optimize Imports: drops a Java file's unused imports and lays the rest out as the import style in the settings
     * says. javac works out what each name refers to, in the background; where it cannot, the imports are kept by the
     * names the code has.
     */
    void optimizeImports(EditorTab tab) {
        var name = tab.path().getFileName().toString();
        if (!JavaSetup.isJava(tab.path())) {
            showMessage("Optimize Imports works on Java files only");
            return;
        }
        if (!tab.editor().isEditable()) {
            showMessage(name + " is read-only");
            return;
        }
        var text = String.join("\n", tab.document().lines());
        var version = tab.document().version();
        var style = CodeStyles.imports();
        Consumer<ImportNeeds> optimize = needs -> {
            var result = ImportOptimizer.optimize(text, style, needs);
            var note = (needs == null) ? result.note() + " (by the names in the code, as javac could not resolve them)" : result.note();
            SwingUtilities.invokeLater(() -> applyChanges(tab, version, text, result.changes(), note));
        };
        if (!analysable(tab)) {
            Thread.ofVirtual().name("optimize-imports").start(() -> optimize.accept(null));
            return;
        }
        showMessage("Resolving the names in " + name + "…");
        java.importNeeds(tab.path(), version, text, unsaved(tab), needed -> optimize.accept(needed.needs()));
    }

    /**
     * Makes changes worked out in the background, given as offsets into {@code text}, the tab's text at
     * {@code version}; unless the tab has gone, or its text has changed since, which is said instead.
     */
    private void applyChanges(EditorTab tab, int version, String text, List<JavaFormatter.Change> changes, String message) {
        if (tabs.indexOfComponent(tab) < 0) {
            return;
        }
        if (tab.document().version() != version) {
            showMessage(tab.path().getFileName() + " changed meanwhile, so it was left as it is: try again");
            return;
        }
        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (var i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                starts.add(i + 1);
            }
        }
        var made = new ArrayList<Document.Change>();
        for (var change : changes) {
            made.add(new Document.Change(pos(starts, change.start()), pos(starts, change.end()), change.text()));
        }
        if (!made.isEmpty() && !tab.editor().applyChanges(made)) {
            showMessage(tab.path().getFileName() + " is read-only");
            return;
        }
        showMessage(message);
    }

    /**
     * The offset of {@code pos} in a text whose lines are joined by line feeds.
     */
    private static int offset(String text, Pos pos) {
        var at = 0;
        for (var line = 0; line < pos.line(); line++) {
            var next = text.indexOf('\n', at);
            if (next < 0) {
                return text.length();
            }
            at = next + 1;
        }
        return Math.min(text.length(), at + pos.column());
    }

    /**
     * The position of an offset, given where each line starts.
     */
    private static Pos pos(List<Integer> starts, int offset) {
        var line = Collections.binarySearch(starts, offset);
        if (line < 0) {
            line = -line - 2;
        }
        return new Pos(line, offset - starts.get(line));
    }

    /**
     * Shows the active HTML or Markdown file as a page, or its source again, as its tab's Editor and Preview buttons do.
     */
    void showPreview(boolean show) {
        withTab(tab -> {
            if (tab.hasPreview()) {
                tab.choose(show);
            } else {
                showMessage(tab.path().getFileName() + " is not an HTML or Markdown file: it has no preview");
            }
        });
    }

    /**
     * Keeps the user's choice of page or source, which HTML and Markdown files take from now on, in the IDE settings.
     */
    private void previewChosen(boolean preview) {
        if (preview == EditorTab.previewPreferred()) {
            return;
        }
        EditorTab.preferPreview(preview);
        try {
            IdeSettings.load().withPreview(preview).save();
        } catch (IOException e) {
            showMessage(e.getMessage() + ": the choice of " + (preview ? "preview" : "editor") + " is not kept");
        }
    }

    private void withTab(Consumer<EditorTab> action) {
        var tab = activeTab();
        if (tab == null) {
            showMessage("Open a file first");
            return;
        }
        action.accept(tab);
    }

    /**
     * Shows the git panel on one of its tabs.
     */
    void showGitPanel(int tab) {
        if (git.repository() == null) {
            noRepository();
            return;
        }
        showBottom(GIT_CARD);
        gitPanel.select(tab);
    }

    private void toggleGitPanel() {
        if (bottomArea.isVisible() && GIT_CARD.equals(bottomCard)) {
            hideBottom();
        } else {
            showGitPanel(GitPanel.CHANGES);
        }
    }

    /**
     * Shows the git, run or search panel below the editor; one shows at a time.
     */
    private void showBottom(String card) {
        if (!bottomArea.isVisible()) {
            bottomArea.setVisible(true);
            verticalSplit.setDividerSize(6);
            verticalSplit.setDividerLocation(Math.max(200, verticalSplit.getHeight() - GIT_PANEL_HEIGHT));
        }
        bottomCards.show(bottom, card);
        bottomCard = card;
    }

    private void hideBottom() {
        bottomArea.setVisible(false);
        verticalSplit.setDividerSize(0);
        focusEditor();
    }

    /**
     * The strip at the right of the panel below the editor, with the button that hides it, as IntelliJ IDEA's tool
     * windows have; the same for the git, run, search, data flow and database results panels.
     */
    private JComponent hideStrip() {
        hideBottomButton.setFocusable(false);
        hideBottomButton.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        Keymap.tooltip(hideBottomButton, IdeAction.HIDE_TOOL_WINDOW, "Hide", "");
        hideBottomButton.addActionListener(_ -> hideBottom());
        var strip = new JPanel(new BorderLayout());
        strip.add(hideBottomButton, BorderLayout.NORTH);
        return strip;
    }

    /**
     * The project tree's header: its name, and the button that hides it, as the other panels have.
     */
    private JComponent treeHeader() {
        var title = new JLabel("Project");
        title.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        hideTreeButton.setFocusable(false);
        hideTreeButton.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
        Keymap.tooltip(hideTreeButton, IdeAction.HIDE_TOOL_WINDOW, "Hide", "");
        hideTreeButton.addActionListener(_ -> hideProjectPanel());
        var header = new JPanel(new BorderLayout());
        header.add(title, BorderLayout.WEST);
        header.add(hideTreeButton, BorderLayout.EAST);
        return header;
    }

    /**
     * Window › Project Tool Window: shows the project tree, or hides it when it shows.
     */
    private void toggleProjectPanel() {
        if (treeArea.isVisible()) {
            hideProjectPanel();
        } else {
            treeArea.setVisible(true);
            treeSplit.setDividerSize(treeDividerSize);
            treeSplit.setDividerLocation(treeWidth);
            tree.requestFocusInWindow();
        }
    }

    private void hideProjectPanel() {
        if (treeArea.isVisible()) {
            treeWidth = Math.max(100, treeSplit.getDividerLocation());
        }
        treeArea.setVisible(false);
        treeSplit.setDividerSize(0);
        focusEditor();
    }

    private void focusEditor() {
        var tab = activeTab();
        if (tab != null) {
            tab.editor().requestFocusInWindow();
        }
    }

    /**
     * Window › Hide Active Tool Window: hides the panel the keyboard is in; with the keyboard elsewhere, the panel
     * below the editor, else the database panel, else the project tree, whichever shows first.
     */
    void hideToolWindow() {
        var focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        var databasePanel = databaseTool.panel();
        if (within(focused, databasePanel)) {
            hideDatabasePanel();
            focusEditor();
        } else if (within(focused, treeArea)) {
            hideProjectPanel();
        } else if (bottomArea.isVisible()) {
            hideBottom();
        } else if (databasePanel.isVisible()) {
            hideDatabasePanel();
            focusEditor();
        } else if (treeArea.isVisible()) {
            hideProjectPanel();
        }
    }

    private static boolean within(Component focused, JComponent panel) {
        return (focused != null) && panel.isVisible() && SwingUtilities.isDescendingFrom(focused, panel);
    }

    /**
     * The button that hides the project tree, for tests.
     */
    JButton hideTreeButton() {
        return hideTreeButton;
    }

    /**
     * Whether the project tree shows, for tests.
     */
    boolean treeShowing() {
        return treeArea.isVisible();
    }

    /**
     * The button that hides the panel below the editor, for tests.
     */
    JButton hideBottomButton() {
        return hideBottomButton;
    }

    /**
     * Whether the panel below the editor shows, for tests.
     */
    boolean bottomShowing() {
        return bottomArea.isVisible();
    }

    /**
     * Lists the branches in a menu, each with what can be done to it; the current one is marked.
     */
    private void showBranchPopup(Component invoker, int x, int y) {
        if (git.repository() == null) {
            noRepository();
            return;
        }
        git.read(Repository::branches, branches -> {
            var menu = new JPopupMenu();
            menu.add(item("New Branch…", null, () -> gitActions.newBranch(null)));
            menu.add(item("Fetch", null, gitActions::fetch));
            menu.add(item("Git Panel: Branches", null, () -> showGitPanel(GitPanel.BRANCHES)));
            menu.addSeparator();
            addBranches(menu, "Local branches", branches.stream().filter(b -> !b.isRemote()).toList());
            var remote = branches.stream().filter(Branch::isRemote).toList();
            if (!remote.isEmpty()) {
                menu.addSeparator();
                var remoteMenu = new JMenu("Remote branches");
                for (var each : remote) {
                    remoteMenu.add(branchMenu(each));
                }
                menu.add(remoteMenu);
            }
            var height = menu.getPreferredSize().height;
            menu.show(invoker, x, (invoker == branch) ? y - height : y);
        });
    }

    private void addBranches(JPopupMenu menu, String title, List<Branch> branches) {
        var heading = new JMenuItem(title);
        heading.setEnabled(false);
        menu.add(heading);
        for (var each : branches) {
            menu.add(branchMenu(each));
        }
    }

    private JMenu branchMenu(Branch each) {
        var label = (each.current() ? "✓ " : "") + each.name() + (each.tracking().isEmpty() ? "" : "   " + each.tracking());
        var menu = new JMenu(label);
        if (!each.current()) {
            menu.add(item("Checkout", null, () -> gitActions.checkout(each)));
        }
        menu.add(item("New Branch from " + each.name() + "…", null, () -> gitActions.newBranch(each.name())));
        if (!each.current()) {
            menu.add(item("Compare with Current", null, () -> gitActions.compareWithCurrent(each)));
            menu.add(item("Merge into Current…", null, () -> gitActions.merge(each)));
            menu.add(item("Rebase Current onto " + each.name() + "…", null, () -> gitActions.rebaseOnto(each)));
        } else {
            menu.add(item("Push…", null, () -> gitActions.push(false)));
            menu.add(item("Pull", null, () -> gitActions.pull(false)));
        }
        if (!each.isRemote()) {
            menu.add(BranchesView.updateItem(each, () -> gitActions.update(List.of(each))));
        }
        if (!each.isRemote()) {
            menu.add(item("Rename…", null, () -> gitActions.renameBranch(each)));
        }
        if (!each.current()) {
            menu.add(item("Delete…", null, () -> gitActions.deleteBranch(each)));
        }
        return menu;
    }

    private void updateBranch(Status status) {
        if (status == null) {
            branch.setVisible(false);
            return;
        }
        var text = new StringBuilder(status.headName());
        if (status.ahead() > 0) {
            text.append("  ↑").append(status.ahead());
        }
        if (status.behind() > 0) {
            text.append("  ↓").append(status.behind());
        }
        if (status.operation() != Operation.NONE) {
            text.append("  |  ").append(status.operation().label());
        }
        var conflicts = status.conflicts().size();
        if (conflicts > 0) {
            text.append("  ").append(GitActions.count(conflicts, "conflict"));
        }
        branch.setText(text.toString());
        var upstream = (status.upstream() == null) ? "no upstream" : "tracking " + status.upstream();
        branch.setToolTipText("Branch " + status.headName() + ", " + upstream + ". Click for branches.");
        branch.setVisible(true);
    }

    private void updateTitle() {
        var root = project.root();
        if (root == null) {
            setTitle(NAME);
            return;
        }
        var status = git.status();
        var head = "";
        if (status != null) {
            var operation = (status.operation() == Operation.NONE) ? "" : "|" + status.operation().label();
            head = " [" + status.headName() + operation + "]";
        }
        setTitle(root.getFileName() + head + " — " + NAME);
    }

    /**
     * Checks the open files on disk in the background, and takes what changed: see {@link #diskChanged}.
     */
    void checkDisk() {
        var open = new ArrayList<DiskController.Opened>();
        for (var tab : editorTabs()) {
            if (tab.diskState() != null) {
                open.add(new DiskController.Opened(tab.path(), tab.diskState()));
            }
        }
        disks.check(open, this::diskChanged);
    }

    /**
     * Stops the regular check of open files, so a test can tell the project's watch reloads them alone.
     */
    void stopDiskTimer() {
        diskTimer.stop();
    }

    /**
     * Checks the open files on disk now, on the event dispatch thread, for tests.
     */
    void checkDiskNow() {
        var open = new ArrayList<DiskController.Opened>();
        for (var tab : editorTabs()) {
            if (tab.diskState() != null) {
                open.add(new DiskController.Opened(tab.path(), tab.diskState()));
            }
        }
        diskChanged(DiskController.check(open));
    }

    /**
     * Takes files that changed on disk: a tab without unsaved changes shows the file's new text straight away; a tab with
     * them, or whose file is no longer text or was deleted, says so in a bar above its editor and lets the user choose.
     * Results for a tab saved or reloaded since the check started are left for the next check.
     */
    private void diskChanged(List<DiskController.Result> results) {
        var reloaded = new ArrayList<String>();
        for (var result : results) {
            for (var tab : editorTabs()) {
                if (!tab.path().equals(result.file()) || !Objects.equals(tab.diskState(), result.known())) {
                    continue;
                }
                var name = tab.path().getFileName().toString();
                switch (result.change()) {
                    case DiskState.Unchanged(var now) -> {
                        tab.setDiskState(now);
                        tab.diskBar().clear();
                    }
                    case DiskState.Changed(var now, var text, _) when (text != null) && !tab.document().isModified() -> {
                        reload(tab, now, text);
                        reloaded.add(name);
                    }
                    case DiskState.Changed changed -> tab.diskBar().show(name, changed);
                    case DiskState.Deleted deleted -> tab.diskBar().show(name, deleted);
                }
            }
        }
        if (reloaded.size() == 1) {
            showMessage("Reloaded " + reloaded.getFirst() + ": it changed on disk");
        } else if (reloaded.size() > 1) {
            showMessage("Reloaded " + reloaded.size() + " files that changed on disk");
        }
    }

    /**
     * Takes files that something outside the editor created, changed or deleted in the project: the tree lists the
     * folders again when entries came or went, files not open are indexed again (open ones are when their tabs take the
     * change), the git status is read again, and open files are checked straight away rather than at the next regular
     * check. When the system dropped events, everything is looked at again.
     */
    private void projectChanged(ProjectWatcher.Report report) {
        if (report instanceof ProjectWatcher.Changes(var paths, _, var lost)) {
            history.changedOnDisk(paths, lost);
        }
        switch (report) {
            case ProjectWatcher.Failed(var problem) -> {
                showMessage("Not watching the project for changes (" + problem + "): open files are still checked every 2 seconds");
            }
            case ProjectWatcher.Changes(_, _, var lost) when lost -> {
                tree.refresh();
                project.reindexAll();
                git.refresh();
                checkDisk();
                configureJava();
            }
            case ProjectWatcher.Changes(var paths, var listed, _) -> {
                if (listed) {
                    tree.refresh();
                }
                var open = new HashSet<Path>();
                for (var tab : editorTabs()) {
                    open.add(tab.path());
                }
                project.reindexFiles(paths.stream().filter(path -> !open.contains(path)).toList());
                git.refresh();
                checkDisk();
                javaFilesChanged(paths, listed);
            }
        }
    }

    /**
     * After Java files changed on disk, the file in the editor is analysed again, as it may use them, and the project's
     * signatures are brought up to date; when folders or files came or went, the source roots are looked for again
     * first.
     */
    private void javaFilesChanged(Set<Path> paths, boolean listed) {
        if (paths.stream().noneMatch(JavaSetup::isJava)) {
            return;
        }
        if (listed) {
            configureJava();
        } else {
            java.sourcesChanged();
            analyze(activeTab());
        }
    }

    /**
     * Replaces a tab's text with its file's, as one change that undo takes back, keeping the caret on its line.
     */
    private void reload(EditorTab tab, DiskState state, Document.Text text) {
        var caret = tab.editor().caret();
        var change = tab.document().reload(text);
        tab.setDiskState(state);
        tab.diskBar().clear();
        if (change != null) {
            var moved = moved(caret, change);
            if (!moved.equals(caret)) {
                tab.editor().moveCaretTo(moved);
            }
        }
        project.reindex(tab);
        refreshTitle(tab);
        updateInfo();
        if (tab.gutter().hasBlame()) {
            annotate(tab, false);
        }
    }

    /**
     * Where a caret goes when lines are replaced: lines before stay, lines after move with the change, and a caret in the
     * lines replaced stays on its line as far as the new lines go.
     */
    static Pos moved(Pos caret, Document.Reloaded change) {
        var line = caret.line();
        if (line < change.firstLine()) {
            return caret;
        }
        if (line >= (change.firstLine() + change.removedLines())) {
            return new Pos(line + change.insertedLines() - change.removedLines(), caret.column());
        }
        return new Pos(change.firstLine() + Math.min(line - change.firstLine(), change.insertedLines() - 1), caret.column());
    }

    /**
     * Replaces a tab's text with its file's as it is on disk now, unsaved changes and all; undo takes it back.
     */
    private void reloadFromDisk(EditorTab tab) {
        giveUpEdits(tab.path());
        readAgain(tab);
    }

    private void readAgain(EditorTab tab) {
        try {
            var contents = DiskState.read(tab.path());
            reload(tab, contents.state(), contents.text());
            showMessage("Reloaded " + tab.path().getFileName() + " from disk");
        } catch (IOException e) {
            showMessage("Cannot reload " + tab.path().getFileName() + ": " + e.getMessage());
        }
    }

    /**
     * Tells whether a tab may be saved over its file: yes, unless the file changed on disk since the tab last read or
     * saved it and the user, asked, does not want to write over that change. A deleted file is written again.
     */
    private boolean mayOverwrite(EditorTab tab) {
        if (tab.diskState() == null) {
            return true;
        }
        if (!(DiskState.check(tab.path(), tab.diskState()) instanceof DiskState.Changed changed)) {
            return true;
        }
        var name = tab.path().getFileName().toString();
        tab.diskBar().show(name, changed);
        var choice = questions.ask(
            "Save",
            name + " changed on disk since it was opened or saved here. Saving writes over that change.",
            List.of("Overwrite", "Compare", "Cancel")
        );
        if (choice == 1) {
            compareWithDisk(tab);
        }
        return choice == 0;
    }

    private int askInDialog(String title, String message, List<String> options) {
        var choice = JOptionPane.showOptionDialog(
            this,
            message,
            title,
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            options.toArray(),
            options.getLast()
        );
        return (choice == JOptionPane.CLOSED_OPTION) ? -1 : choice;
    }

    /**
     * Answers questions in place of the user, for tests.
     */
    void answerQuestionsWith(Questions answers) {
        questions = answers;
    }

    /**
     * The user's answer to whether decaf4j should end: whether to, and whether to ask again next time.
     */
    value record ExitAnswer(boolean exit, boolean askAgain) {
    }

    /**
     * Asks whether decaf4j should end, as IntelliJ IDEA's Confirm Exit does.
     */
    @FunctionalInterface
    interface ExitQuestion {
        ExitAnswer ask(String message);
    }

    /**
     * Asks whether decaf4j should end; tests answer in its place.
     */
    private ExitQuestion exitQuestion = this::askExitInDialog;

    /**
     * Answers whether decaf4j should end in place of the user, for tests.
     */
    void answerExitWith(ExitQuestion answer) {
        exitQuestion = answer;
    }

    /**
     * Before decaf4j ends (File › Exit, or its last window closing), asks whether it should, unless the user said not to
     * ask (in the question, or in Settings › System); saying not to ask again is kept. True to go on and end.
     */
    boolean confirmExit() {
        IdeSettings settings;
        try {
            settings = IdeSettings.load();
        } catch (IOException | RuntimeException _) {
            settings = IdeSettings.DEFAULT;
        }
        if (!settings.confirmExit()) {
            return true;
        }
        var message = "Are you sure you want to exit decaf4j?";
        var running = runningTerminals();
        if (running > 0) {
            message += "\n" + GitActions.count(running, "terminal") + " still running will end.";
        }
        var answer = exitQuestion.ask(message);
        if (answer.exit() && !answer.askAgain()) {
            try {
                settings.withConfirmExit(false).save();
            } catch (IOException e) {
                showMessage("Cannot keep the settings: " + e.getMessage());
            }
        }
        return answer.exit();
    }

    /**
     * How many terminals, in every window, still have their program running.
     */
    private static int runningTerminals() {
        var running = 0;
        for (var window : WINDOWS) {
            for (var view : window.terminalPanel.views()) {
                if (!view.session().isEnded()) {
                    running++;
                }
            }
        }
        return running;
    }

    private ExitAnswer askExitInDialog(String message) {
        var dontAsk = new JCheckBox("Don't ask again");
        var options = new Object[] {"Exit", "Cancel"};
        var choice = JOptionPane.showOptionDialog(
            this,
            new Object[] {message, dontAsk},
            "Confirm Exit",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            options,
            options[0]
        );
        return new ExitAnswer(choice == 0, !dontAsk.isSelected());
    }

    List<EditorTab> editorTabs() {
        var open = new ArrayList<EditorTab>();
        for (var i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof EditorTab tab) {
                open.add(tab);
            }
        }
        return open;
    }

    /**
     * Explains, in a dialog, why a git command cannot run: no folder is open, the folder is not in a repository, or
     * git itself could not run.
     */
    void noRepository() {
        String text;
        var root = project.root();
        if (root == null) {
            text = "No folder is open.\n\nOpen a folder inside a git repository first: File > Open Folder… (Ctrl+Shift+O).";
        } else if (git.problem() != null) {
            text = "Git cannot be used for " + root + ":\n\n" + git.problem();
        } else {
            text = root + " is not inside a git repository.\n\nOpen a folder that is, or run 'git init' in this one.";
        }
        JOptionPane.showMessageDialog(this, text, "Git", JOptionPane.INFORMATION_MESSAGE);
    }

    private void showGitError(String title, String text) {
        showText(title + " failed", text);
    }

    /**
     * Shows a tool's error message, which may be long, in a scrollable dialog.
     */
    private void showText(String title, String text) {
        var area = new JTextArea(text, Math.min(20, Math.max(3, text.split("\n").length + 1)), 70);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        Theme.followEditorFont(area);
        JOptionPane.showMessageDialog(this, new JScrollPane(area), title, JOptionPane.ERROR_MESSAGE);
    }

    /**
     * Passes what the build controller reports to the window.
     */
    private final class BuildView implements BuildController.View {

        @Override
        public void librariesChanged(BuildTool tool, LibraryIndex libraries, BuildController.State state) {
            var label = (tool == null) ? null : tool.label();
            tree.setLibraries(label, libraries, state.label(), build.customLibraries());
            runs.projectChanged(project.settings(), build.customClasspath());
            configureJava();
        }

        @Override
        public boolean confirmImport(BuildTool tool, Path root) {
            var cache = switch (tool) {
                case MAVEN -> "~/.m2/repository";
                case GRADLE -> "~/.gradle/caches";
                case SBT -> "Coursier's cache";
            };
            // One line: JOptionPane would show each line of a multi-line message as a label of its own, outside the HTML.
            var message = """
                <html><b>%s has a %s build (%s).</b><br><br>\
                Import it to list its libraries and Ctrl+click into their sources?<br>\
                decaf4j runs %s, which downloads them and their sources into %s.<br><br>\
                Running a build runs code from the project: import only projects you trust.</html>\
                """.formatted(root.getFileName(), tool.label(), tool.marker(), tool.label(), cache);
            var options = new Object[] {"Import", "Not Now"};
            var choice = JOptionPane.showOptionDialog(
                IdeFrame.this,
                message,
                "Import " + tool.label() + " Build",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.QUESTION_MESSAGE,
                null,
                options,
                options[0]
            );
            return choice == 0;
        }

        @Override
        public void showMessage(String text) {
            IdeFrame.this.showMessage(text);
        }

        @Override
        public void showError(String title, String message) {
            showText(title, message);
        }
    }

    /**
     * Passes what the git controller reports to the window.
     */
    private final class GitView implements GitController.View {

        @Override
        public void gitChanged(Status status) {
            var repository = git.repository();
            fileStatuses = FileStatuses.of(status, (repository == null) ? null : repository.workTree());
            tree.setFileStatuses(fileStatuses);
            colorTabs();
            updateBranch(status);
            updateTitle();
            gitPanel.update(status);
            gitActions.statusChanged(status);
            var head = (status == null) ? null : status.head();
            if ((lastHead != null) && (head != null) && !head.equals(lastHead)) {
                var commit = head.substring(0, Math.min(8, head.length()));
                history.label((status.branch() == null) ? "git: at " + commit : "git: " + status.branch() + " at " + commit);
                // A checkout, pull or reset may have changed any file: index the project again.
                project.reindexAll();
                // A commit changes who last changed the lines it took in.
                for (var i = 0; i < tabs.getTabCount(); i++) {
                    if ((tabs.getComponentAt(i) instanceof EditorTab tab) && tab.gutter().hasBlame()) {
                        annotate(tab, false);
                    }
                }
            }
            lastHead = head;
        }

        @Override
        public void filesChanged() {
            checkDisk();
            tree.refresh();
        }

        @Override
        public void conflictsAppeared(Status status) {
            gitActions.showConflicts();
        }

        @Override
        public void showMessage(String text) {
            IdeFrame.this.showMessage(text);
        }

        @Override
        public void showError(String title, String text) {
            showGitError(title, text);
        }

        @Override
        public void noRepository() {
            IdeFrame.this.noRepository();
        }
    }

    /**
     * Passes what the run controller reports to the window.
     */
    private final class RunView implements RunController.View {

        @Override
        public void configurationsChanged(RunConfigurations configurations) {
            listRunChoices(configurations);
        }

        @Override
        public void started(RunController.Run run) {
            tests.started(run);
            runPanel.started(run);
            showRunPanel();
        }

        @Override
        public void output(RunController.Run run, String text, RunController.Output kind) {
            runPanel.output(run, text, kind);
            AgentTools.output(run, text);
        }

        @Override
        public void tested(RunController.Run run, List<TestResults.Piece> printed) {
            runPanel.tested(run, printed);
            for (var piece : printed) {
                AgentTools.output(run, piece.text());
            }
        }

        @Override
        public void finished(RunController.Run run) {
            runPanel.finished(run);
            if (run.tests() != null) {
                tests.finished(run);
                AgentTools.output(run, "Tests: " + run.tests().summary() + "\n");
                if (run.tests().isDone()) {
                    history.label("Tests of " + run.configuration().name() + ": " + run.tests().summary());
                }
            }
            AgentTools.finished(run);
            if (run == executionRun) {
                showExecutionLine(null, null, -1);
            }
        }

        @Override
        public void showMessage(String text) {
            IdeFrame.this.showMessage(text);
        }

        @Override
        public void paused(RunController.Run run, Pause pause) {
            showRunPanel();
            runPanel.paused(run, pause);
        }

        @Override
        public void resumed(RunController.Run run) {
            runPanel.resumed(run);
        }

        @Override
        public void breakpointsChanged(Breakpoints breakpoints) {
            for (var i = 0; i < tabs.getTabCount(); i++) {
                if (tabs.getComponentAt(i) instanceof EditorTab tab) {
                    tab.setBreakpoints(breakpoints.conditions(tab.path()));
                }
            }
        }
    }

    /**
     * Gives the debugger panels the controller, and shows the lines their programs stopped at.
     */
    private final class DataFlowActions implements DataFlowView.Actions {

        /**
         * Works out a step with the file as its tab has it, if it is open, and the other open files as theirs do.
         */
        @Override
        public void step(Path file,
                         Pos start,
                         Pos end,
                         DataFlow.Direction direction,
                         boolean fresh,
                         Consumer<DataFlow> done,
                         Consumer<String> failed) {
            EditorTab origin = null;
            for (var tab : editorTabs()) {
                if (tab.path().equals(file)) {
                    origin = tab;
                }
            }
            String text;
            try {
                text = (origin == null) ? Files.readString(file) : origin.document().text();
            } catch (IOException e) {
                failed.accept("Cannot read " + file.getFileName() + ": " + e.getMessage());
                return;
            }
            java.dataFlow(file, text, start, end, direction, unsaved(origin), fresh, new JavaController.DataFlowResults() {
                @Override
                public void found(DataFlow flow) {
                    SwingUtilities.invokeLater(() -> done.accept(flow));
                }

                @Override
                public void failed(String problem) {
                    SwingUtilities.invokeLater(() -> failed.accept(problem));
                }
            });
        }

        @Override
        public void open(Path file, Pos start, Pos end) {
            new SearchActions().open(file, new FileSearch.Hit(start, end));
        }
    }

    private final class SearchActions implements SearchPanel.Actions {

        @Override
        public void open(Path file, FileSearch.Hit hit) {
            navigation.goTo(new Location(file, hit.start()));
            // After the file is shown and scrolled to the match, which happens later on the event dispatch thread.
            SwingUtilities.invokeLater(() -> {
                var tab = activeTab();
                if ((tab != null) && tab.path().equals(file.toAbsolutePath().normalize())) {
                    tab.editor().select(hit.start(), hit.end());
                    tab.editor().requestFocusInWindow();
                }
            });
        }

        @Override
        public void searchAgain(SearchPanel.Results results) {
            searchPanel.restart(results);
            switch (results.query()) {
                case SearchPanel.FilesQuery files -> runSearch(results, files, false);
                case SearchPanel.UsagesQuery usages -> runUsages(results, usages);
            }
        }

        @Override
        public void stop() {
            searches.stop();
            java.stopUsages();
        }

        @Override
        public void showMessage(String text) {
            IdeFrame.this.showMessage(text);
        }

        @Override
        public void replace(SearchPanel.Results results, List<FileSearch.FileHits> files, boolean all) {
            replaceInFiles(results, files, all);
        }
    }

    private final class Debugging implements DebugView.Debugger {

        @Override
        public void reload(RunController.Run run) {
            reloadClasses(run);
        }

        @Override
        public RunController controller() {
            return runs;
        }

        @Override
        public void showFrame(RunController.Run run, Frame frame) {
            if (frame == null) {
                if (run == executionRun) {
                    showExecutionLine(null, null, -1);
                }
                return;
            }
            var file = sourceOf(frame);
            if ((file == null) || (frame.line() < 1)) {
                showMessage("No source for " + frame.label());
                showExecutionLine(null, null, -1);
                return;
            }
            var tab = openFile(file);
            if (tab == null) {
                return;
            }
            showExecutionLine(run, tab, frame.line());
            tab.showPreview(false);
            SwingUtilities.invokeLater(() -> tab.editor().showPosition(new Pos(frame.line() - 1, 0), false));
        }
    }

    /**
     * Marks the line a debugged program stopped at in a tab, clearing the mark shown before; a null tab only clears.
     */
    private void showExecutionLine(RunController.Run run, EditorTab tab, int line) {
        if ((executionTab != null) && (executionTab != tab)) {
            executionTab.setExecutionLine(-1);
        }
        executionTab = tab;
        executionRun = run;
        if (tab != null) {
            tab.setExecutionLine(line);
        }
    }

    /**
     * The file a frame's code was compiled from: one of the project's (found through the symbol index, or under the
     * project folder), else a library's or the JDK's source; null when there is none.
     */
    Path sourceOf(Frame frame) {
        var sourcePath = frame.sourcePath();
        if (sourcePath == null) {
            return null;
        }
        var topLevel = frame.topLevelClassName();
        var simpleName = topLevel.substring(topLevel.lastIndexOf('.') + 1);
        var fileName = frame.sourceName().replaceFirst("\\.java$", "");
        for (var name : List.of(simpleName, fileName)) {
            for (var symbol : project.index().lookup(name)) {
                if (symbol.file().endsWith(sourcePath)) {
                    return symbol.file();
                }
            }
        }
        var root = project.root();
        if (root != null) {
            var found = findUnder(root, sourcePath);
            if (found != null) {
                return found;
            }
        }
        var libraries = build.libraries();
        var type = libraries.type(topLevel);
        if ((type != null) && type.source()) {
            try {
                return libraries.open(type);
            } catch (IOException e) {
                showMessage("Cannot open " + topLevel + ": " + e.getMessage());
            }
        }
        return null;
    }

    /**
     * A file below a folder whose path ends with {@code sourcePath}, skipping ignored folders such as build output.
     */
    private static Path findUnder(Path root, String sourcePath) {
        var found = new AtomicReference<Path>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
                    var ignored = !folder.equals(root) && ProjectFiles.isIgnored(folder);
                    return ignored ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (file.endsWith(sourcePath)) {
                        found.set(file);
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException _) {
            // What was found before the failure, if anything, still counts.
        }
        return found.get();
    }

    /**
     * What a console's buttons and input field do.
     */
    private final class ConsoleActions implements ConsoleView.Actions {

        @Override
        public void rerun(RunController.Run run) {
            if (run.isRunning()) {
                runs.stop(run);
            }
            saveModifiedTabs();
            // The configuration as it is now, if it was edited since.
            var current = runs.configurations().find(run.configuration().name());
            var configuration = (current == null) ? run.configuration() : current;
            if (run.isDebug()) {
                runs.debug(configuration);
            } else {
                runs.run(configuration);
            }
        }

        @Override
        public void stop(RunController.Run run) {
            runs.stop(run);
        }

        @Override
        public void input(RunController.Run run, String text) {
            runs.input(run, text);
        }

        @Override
        public void closeInput(RunController.Run run) {
            runs.closeInput(run);
        }

        @Override
        public void open(RunController.Run run, ConsoleLinks.Target target) {
            if (target instanceof ConsoleLinks.Difference(var test, var expected, var actual)) {
                TestView.showDifference(test, expected, actual);
                return;
            }
            var file = switch (target) {
                case ConsoleLinks.ClassLine classLine -> {
                    var frame = new Frame(0, classLine.className(), "", classLine.sourcePath(), classLine.line());
                    yield sourceOf(frame);
                }
                case ConsoleLinks.FileLine(var path, _) -> fileNamed(run, path);
                case ConsoleLinks.Difference _ -> null;
            };
            if (file == null) {
                showMessage("No source found for " + describe(target));
                return;
            }
            show(new Location(file, new Pos(Math.max(0, target.line() - 1), 0)));
        }
    }

    private static String describe(ConsoleLinks.Target target) {
        return switch (target) {
            case ConsoleLinks.ClassLine(var className, var fileName, var line) -> className + " (" + fileName + ":" + line + ")";
            case ConsoleLinks.FileLine(var path, var line) -> path + ":" + line;
            case ConsoleLinks.Difference(var test, _, _) -> test;
        };
    }

    /**
     * A file a tool's output names: as it is when absolute, else in the run's working directory or the project folder,
     * else the only file below the project folder whose path ends with it; null when there is none.
     */
    private Path fileNamed(RunController.Run run, String path) {
        Path named;
        try {
            named = Path.of(path);
        } catch (InvalidPathException _) {
            return null;
        }
        if (named.isAbsolute()) {
            return Files.isRegularFile(named) ? named : null;
        }
        var root = project.root();
        if (root == null) {
            return null;
        }
        var folders = new ArrayList<Path>();
        var workingDirectory = run.configuration().workingDirectory();
        if (!workingDirectory.isEmpty()) {
            folders.add(JavaFiles.resolve(root, workingDirectory));
        }
        folders.add(root);
        for (var folder : folders) {
            var file = folder.resolve(named).normalize();
            if (Files.isRegularFile(file)) {
                return file;
            }
        }
        return findUnder(root, named.normalize().toString().replace('\\', '/'));
    }

    /**
     * A menu item for one of the actions keys can be given to; {@link #applyKeymap} gives it its keys.
     */
    private JMenuItem item(IdeAction action, Runnable run) {
        var item = item(action.label(), null, run);
        item.setIcon(Icons.forAction(action));
        actionItems.put(action, item);
        return item;
    }

    /**
     * A menu item for one of the editor's own commands. Its key, pressed while something else has the keyboard, does
     * nothing: it would change the file unseen.
     */
    private JMenuItem editorItem(IdeAction action, Consumer<CodeEditor> run) {
        return item(action, () -> withTab(tab -> {
            var pressed = (EventQueue.getCurrentEvent() instanceof KeyEvent event) &&
                Keymap.current().keys(action).contains(KeyStroke.getKeyStrokeForEvent(event));
            if (!pressed || tab.editor().isFocusOwner()) {
                run.accept(tab.editor());
            }
        }));
    }

    /**
     * Gives the menu commands their keys from the keymap in use: the first as the menu item's accelerator, which the
     * menu shows beside it, and the others bound in the window.
     */
    private void applyKeymap() {
        var inputs = getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        for (var key : extraKeys) {
            inputs.remove(key);
        }
        extraKeys.clear();
        for (var entry : actionItems.entrySet()) {
            var keys = Keymap.current().keys(entry.getKey());
            var item = entry.getValue();
            item.setAccelerator(keys.isEmpty() ? null : keys.getFirst());
            var name = "decaf4j.action." + entry.getKey().id();
            getRootPane().getActionMap().put(name, new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
                    if (item.isEnabled()) {
                        item.doClick(0);
                    }
                }
            });
            for (var key : keys.subList(Math.min(1, keys.size()), keys.size())) {
                inputs.put(key, name);
                extraKeys.add(key);
            }
        }
    }

    /**
     * The menu item of an action, for tests.
     */
    JMenuItem menuItem(IdeAction action) {
        return actionItems.get(action);
    }

    private static JMenuItem item(String text, KeyStroke accelerator, Runnable action) {
        var item = new JMenuItem(text);
        item.setAccelerator(accelerator);
        item.addActionListener(_ -> action.run());
        return item;
    }
}
