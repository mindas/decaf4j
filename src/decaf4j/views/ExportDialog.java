package decaf4j.views;

import decaf4j.database.CsvFormat;
import decaf4j.database.CsvFormat.Quoting;
import decaf4j.database.Dialect;
import decaf4j.database.ExportPreferences;
import decaf4j.database.QueryResult.ResultColumn;
import decaf4j.database.ResultExport;
import decaf4j.database.ResultExport.Format;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Exports a result's rows, as DbVisualizer's and IntelliJ IDEA's export dialogs do: in a format (delimited text with any
 * separator, quote, quoting, escaping, line ending, header, NULL text, encoding and byte order mark; JSON; SQL INSERT
 * statements; a Markdown or HTML table), of the rows shown, the selected ones, or all of them (running the query again
 * and writing the rows as they come, for results larger than what was fetched), of all columns or the selected ones, to
 * the clipboard or a file. A preview shows the first rows as they will be written. The choices are remembered.
 */
final class ExportDialog extends JDialog {

    enum Rows {
        SHOWN,
        SELECTED,
        ALL
    }

    /**
     * What the user chose: how to write, which rows and columns, and the file, or null for the clipboard.
     */
    value record Choice(ResultExport.Settings settings, Rows rows, boolean selectedColumns, Path file) {
    }

    /**
     * What there is to export: the columns, the rows shown and selected, the columns selected, and whether there are
     * more rows than shown in the database.
     */
    value record Source(List<ResultColumn> columns,
                        List<List<Object>> shown,
                        List<List<Object>> selected,
                        List<Integer> allColumns,
                        List<Integer> selectedColumns,
                        boolean more,
                        String table,
                        Dialect dialect) {
    }

    private static final int PREVIEW_ROWS = 20;

    private static final String[][] SEPARATORS = {{",", ","}, {";", ";"}, {"Tab", "\t"}, {"|", "|"}, {"Space", " "}};
    private static final String[][] QUOTES = {{"\"", "\""}, {"'", "'"}, {"None", ""}};
    private static final String[][] LINE_ENDINGS = {{"LF (Unix, macOS)", "\n"}, {"CRLF (Windows)", "\r\n"}};
    private static final String[] CHARSETS = {"UTF-8", "UTF-16", "ISO-8859-1", "windows-1252", "US-ASCII"};

    private final Source source;
    private final JComboBox<Format> format = new JComboBox<>(Format.values());
    private final JComboBox<String> separator = new JComboBox<>(labels(SEPARATORS));
    private final JComboBox<String> quote = new JComboBox<>(labels(QUOTES));
    private final JComboBox<Quoting> quoting = new JComboBox<>(Quoting.values());
    private final JCheckBox backslash = new JCheckBox("Escape quotes with a backslash (not by doubling them)");
    private final JComboBox<String> lineEnding = new JComboBox<>(labels(LINE_ENDINGS));
    private final JCheckBox header = new JCheckBox("Column names in the first row");
    private final JTextField nullText = new JTextField(8);
    private final JComboBox<String> charset = new JComboBox<>(CHARSETS);
    private final JCheckBox byteOrderMark = new JCheckBox("Byte order mark (Excel reads UTF-8 by it)");
    private final JTextField table = new JTextField(20);
    private final JRadioButton shownRows = new JRadioButton();
    private final JRadioButton selectedRows = new JRadioButton();
    private final JRadioButton allRows = new JRadioButton("All rows (runs the query again; to a file only)");
    private final JRadioButton allColumns = new JRadioButton("All columns");
    private final JRadioButton someColumns = new JRadioButton();
    private final JRadioButton clipboard = new JRadioButton("Clipboard");
    private final JRadioButton toFile = new JRadioButton("File:");
    private final JTextField file = new JTextField(32);
    private final JTextArea preview = new JTextArea(9, 70);
    private final CardLayout optionCards = new CardLayout();
    private final JPanel options = new JPanel(optionCards);
    private Choice choice;

    ExportDialog(Component owner, Source source, ExportPreferences preferences) {
        super(SwingUtilities.getWindowAncestor(owner), "Export Rows", ModalityType.APPLICATION_MODAL);
        this.source = source;
        separator.setEditable(true);
        quote.setEditable(true);
        charset.setEditable(true);
        load(preferences.format(), preferences.csv());
        table.setText(source.table());
        shownRows.setText("Rows shown (" + source.shown().size() + ")");
        selectedRows.setText("Selected rows (" + source.selected().size() + ")");
        selectedRows.setEnabled(!source.selected().isEmpty());
        allRows.setEnabled(source.more());
        someColumns.setText("Selected columns (" + source.selectedColumns().size() + ")");
        someColumns.setEnabled(source.selectedColumns().size() < source.allColumns().size());
        group(shownRows, selectedRows, allRows);
        group(allColumns, someColumns);
        group(clipboard, toFile);
        if (source.more()) {
            allRows.setSelected(true);
        } else {
            shownRows.setSelected(true);
        }
        allColumns.setSelected(true);
        (preferences.toClipboard() ? clipboard : toFile).setSelected(true);
        var folder = preferences.folder().isBlank() ? System.getProperty("user.home") : preferences.folder();
        file.setText(Path.of(folder).resolve(fileName(source.table(), preferences.format())).toString());

        var body = new JPanel(new GridBagLayout());
        body.setBorder(BorderFactory.createEmptyBorder(10, 10, 4, 10));
        var row = 0;
        row(body, row++, "Format:", format);
        options.add(csvOptions(), "csv");
        options.add(sqlOptions(), "sql");
        options.add(new JPanel(), "none");
        row(body, row++, "", options);
        row(body, row++, "Rows:", stack(shownRows, selectedRows, allRows));
        row(body, row++, "Columns:", stack(allColumns, someColumns));
        var destination = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        destination.add(clipboard);
        destination.add(toFile);
        destination.add(file);
        var browse = new JButton("…");
        browse.setToolTipText("Choose the file");
        browse.addActionListener(_ -> browse());
        destination.add(browse);
        row(body, row++, "To:", destination);
        preview.setEditable(false);
        Theme.followEditorFont(preview);
        row(body, row, "Preview:", new JScrollPane(preview));

        var bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var ok = new JButton("Export");
        var cancel = new JButton("Cancel");
        ok.addActionListener(_ -> accept());
        cancel.addActionListener(_ -> dispose());
        bottom.add(ok);
        bottom.add(cancel);
        getRootPane().setDefaultButton(ok);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        add(body, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        listen();
        update();
        pack();
        setLocationRelativeTo(owner);
    }

    /**
     * Asks how to export; null when the user gave up. The choices are remembered for next time.
     */
    static Choice ask(Component owner, Source source) {
        var dialog = new ExportDialog(owner, source, ExportPreferences.load());
        dialog.setVisible(true);
        return dialog.choice;
    }

    private JPanel csvOptions() {
        var panel = new JPanel(new GridBagLayout());
        var row = 0;
        var presets = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        for (var preset : List.of("CSV", "TSV", "Excel")) {
            var button = new JButton(preset);
            button.addActionListener(_ -> {
                load(Format.CSV, switch (preset) {
                    case "TSV" -> CsvFormat.TSV;
                    case "Excel" -> CsvFormat.EXCEL;
                    default -> CsvFormat.CSV;
                });
                update();
            });
            presets.add(button);
        }
        row(panel, row++, "Presets:", presets);
        row(panel, row++, "Separator:", separator);
        var quotes = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        quotes.add(quote);
        quotes.add(new JLabel("  around values: "));
        quotes.add(quoting);
        row(panel, row++, "Quote:", quotes);
        row(panel, row++, "", backslash);
        row(panel, row++, "Line ending:", lineEnding);
        row(panel, row++, "", header);
        row(panel, row++, "NULL as:", nullText);
        var encoding = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        encoding.add(charset);
        encoding.add(new JLabel("  "));
        encoding.add(byteOrderMark);
        row(panel, row, "Encoding:", encoding);
        return panel;
    }

    private JPanel sqlOptions() {
        var panel = new JPanel(new GridBagLayout());
        row(panel, 0, "Table:", table);
        return panel;
    }

    private static void row(JPanel panel, int row, String label, JComponent field) {
        var left = new GridBagConstraints();
        left.gridx = 0;
        left.gridy = row;
        left.anchor = GridBagConstraints.NORTHWEST;
        left.insets = new Insets(5, 0, 2, 8);
        panel.add(new JLabel(label), left);
        var right = new GridBagConstraints();
        right.gridx = 1;
        right.gridy = row;
        right.weightx = 1;
        right.fill = GridBagConstraints.HORIZONTAL;
        right.anchor = GridBagConstraints.WEST;
        right.insets = new Insets(2, 0, 2, 0);
        panel.add(field, right);
    }

    private static JPanel stack(JComponent... components) {
        var panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        for (var component : components) {
            panel.add(component);
        }
        return panel;
    }

    private static void group(JRadioButton... buttons) {
        var group = new ButtonGroup();
        for (var button : buttons) {
            group.add(button);
        }
    }

    private static String[] labels(String[][] choices) {
        var labels = new String[choices.length];
        for (var i = 0; i < choices.length; i++) {
            labels[i] = choices[i][0];
        }
        return labels;
    }

    /**
     * The value a combo's label stands for, or what was typed in it.
     */
    private static String valueOf(JComboBox<String> combo, String[][] choices) {
        var shown = String.valueOf(combo.getEditor().getItem());
        if (!combo.isEditable()) {
            shown = String.valueOf(combo.getSelectedItem());
        }
        for (var choice : choices) {
            if (choice[0].equals(shown)) {
                return choice[1];
            }
        }
        return shown.replace("\\t", "\t");
    }

    private static String labelOf(String value, String[][] choices) {
        for (var choice : choices) {
            if (choice[1].equals(value)) {
                return choice[0];
            }
        }
        return value.replace("\t", "\\t");
    }

    private void load(Format chosenFormat, CsvFormat csv) {
        format.setSelectedItem(chosenFormat);
        separator.setSelectedItem(labelOf(csv.separator(), SEPARATORS));
        quote.setSelectedItem(labelOf(csv.quote(), QUOTES));
        quoting.setSelectedItem(csv.quoting());
        backslash.setSelected(csv.backslashEscape());
        lineEnding.setSelectedItem(labelOf(csv.lineSeparator(), LINE_ENDINGS));
        header.setSelected(csv.header());
        nullText.setText(csv.nullText());
        charset.setSelectedItem(csv.charset());
        byteOrderMark.setSelected(csv.byteOrderMark());
    }

    CsvFormat csv() {
        return new CsvFormat(
            valueOf(separator, SEPARATORS),
            valueOf(quote, QUOTES),
            (Quoting) quoting.getSelectedItem(),
            backslash.isSelected(),
            valueOf(lineEnding, LINE_ENDINGS),
            header.isSelected(),
            nullText.getText(),
            String.valueOf(charset.getEditor().getItem()).strip(),
            byteOrderMark.isSelected()
        );
    }

    ResultExport.Settings settings() {
        return new ResultExport.Settings((Format) format.getSelectedItem(), csv(), table.getText().strip(), source.dialect());
    }

    private void listen() {
        var changed = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                update();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                update();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                update();
            }
        };
        nullText.getDocument().addDocumentListener(changed);
        table.getDocument().addDocumentListener(changed);
        format.addActionListener(_ -> {
            var path = file.getText();
            var dot = path.lastIndexOf('.');
            if ((dot > path.lastIndexOf(File.separatorChar)) && (dot > 0)) {
                file.setText(path.substring(0, dot + 1) + ((Format) format.getSelectedItem()).extension());
            }
            update();
        });
        for (var combo : List.of(separator, quote, lineEnding, charset)) {
            combo.addActionListener(_ -> update());
        }
        quoting.addActionListener(_ -> update());
        var boxes = List.of(backslash, header, byteOrderMark, shownRows, selectedRows, allRows, allColumns, someColumns, clipboard, toFile);
        for (var box : boxes) {
            box.addActionListener(_ -> update());
        }
    }

    private void update() {
        var chosen = (Format) format.getSelectedItem();
        optionCards.show(options, switch (chosen) {
            case CSV -> "csv";
            case SQL_INSERTS -> "sql";
            case JSON, MARKDOWN, HTML -> "none";
        });
        if (allRows.isSelected() && clipboard.isSelected()) {
            toFile.setSelected(true);
        }
        file.setEnabled(toFile.isSelected());
        someColumns.setEnabled(!allRows.isSelected() && (source.selectedColumns().size() < source.allColumns().size()));
        if (allRows.isSelected()) {
            allColumns.setSelected(true);
        }
        try {
            var rows = selectedRows.isSelected() ? source.selected() : source.shown();
            var columns = someColumns.isSelected() ? source.selectedColumns() : source.allColumns();
            var first = rows.subList(0, Math.min(PREVIEW_ROWS, rows.size()));
            preview.setText(ResultExport.text(settings(), source.columns(), columns, first));
            preview.setForeground(getForeground());
        } catch (RuntimeException e) {
            preview.setText(e.getMessage());
            preview.setForeground(Theme.problem());
        }
        preview.setCaretPosition(0);
    }

    private void browse() {
        var chooser = new JFileChooser();
        chooser.setSelectedFile(new File(file.getText()));
        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            file.setText(chooser.getSelectedFile().getAbsolutePath());
            toFile.setSelected(true);
            update();
        }
    }

    static String fileName(String table, Format format) {
        var base = ((table == null) || table.isBlank()) ? "result" : table.replaceAll("[^A-Za-z0-9_.-]+", "_");
        return base + "." + format.extension();
    }

    void accept() {
        var csv = csv();
        if (csv.separator().isEmpty() && (format.getSelectedItem() == Format.CSV)) {
            JOptionPane.showMessageDialog(this, "Give a separator.", "Export Rows", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            Charset.forName(csv.charset());
        } catch (IllegalArgumentException e) {
            JOptionPane.showMessageDialog(
                this,
                csv.charset() + " is not an encoding this Java knows.",
                "Export Rows",
                JOptionPane.WARNING_MESSAGE
            );
            return;
        }
        Path target = null;
        if (toFile.isSelected()) {
            if (file.getText().isBlank()) {
                JOptionPane.showMessageDialog(this, "Give the file to write.", "Export Rows", JOptionPane.WARNING_MESSAGE);
                return;
            }
            target = Path.of(file.getText().strip()).toAbsolutePath();
            if (target.toFile().exists()) {
                var answer = JOptionPane.showConfirmDialog(
                    this,
                    target + " exists. Replace it?",
                    "Export Rows",
                    JOptionPane.OK_CANCEL_OPTION
                );
                if (answer != JOptionPane.OK_OPTION) {
                    return;
                }
            }
        }
        var rows = Rows.SHOWN;
        if (selectedRows.isSelected()) {
            rows = Rows.SELECTED;
        } else if (allRows.isSelected()) {
            rows = Rows.ALL;
        }
        choice = new Choice(settings(), rows, someColumns.isSelected(), target);
        var folder = (target == null) ? "" : String.valueOf(target.getParent());
        try {
            new ExportPreferences((Format) format.getSelectedItem(), csv, clipboard.isSelected(), folder).save();
        } catch (IOException _) {
            // Only the choices for next time are lost.
        }
        dispose();
    }

    Choice choice() {
        return choice;
    }

    String preview() {
        return preview.getText();
    }

    /**
     * The dialog's controls by name, for tests.
     */
    JComponent control(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "format" -> format;
            case "separator" -> separator;
            case "quote" -> quote;
            case "header" -> header;
            case "clipboard" -> clipboard;
            case "file" -> file;
            case "tofile" -> toFile;
            case "selectedrows" -> selectedRows;
            case "allrows" -> allRows;
            case "somecolumns" -> someColumns;
            default -> throw new IllegalArgumentException(name);
        };
    }
}
