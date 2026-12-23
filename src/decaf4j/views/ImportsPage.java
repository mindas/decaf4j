package decaf4j.views;

import com.google.common.collect.ImmutableSetMultimap;
import decaf4j.analysis.ImportNeeds;
import decaf4j.analysis.ImportNeeds.Name;
import decaf4j.format.ImportOptimizer;
import decaf4j.models.ImportStyle;
import decaf4j.models.ImportStyle.BlankLine;
import decaf4j.models.ImportStyle.Entry;
import decaf4j.models.ImportStyle.Group;
import decaf4j.models.ImportStyle.StarPackage;
import decaf4j.models.Pos;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.table.AbstractTableModel;

/**
 * Settings › Imports: how Optimize Imports writes a Java file's imports, as IntelliJ IDEA's Imports tab does: whether
 * classes are imported one by one, how many classes of a package (and static members of a class) are imported with
 * {@code *} instead, the packages always imported with {@code *}, and the layout: the groups of imports in order, with
 * blank lines between them; and whether a Java file opens with its imports folded. The imports of a sample file are laid
 * out on the right as the settings are changed.
 */
final class ImportsPage extends JPanel {

    /**
     * What the sample's code uses, as javac would say: enough of java.util to take it with {@code *} by default, a
     * package always taken with {@code *}, three statics of a class, and a {@code List} that java.awt has too.
     */
    private static final ImportNeeds SAMPLE_NEEDS = new ImportNeeds(
        List.of(
            new Name("java.util", "ArrayList"),
            new Name("java.util", "HashMap"),
            new Name("java.util", "List"),
            new Name("java.util", "Map"),
            new Name("java.util", "Set"),
            new Name("java.io", "IOException"),
            new Name("java.awt", "Color"),
            new Name("javax.swing", "JButton"),
            new Name("javax.swing", "JPanel"),
            new Name("com.acme.billing", "Invoice"),
            new Name("org.junit", "Test")
        ),
        List.of(
            new Name("org.junit.Assert", "assertEquals"),
            new Name("org.junit.Assert", "assertNull"),
            new Name("org.junit.Assert", "assertTrue"),
            new Name("java.util.Objects", "requireNonNull")
        ),
        Set.of(),
        Set.of("String"),
        "sample",
        ImmutableSetMultimap.<String, String>builder()
            .putAll("java.util", "ArrayList", "HashMap", "List", "Map", "Set", "Objects")
            .putAll("java.awt", "Color", "List", "Button")
            .putAll("java.lang", "String", "Object")
            .putAll("sample", "Sample")
            .build(),
        ImmutableSetMultimap.<String, String>builder()
            .putAll("org.junit.Assert", "assertEquals", "assertNull", "assertTrue", "fail")
            .putAll("java.util.Objects", "requireNonNull", "equals", "hash")
            .build()
    );

    private static final String SAMPLE = """
        package sample;

        import static org.junit.Assert.assertEquals;
        import static org.junit.Assert.assertNull;
        import static org.junit.Assert.assertTrue;
        import static java.util.Objects.requireNonNull;
        import org.junit.Test;
        import com.acme.billing.Invoice;
        import javax.swing.JPanel;
        import javax.swing.JButton;
        import java.awt.Color;
        import java.io.IOException;
        import java.util.ArrayList;
        import java.util.HashMap;
        import java.util.List;
        import java.util.Map;
        import java.util.Set;

        class Sample {
        }
        """;

    private final JCheckBox foldImports = new JCheckBox("Collapse a Java file's imports when it opens");
    private final JCheckBox singleClass = new JCheckBox("Use single class import");
    private final JSpinner classCount = new JSpinner(new SpinnerNumberModel(5, 1, ImportStyle.MAX_COUNT, 1));
    private final JSpinner namesCount = new JSpinner(new SpinnerNumberModel(3, 1, ImportStyle.MAX_COUNT, 1));
    private final JCheckBox staticsSeparately = new JCheckBox("Lay out static imports separately");
    private final StarModel starModel = new StarModel();
    private final JTable starTable = new JTable(starModel);
    private final LayoutModel layoutModel = new LayoutModel();
    private final JTable layoutTable = new JTable(layoutModel);
    private final EditorTab preview;

    /**
     * Whether the controls are being set by the page, not by the user.
     */
    private boolean updating;

    ImportsPage(ImportStyle style, boolean fold, EditorTab preview) {
        super(new BorderLayout());
        this.preview = preview;
        preview.editor().setEditable(false);
        foldImports.setSelected(fold);
        singleClass.addActionListener(_ -> edited());
        staticsSeparately.addActionListener(_ -> edited());
        classCount.addChangeListener(_ -> edited());
        namesCount.addChangeListener(_ -> edited());
        starTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        layoutTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        layoutTable.getColumnModel().getColumn(0).setMaxWidth(60);
        layoutTable.getColumnModel().getColumn(2).setMaxWidth(130);
        starTable.getColumnModel().getColumn(1).setMaxWidth(130);

        var form = new JPanel(new GridBagLayout());
        var row = 0;
        form.add(foldImports, constraints(0, row++, 2));
        form.add(singleClass, constraints(0, row++, 2));
        form.add(new JLabel("Class count to use import with '*':"), constraints(0, row, 1));
        form.add(classCount, constraints(1, row++, 1));
        form.add(new JLabel("Names count to use static import with '*':"), constraints(0, row, 1));
        form.add(namesCount, constraints(1, row++, 1));
        form.add(staticsSeparately, constraints(0, row, 2));

        var stars = titled("Packages to use import with '*'", new JScrollPane(starTable), starButtons());
        var layout = titled("Import layout", new JScrollPane(layoutTable), layoutButtons());
        var tables = new JPanel(new GridLayout(2, 1, 0, 8));
        tables.add(stars);
        tables.add(layout);
        var left = new JPanel(new BorderLayout(0, 8));
        left.add(form, BorderLayout.NORTH);
        left.add(tables, BorderLayout.CENTER);
        var defaults = new JButton("Defaults");
        defaults.addActionListener(_ -> {
            foldImports.setSelected(true);
            setStyle(ImportStyle.DEFAULT);
            refresh();
        });
        var bottom = new JPanel(new FlowLayout(FlowLayout.LEFT));
        bottom.add(defaults);
        left.add(bottom, BorderLayout.SOUTH);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, preview);
        split.setResizeWeight(0.5);
        split.setBorder(null);
        setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        add(split, BorderLayout.CENTER);
        setStyle(style);
        refresh();
    }

    /**
     * Whether a Java file opens with its imports folded.
     */
    JCheckBox foldBox() {
        return foldImports;
    }

    /**
     * The style as the page has it.
     */
    ImportStyle style() {
        var stars = new ArrayList<StarPackage>();
        for (var star : starModel.rows) {
            if (!star.name().isEmpty()) {
                stars.add(star);
            }
        }
        return new ImportStyle(
            singleClass.isSelected(),
            (Integer) classCount.getValue(),
            (Integer) namesCount.getValue(),
            staticsSeparately.isSelected(),
            stars,
            layoutModel.rows
        );
    }

    void setStyle(ImportStyle style) {
        updating = true;
        try {
            singleClass.setSelected(style.singleClassImports());
            classCount.setValue(style.classCountForStar());
            namesCount.setValue(style.namesCountForStaticStar());
            staticsSeparately.setSelected(style.staticsSeparately());
            starModel.rows = new ArrayList<>(style.starPackages());
            starModel.fireTableDataChanged();
            layoutModel.rows = new ArrayList<>(style.layout());
            layoutModel.fireTableDataChanged();
        } finally {
            updating = false;
        }
    }

    /**
     * The sample as the preview shows it.
     */
    String previewText() {
        return preview.document().text();
    }

    /**
     * Adds a group for a package to the layout, before the selected row (or at the end), as {@code + Package} does
     * once the package is typed in.
     */
    void addPackage(String packageName, boolean withSubpackages, boolean isStatic) {
        insert(new Group(packageName, withSubpackages, isStatic));
    }

    void addBlankLine() {
        insert(new BlankLine());
    }

    private void insert(Entry entry) {
        var at = layoutTable.getSelectedRow();
        if (at < 0) {
            at = layoutModel.rows.size();
        }
        layoutModel.rows.add(at, entry);
        layoutModel.fireTableDataChanged();
        layoutTable.getSelectionModel().setSelectionInterval(at, at);
        edited();
    }

    private JPanel starButtons() {
        var add = new JButton(Icons.ADD);
        add.setToolTipText("Add a package");
        add.addActionListener(_ -> {
            starModel.rows.add(new StarPackage("", false));
            starModel.fireTableDataChanged();
            var at = starModel.rows.size() - 1;
            starTable.getSelectionModel().setSelectionInterval(at, at);
            starTable.editCellAt(at, 0);
        });
        var remove = new JButton(Icons.REMOVE);
        remove.setToolTipText("Remove the package");
        remove.addActionListener(_ -> {
            var at = starTable.getSelectedRow();
            if (at >= 0) {
                if (starTable.isEditing()) {
                    starTable.getCellEditor().cancelCellEditing();
                }
                starModel.rows.remove(at);
                starModel.fireTableDataChanged();
                edited();
            }
        });
        return buttons(add, remove);
    }

    private JPanel layoutButtons() {
        var add = new JButton("+ Package");
        add.addActionListener(_ -> {
            // An empty package is all other imports, so a new group starts with a name to type over.
            addPackage("com.example", true, false);
            var at = layoutTable.getSelectedRow();
            layoutTable.editCellAt(at, 1);
        });
        var blank = new JButton("+ Blank");
        blank.addActionListener(_ -> addBlankLine());
        var remove = new JButton("Remove");
        remove.addActionListener(_ -> {
            var at = layoutTable.getSelectedRow();
            if ((at >= 0) && !((layoutModel.rows.get(at) instanceof Group group) && group.isAllOthers())) {
                layoutModel.rows.remove(at);
                layoutModel.fireTableDataChanged();
                edited();
            }
        });
        var up = new JButton("Up");
        up.addActionListener(_ -> move(-1));
        var down = new JButton("Down");
        down.addActionListener(_ -> move(1));
        return buttons(add, blank, remove, up, down);
    }

    private void move(int by) {
        var at = layoutTable.getSelectedRow();
        var to = at + by;
        if ((at < 0) || (to < 0) || (to >= layoutModel.rows.size())) {
            return;
        }
        var entry = layoutModel.rows.remove(at);
        layoutModel.rows.add(to, entry);
        layoutModel.fireTableDataChanged();
        layoutTable.getSelectionModel().setSelectionInterval(to, to);
        edited();
    }

    private static JPanel buttons(JButton... buttons) {
        var panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        for (var button : buttons) {
            panel.add(button);
        }
        return panel;
    }

    private static JPanel titled(String title, JScrollPane table, JPanel buttons) {
        var panel = new JPanel(new BorderLayout(0, 4));
        panel.add(new JLabel(title), BorderLayout.NORTH);
        panel.add(table, BorderLayout.CENTER);
        panel.add(buttons, BorderLayout.SOUTH);
        return panel;
    }

    private static GridBagConstraints constraints(int x, int y, int width) {
        var constraints = new GridBagConstraints();
        constraints.gridx = x;
        constraints.gridy = y;
        constraints.gridwidth = width;
        constraints.anchor = GridBagConstraints.WEST;
        constraints.insets = new Insets(2, 0, 2, 8);
        return constraints;
    }

    private void edited() {
        if (!updating) {
            refresh();
        }
    }

    /**
     * Lays out the sample's imports with the style as it is; quick enough to do at once, as the sample's names are
     * known without javac.
     */
    private void refresh() {
        var text = ImportOptimizer.optimize(SAMPLE, style(), SAMPLE_NEEDS).text();
        var document = preview.document();
        document.replace(new Pos(0, 0), document.end(), text, document.end());
        preview.editor().moveCaretTo(new Pos(0, 0));
    }

    /**
     * The packages always imported with {@code *}: a package's name, and whether its subpackages are too.
     */
    private final class StarModel extends AbstractTableModel {

        private List<StarPackage> rows = new ArrayList<>();

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 2;
        }

        @Override
        public String getColumnName(int column) {
            return (column == 0) ? "Package" : "With subpackages";
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return (column == 0) ? String.class : Boolean.class;
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return true;
        }

        @Override
        public Object getValueAt(int row, int column) {
            var star = rows.get(row);
            return (column == 0) ? star.name() : star.withSubpackages();
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            var star = rows.get(row);
            rows.set(
                row,
                (column == 0) ? new StarPackage((String) value, star.withSubpackages()) : new StarPackage(star.name(), (Boolean) value)
            );
            fireTableRowsUpdated(row, row);
            edited();
        }
    }

    /**
     * The layout: a row for each group, whether its imports are static, its package ("all other imports" for the
     * groups that take what the others do not) and whether its subpackages go with it, and a row for each blank line.
     */
    private final class LayoutModel extends AbstractTableModel {

        private List<Entry> rows = new ArrayList<>();

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 3;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> "Static";
                case 1 -> "Package";
                default -> "With subpackages";
            };
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return (column == 1) ? String.class : Boolean.class;
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return (rows.get(row) instanceof Group group) && !(group.isAllOthers() && (column != 0));
        }

        @Override
        public Object getValueAt(int row, int column) {
            return switch (rows.get(row)) {
                case BlankLine _ -> (column == 1) ? "<blank line>" : null;
                case Group group -> switch (column) {
                    case 0 -> group.isStatic();
                    case 1 -> group.isAllOthers() ? "all other imports" : group.packageName();
                    default -> group.withSubpackages();
                };
            };
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            if (!(rows.get(row) instanceof Group group)) {
                return;
            }
            var changed = switch (column) {
                case 0 -> new Group(group.packageName(), group.withSubpackages(), (Boolean) value);
                case 1 -> ((String) value).isBlank() ? group : new Group((String) value, group.withSubpackages(), group.isStatic());
                default -> new Group(group.packageName(), (Boolean) value, group.isStatic());
            };
            rows.set(row, changed);
            fireTableRowsUpdated(row, row);
            edited();
        }
    }
}
