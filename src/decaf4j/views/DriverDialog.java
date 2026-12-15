package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.database.ConnectionProfile;
import decaf4j.database.Drivers;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Asks the user for a database's JDBC driver, which decaf4j does not come with: it says where the driver is
 * downloaded from (a link to the page, and its Maven coordinates to copy), lists copies already on this machine (in
 * the Maven and Coursier caches and the Downloads folder) to pick from, and lets the user choose jar files anywhere.
 */
final class DriverDialog extends JDialog {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    private final DefaultListModel<Path> jars = new DefaultListModel<>();
    private final JList<Path> list = new JList<>(jars);
    private final JButton ok = new JButton("OK");
    private List<Path> chosen;

    DriverDialog(Component owner, ConnectionProfile profile, String problem, List<Path> found) {
        super(SwingUtilities.getWindowAncestor(owner), "Driver for " + profile.kind().label(), ModalityType.APPLICATION_MODAL);
        var kind = profile.kind();
        var body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
        if ((problem != null) && !problem.isBlank()) {
            var said = new JLabel("<html><body style='width:420px'>" + HTML.escape(problem) + "</body></html>");
            said.setForeground(Theme.problem());
            body.add(left(said));
            body.add(Box.createVerticalStrut(8));
        }
        body.add(left(new JLabel("<html><body style='width:420px'>decaf4j does not come with database drivers. Download the "
            + kind.label() + " JDBC driver (a .jar file) and choose it here; it is used for every connection to "
            + kind.label() + ".</body></html>")));
        body.add(Box.createVerticalStrut(8));
        if (kind.downloadPage() != null) {
            body.add(left(link(kind.downloadPage())));
        }
        if (kind.coordinates() != null) {
            var row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            row.add(new JLabel("Maven: " + kind.coordinates() + "  "));
            var copy = new JButton("Copy");
            copy.addActionListener(_ -> {
                var selection = new StringSelection(kind.coordinates());
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, selection);
            });
            row.add(copy);
            body.add(left(row));
        }
        body.add(Box.createVerticalStrut(10));
        for (var jar : Drivers.jars(profile)) {
            jars.addElement(jar);
        }
        list.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        list.setVisibleRowCount(5);
        var listScroll = new JScrollPane(list);
        listScroll.setAlignmentX(LEFT_ALIGNMENT);
        body.add(left(new JLabel("Driver files:")));
        body.add(listScroll);
        var buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        var add = new JButton("Add Files…");
        add.addActionListener(_ -> addFiles());
        var remove = new JButton("Remove");
        remove.addActionListener(_ -> {
            for (var jar : list.getSelectedValuesList()) {
                jars.removeElement(jar);
            }
            update();
        });
        buttons.add(add);
        buttons.add(remove);
        body.add(left(buttons));
        if (!found.isEmpty()) {
            body.add(Box.createVerticalStrut(6));
            body.add(left(new JLabel("Found on this machine (double-click to use):")));
            var foundList = new JList<>(found.toArray(Path[]::new));
            foundList.setVisibleRowCount(Math.min(5, found.size()));
            foundList.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent event) {
                    if ((event.getClickCount() == 2) && (foundList.getSelectedValue() != null)) {
                        use(foundList.getSelectedValue());
                    }
                }
            });
            var foundScroll = new JScrollPane(foundList);
            foundScroll.setAlignmentX(LEFT_ALIGNMENT);
            body.add(foundScroll);
            var useIt = new JButton("Use Selected");
            useIt.addActionListener(_ -> {
                for (var jar : foundList.getSelectedValuesList()) {
                    use(jar);
                }
            });
            body.add(left(useIt));
        }
        var bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var cancel = new JButton("Cancel");
        ok.addActionListener(_ -> {
            chosen = new ArrayList<>();
            for (var i = 0; i < jars.size(); i++) {
                chosen.add(jars.get(i));
            }
            dispose();
        });
        cancel.addActionListener(_ -> dispose());
        bottom.add(ok);
        bottom.add(cancel);
        getRootPane().setDefaultButton(ok);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        add(body, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        update();
        pack();
        setLocationRelativeTo(owner);
    }

    /**
     * Asks for a profile's driver jars; null when the user gave up.
     */
    static List<Path> choose(Component owner, ConnectionProfile profile, String problem) {
        var home = Path.of(System.getProperty("user.home"));
        var found = Drivers.found(profile.kind(), repositories(home), List.of(home.resolve("Downloads")));
        var dialog = new DriverDialog(owner, profile, problem, found);
        dialog.setVisible(true);
        return dialog.chosen;
    }

    /**
     * Where drivers downloaded by Maven or Coursier would be: Maven's local repository and Coursier's cache of Maven
     * Central, wherever this system keeps it.
     */
    static List<Path> repositories(Path home) {
        var repositories = new ArrayList<Path>();
        repositories.add(home.resolve(".m2/repository"));
        var central = "v1/https/repo1.maven.org/maven2";
        var os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac")) {
            repositories.add(home.resolve("Library/Caches/Coursier").resolve(central));
        } else if (os.contains("win")) {
            var local = System.getenv("LOCALAPPDATA");
            if (local != null) {
                repositories.add(Path.of(local, "Coursier", "cache").resolve(central));
            }
        } else {
            repositories.add(home.resolve(".cache/coursier").resolve(central));
        }
        return repositories;
    }

    List<Path> jars() {
        var all = new ArrayList<Path>();
        for (var i = 0; i < jars.size(); i++) {
            all.add(jars.get(i));
        }
        return all;
    }

    List<Path> chosen() {
        return chosen;
    }

    void use(Path jar) {
        if (!jars.contains(jar)) {
            jars.addElement(jar);
        }
        update();
    }

    JButton okButton() {
        return ok;
    }

    private void addFiles() {
        var chooser = new JFileChooser(System.getProperty("user.home"));
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileFilter(new FileNameExtensionFilter("Java archives", "jar"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            for (var file : chooser.getSelectedFiles()) {
                use(file.toPath().toAbsolutePath().normalize());
            }
        }
    }

    private void update() {
        ok.setEnabled(!jars.isEmpty());
    }

    private static JLabel link(String url) {
        var label = new JLabel("<html><a href='" + url + "'>" + url + "</a></html>");
        label.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        label.setToolTipText("Open the download page in the browser");
        label.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                browse(url);
            }
        });
        return label;
    }

    static void browse(String url) {
        Thread.ofVirtual().name("browse").start(() -> {
            try {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(URI.create(url));
                }
            } catch (Exception _) {
                // The link stays on screen to copy.
            }
        });
    }

    private static <T extends JComponent> T left(T component) {
        component.setAlignmentX(LEFT_ALIGNMENT);
        return component;
    }
}
