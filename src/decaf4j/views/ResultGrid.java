package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.controllers.DatabaseController;
import decaf4j.database.CsvFormat;
import decaf4j.database.Dialect;
import decaf4j.database.QueryResult;
import decaf4j.database.QueryResult.ResultColumn;
import decaf4j.database.ResultExport;
import decaf4j.database.TableEdits;
import decaf4j.views.ColorScheme.Key;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.SwingConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableRowSorter;

/**
 * A query's rows in a grid, as IntelliJ IDEA's and DbVisualizer's result grids show them: a column per result column
 * (its type in the heading's tooltip), the row's number first, NULL written as {@code <null>} and set apart, numbers
 * to the right. Columns sort by a click on their heading and rows filter by text in any column. The grid says how many
 * rows it has and how long running and fetching took, and when the server had more than were fetched, fetches more or
 * all of them by running the query again. Cells and rows copy as tab-separated text, or in any export format; a value
 * opens in a viewer (JSON laid out).
 *
 * <p>When the rows are a table's and its primary key is among the columns, they can be edited: cells changed, rows
 * added and deleted, each change marked, until <b>Submit</b> makes them on the server, all or none, or <b>Revert</b>
 * forgets them.
 */
final class ResultGrid extends JPanel {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    /**
     * What the grid asks of the window.
     */
    interface Actions {

        /**
         * Runs the grid's query again, reading up to {@code limit} rows (0 for all), into this grid.
         */
        void rerun(ResultGrid grid, int limit);

        void export(ResultGrid grid);

        /**
         * Makes the edits on the server; the grid is told how it went through {@link #submitted}.
         */
        void submit(ResultGrid grid, List<TableEdits.Change> changes);

        void showMessage(String text);
    }

    /**
     * Where the rows came from: the profile, the statement (to run again), how many rows were asked for, and the table
     * they can be edited in (null while not known, or when they cannot be).
     */
    value record Context(String profileId,
                         String profileName,
                         Dialect dialect,
                         DatabaseController.Statement statement,
                         int limit,
                         String title) {
    }

    /**
     * A row as shown: its values as read (null for a new row), its values now, and what was done to it.
     *
     * <p>Identity class: the grid's edits change it in place, and it is found again by identity after sorting.
     */
    private static final class Row {
        private final List<Object> original;
        private final Object[] values;
        private final Set<Integer> changed = new HashSet<>();
        private boolean deleted;

        Row(List<Object> original, Object[] values) {
            this.original = original;
            this.values = values;
        }

        boolean inserted() {
            return original == null;
        }
    }

    private static final String NULL_TEXT = "<null>";
    private static final int MAX_COLUMN_WIDTH = 360;

    private final Actions actions;
    private Context context;
    private QueryResult result;
    private TableEdits.Target target;
    private final List<Row> rows = new ArrayList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final TableRowSorter<Model> sorter = new TableRowSorter<>(model);
    private final JLabel status = new JLabel();
    private final JTextField filter = new JTextField(16);
    private final JButton loadMore = button("Load More", "Fetch the next page of rows (runs the query again)", this::loadMore);
    private final JButton loadAll = button("Load All", "Fetch every row (runs the query again)", () -> actions().rerun(this, 0));
    private final JButton addRow = button("+ Row", "Add a row", this::addRow);
    private final JButton deleteRows = button("− Row", "Delete the selected rows", this::deleteSelected);
    private final JButton submit = button("Submit", "Make the changes in the database, all or none", this::submit);
    private final JButton revert = button("Revert", "Forget the changes", this::revert);
    private final JLabel editing = new JLabel();

    ResultGrid(Actions actions, Context context, QueryResult result) {
        super(new BorderLayout());
        this.actions = actions;
        table.setTableHeader(new JTableHeader(table.getColumnModel()) {
            @Override
            public String getToolTipText(MouseEvent event) {
                var column = table.convertColumnIndexToModel(columnAtPoint(event.getPoint()));
                return (column > 0) ? columnTip(result.columns().get(column - 1)) : null;
            }
        });
        table.setRowSorter(sorter);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setCellSelectionEnabled(true);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(true);
        table.setDefaultRenderer(Object.class, new Renderer());
        table.putClientProperty("terminateEditOnFocusLost", true);
        Theme.followEditorFont(table);
        Theme.follow(table, () -> table.setRowHeight(table.getFontMetrics(table.getFont()).getHeight() + 6));
        var scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.hint()));
        add(toolbar(), BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                popup(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                popup(event);
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                if ((event.getClickCount() == 2) && !isEditable()) {
                    viewValue();
                }
            }
        });
        bind("ctrl C", "copyCells", this::copySelection);
        bind("meta C", "copyCells", this::copySelection);
        bind("DELETE", "deleteRows", this::deleteSelected);
        bind("shift ENTER", "viewValue", this::viewValue);
        filter.putClientProperty("JTextField.placeholderText", "Filter rows");
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                applyFilter();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                applyFilter();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                applyFilter();
            }
        });
        show(context, result);
    }

    private Actions actions() {
        return actions;
    }

    private JComponent toolbar() {
        var left = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        left.add(button(Icons.REFRESH, "Run the query again", () -> actions.rerun(this, context.limit())));
        left.add(loadMore);
        left.add(loadAll);
        left.add(Box.createHorizontalStrut(8));
        left.add(addRow);
        left.add(deleteRows);
        left.add(submit);
        left.add(revert);
        left.add(editing);
        left.add(Box.createHorizontalStrut(8));
        left.add(button("Export…", "Export the rows to a file or the clipboard, in CSV, JSON, SQL…", () -> actions.export(this)));
        left.add(button("Copy", "Copy the selected cells, or all rows, as tab-separated text", this::copySelection));
        var right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        right.add(status);
        right.add(filter);
        var bar = new JPanel(new BorderLayout());
        bar.add(left, BorderLayout.CENTER);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private static JButton button(String text, String tooltip, Runnable action) {
        var button = new JButton(text);
        button.setToolTipText(tooltip);
        button.setFocusable(false);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.addActionListener(_ -> action.run());
        return button;
    }

    private static JButton button(Icon icon, String tooltip, Runnable action) {
        var button = button("", tooltip, action);
        button.setIcon(icon);
        return button;
    }

    private void bind(String key, String name, Runnable action) {
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), name);
        table.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                action.run();
            }
        });
    }

    /**
     * Shows new rows for the grid's query, as when it was run again; edits not submitted are dropped.
     */
    void show(Context newContext, QueryResult newResult) {
        if (table.isEditing()) {
            table.getCellEditor().cancelCellEditing();
        }
        context = newContext;
        result = newResult;
        rows.clear();
        for (var row : newResult.rows()) {
            rows.add(new Row(row, row.toArray()));
        }
        model.fireTableStructureChanged();
        sizeColumns();
        updateStatus();
    }

    Context context() {
        return context;
    }

    QueryResult result() {
        return result;
    }

    JTable table() {
        return table;
    }

    /**
     * Makes the rows editable in a table, once its key is known to be among the columns; null makes them read-only.
     */
    void setTarget(TableEdits.Target newTarget) {
        target = newTarget;
        updateStatus();
        model.fireTableDataChanged();
    }

    TableEdits.Target target() {
        return target;
    }

    boolean isEditable() {
        return target != null;
    }

    private void sizeColumns() {
        var metrics = table.getFontMetrics(table.getFont());
        var columns = table.getColumnModel();
        if (columns.getColumnCount() == 0) {
            return;
        }
        columns.getColumn(0).setPreferredWidth(metrics.stringWidth(String.valueOf(rows.size())) + 20);
        for (var i = 1; i < columns.getColumnCount(); i++) {
            var column = result.columns().get(i - 1);
            var width = metrics.stringWidth(column.label()) + 28;
            for (var r = 0; r < Math.min(rows.size(), 200); r++) {
                var text = QueryResult.format(rows.get(r).values[i - 1], NULL_TEXT);
                var line = text.indexOf('\n');
                width = Math.max(width, metrics.stringWidth((line < 0) ? text : text.substring(0, line)) + 16);
                if (width >= MAX_COLUMN_WIDTH) {
                    width = MAX_COLUMN_WIDTH;
                    break;
                }
            }
            columns.getColumn(i).setPreferredWidth(width);
        }
    }

    private void updateStatus() {
        var count = result.rowCount();
        var text = count + (result.more() ? "+" : "") + ((count == 1) ? " row" : " rows");
        text += " · " + millis(result.executed()) + " to run, " + millis(result.fetched()) + " to fetch";
        if (!result.warnings().isEmpty()) {
            text += " · " + result.warnings().size() + " warning" + ((result.warnings().size() == 1) ? "" : "s");
        }
        status.setText(text);
        status.setToolTipText(result.warnings().isEmpty() ? null : String.join("\n", result.warnings()));
        loadMore.setVisible(result.more());
        loadAll.setVisible(result.more());
        var editable = isEditable();
        addRow.setVisible(editable);
        deleteRows.setVisible(editable);
        var pending = pendingCount();
        submit.setVisible(editable);
        revert.setVisible(editable);
        submit.setEnabled(pending > 0);
        revert.setEnabled(pending > 0);
        editing.setText((pending > 0) ? pending + " change" + ((pending == 1) ? "" : "s") : "");
        editing.setForeground(Theme.color(Key.FILE_MODIFIED));
    }

    static String millis(Duration duration) {
        var nanos = duration.toNanos();
        if (nanos < 10_000_000L) {
            return String.format(Locale.ROOT, "%.1f ms", nanos / 1e6);
        }
        if (nanos < 10_000_000_000L) {
            return (nanos / 1_000_000L) + " ms";
        }
        return String.format(Locale.ROOT, "%.1f s", nanos / 1e9);
    }

    private void loadMore() {
        var limit = context.limit();
        actions.rerun(this, (limit <= 0) ? 0 : limit * 2);
    }

    private void applyFilter() {
        var text = filter.getText().strip();
        if (text.isEmpty()) {
            sorter.setRowFilter(null);
            return;
        }
        var pattern = Pattern.compile(Pattern.quote(text), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        sorter.setRowFilter(new RowFilter<>() {
            @Override
            public boolean include(Entry<? extends Model, ? extends Integer> entry) {
                var row = rows.get(entry.getIdentifier());
                for (var value : row.values) {
                    if (pattern.matcher(QueryResult.format(value, NULL_TEXT)).find()) {
                        return true;
                    }
                }
                return false;
            }
        });
    }

    // Editing

    int pendingCount() {
        var count = 0;
        for (var row : rows) {
            if (row.inserted() ? !row.deleted : (row.deleted || !row.changed.isEmpty())) {
                count++;
            }
        }
        return count;
    }

    private void addRow() {
        if (!isEditable()) {
            return;
        }
        rows.add(new Row(null, new Object[result.columns().size()]));
        model.fireTableRowsInserted(rows.size() - 1, rows.size() - 1);
        var view = table.convertRowIndexToView(rows.size() - 1);
        if (view >= 0) {
            table.changeSelection(view, 1, false, false);
            table.editCellAt(view, 1);
            table.requestFocusInWindow();
        }
        updateStatus();
    }

    private void deleteSelected() {
        if (!isEditable()) {
            return;
        }
        var selected = selectedModelRows();
        var removed = new ArrayList<Row>();
        for (var index : selected) {
            var row = rows.get(index);
            if (row.inserted()) {
                removed.add(row);
            } else {
                row.deleted = true;
            }
        }
        rows.removeAll(removed);
        model.fireTableDataChanged();
        updateStatus();
    }

    void revert() {
        if (table.isEditing()) {
            table.getCellEditor().cancelCellEditing();
        }
        rows.removeIf(Row::inserted);
        for (var row : rows) {
            row.deleted = false;
            for (var column : row.changed) {
                row.values[column] = row.original.get(column);
            }
            row.changed.clear();
        }
        model.fireTableDataChanged();
        updateStatus();
    }

    /**
     * The edits not submitted, as the statements that make them.
     */
    List<TableEdits.Change> changes() {
        if (!isEditable()) {
            return List.of();
        }
        var edits = new ArrayList<TableEdits.Edit>();
        for (var row : rows) {
            if (row.inserted()) {
                if (!row.deleted) {
                    var values = new LinkedHashMap<Integer, Object>();
                    for (var column : row.changed) {
                        values.put(column, row.values[column]);
                    }
                    edits.add(new TableEdits.Insert(values));
                }
            } else if (row.deleted) {
                edits.add(new TableEdits.Delete(row.original));
            } else if (!row.changed.isEmpty()) {
                var values = new LinkedHashMap<Integer, Object>();
                for (var column : row.changed) {
                    values.put(column, row.values[column]);
                }
                edits.add(new TableEdits.Update(row.original, values));
            }
        }
        return TableEdits.changes(target, edits, context.dialect());
    }

    private void submit() {
        if (table.isEditing()) {
            table.getCellEditor().stopCellEditing();
        }
        var changes = changes();
        if (!changes.isEmpty()) {
            actions.submit(this, changes);
        }
    }

    /**
     * The edits were made on the server, or not: on success the query runs again to show the rows as they are now
     * (keys and defaults the server filled in); on failure the edits are kept to be put right.
     */
    void submitted(boolean done) {
        if (done) {
            // The rows are as edited now, so nothing waits to be submitted while they are read again.
            rows.removeIf(row -> row.deleted);
            rows.replaceAll(row -> new Row(Arrays.asList(row.values.clone()), row.values));
            model.fireTableDataChanged();
            actions.rerun(this, context.limit());
        }
        updateStatus();
    }

    /**
     * Sets a cell to NULL, as an edit.
     */
    private void setNull() {
        if (!isEditable()) {
            return;
        }
        for (var viewRow : table.getSelectedRows()) {
            for (var viewColumn : table.getSelectedColumns()) {
                var column = table.convertColumnIndexToModel(viewColumn);
                if (column > 0) {
                    model.setValueAt(null, table.convertRowIndexToModel(viewRow), column);
                }
            }
        }
    }

    // Copying and viewing

    private List<Integer> selectedModelRows() {
        var selected = new ArrayList<Integer>();
        for (var viewRow : table.getSelectedRows()) {
            selected.add(table.convertRowIndexToModel(viewRow));
        }
        selected.sort(Comparator.naturalOrder());
        return selected;
    }

    /**
     * The result's columns selected, by index in the result, in the order shown; all when none is.
     */
    List<Integer> selectedColumns() {
        var chosen = new ArrayList<Integer>();
        for (var viewColumn : table.getSelectedColumns()) {
            var column = table.convertColumnIndexToModel(viewColumn);
            if (column > 0) {
                chosen.add(column - 1);
            }
        }
        if (chosen.isEmpty() || (chosen.size() == result.columns().size())) {
            return allColumns();
        }
        return chosen;
    }

    /**
     * Every column of the result, in the order shown.
     */
    List<Integer> allColumns() {
        var all = new ArrayList<Integer>();
        for (var viewColumn = 0; viewColumn < table.getColumnCount(); viewColumn++) {
            var column = table.convertColumnIndexToModel(viewColumn);
            if (column > 0) {
                all.add(column - 1);
            }
        }
        return all;
    }

    /**
     * The rows shown (filtered and sorted as shown), with their values now.
     */
    List<List<Object>> shownRows() {
        var shown = new ArrayList<List<Object>>();
        for (var viewRow = 0; viewRow < table.getRowCount(); viewRow++) {
            var row = rows.get(table.convertRowIndexToModel(viewRow));
            if (!row.deleted) {
                shown.add(Arrays.asList(row.values));
            }
        }
        return shown;
    }

    /**
     * The rows selected, in the order shown; empty when none is.
     */
    List<List<Object>> selectedRows() {
        var selected = new ArrayList<List<Object>>();
        for (var viewRow : table.getSelectedRows()) {
            selected.add(Arrays.asList(rows.get(table.convertRowIndexToModel(viewRow)).values));
        }
        return selected;
    }

    List<ResultColumn> columns() {
        return result.columns();
    }

    /**
     * Copies the selected cells as tab-separated text, or every row with the column names when nothing is selected.
     */
    void copySelection() {
        var settings = new ResultExport.Settings(ResultExport.Format.CSV, CsvFormat.TSV, null, context.dialect());
        String text;
        if (table.getSelectedRowCount() == 0) {
            text = ResultExport.text(settings, result.columns(), allColumns(), shownRows());
        } else {
            var noHeader = new CsvFormat("\t", "", CsvFormat.Quoting.NEVER, false, "\n", false, "", "UTF-8", false);
            var plain = new ResultExport.Settings(ResultExport.Format.CSV, noHeader, null, context.dialect());
            text = ResultExport.text(plain, result.columns(), selectedColumns(), selectedRows());
            if (text.endsWith("\n") && (table.getSelectedRowCount() == 1)) {
                text = text.substring(0, text.length() - 1);
            }
        }
        copy(text);
    }

    private void copyAs(ResultExport.Format format, CsvFormat csv) {
        var rowsChosen = (table.getSelectedRowCount() == 0) ? shownRows() : selectedRows();
        var columnsChosen = (table.getSelectedRowCount() == 0) ? allColumns() : selectedColumns();
        var settings = new ResultExport.Settings(format, csv, tableName(), context.dialect());
        copy(ResultExport.text(settings, result.columns(), columnsChosen, rowsChosen));
    }

    /**
     * The table the rows are taken to be from, for INSERT statements: the one edited, the one all columns come from,
     * else the grid's title.
     */
    String tableName() {
        if (target != null) {
            return (target.schema().isBlank() ? "" : target.schema() + ".") + target.table();
        }
        var tables = result.columns().stream().map(ResultColumn::table).filter(name -> !name.isBlank()).distinct().toList();
        return (tables.size() == 1) ? tables.getFirst() : "my_table";
    }

    private void copy(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        actions.showMessage("Copied " + text.lines().count() + " line" + ((text.lines().count() == 1) ? "" : "s"));
    }

    private void viewValue() {
        var viewRow = table.getSelectedRow();
        var viewColumn = table.getSelectedColumn();
        if ((viewRow < 0) || (viewColumn < 0)) {
            return;
        }
        var column = table.convertColumnIndexToModel(viewColumn);
        if (column == 0) {
            return;
        }
        var value = rows.get(table.convertRowIndexToModel(viewRow)).values[column - 1];
        var resultColumn = result.columns().get(column - 1);
        ValueViewer.show(this, resultColumn.label() + " · " + resultColumn.typeName(), value);
    }

    private void popup(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        var viewRow = table.rowAtPoint(event.getPoint());
        var viewColumn = table.columnAtPoint(event.getPoint());
        if ((viewRow >= 0) && !table.isCellSelected(viewRow, viewColumn)) {
            table.changeSelection(viewRow, viewColumn, false, false);
        }
        var menu = new JPopupMenu();
        menu.add(menuItem("Copy", this::copySelection));
        var copyAs = new JMenu("Copy as");
        copyAs.add(menuItem("CSV", () -> copyAs(ResultExport.Format.CSV, CsvFormat.CSV)));
        copyAs.add(menuItem("Tab-separated with column names", () -> copyAs(ResultExport.Format.CSV, CsvFormat.TSV)));
        copyAs.add(menuItem("JSON", () -> copyAs(ResultExport.Format.JSON, CsvFormat.CSV)));
        copyAs.add(menuItem("SQL INSERT statements", () -> copyAs(ResultExport.Format.SQL_INSERTS, CsvFormat.CSV)));
        copyAs.add(menuItem("Markdown table", () -> copyAs(ResultExport.Format.MARKDOWN, CsvFormat.CSV)));
        copyAs.add(menuItem("HTML table", () -> copyAs(ResultExport.Format.HTML, CsvFormat.CSV)));
        menu.add(copyAs);
        menu.add(menuItem("Copy Column Names", () -> {
            var names = selectedColumns().stream().map(i -> result.columns().get(i).label()).toList();
            copy(String.join(", ", names));
        }));
        menu.addSeparator();
        menu.add(menuItem("View Value…", this::viewValue));
        if (isEditable()) {
            menu.addSeparator();
            menu.add(menuItem("Set to NULL", this::setNull));
            menu.add(menuItem("Add Row", this::addRow));
            menu.add(menuItem("Delete Rows", this::deleteSelected));
            var submitItem = menuItem("Submit Changes", this::submit);
            submitItem.setEnabled(pendingCount() > 0);
            menu.add(submitItem);
            var revertItem = menuItem("Revert Changes", this::revert);
            revertItem.setEnabled(pendingCount() > 0);
            menu.add(revertItem);
        }
        menu.addSeparator();
        menu.add(menuItem("Export…", () -> actions.export(this)));
        menu.show(table, event.getX(), event.getY());
    }

    private static JMenuItem menuItem(String text, Runnable action) {
        var item = new JMenuItem(text);
        item.addActionListener(_ -> action.run());
        return item;
    }

    /**
     * The rows as the table shows them: the row's number, then its values.
     */
    private final class Model extends AbstractTableModel {

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return (result == null) ? 0 : result.columns().size() + 1;
        }

        @Override
        public String getColumnName(int column) {
            return (column == 0) ? "#" : result.columns().get(column - 1).label();
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return Object.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            return (column == 0) ? (Object) (row + 1) : rows.get(row).values[column - 1];
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return isEditable() && (column > 0) && !rows.get(row).deleted;
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int column) {
            var row = rows.get(rowIndex);
            var index = column - 1;
            var typed = (value instanceof String text) ? text : value;
            if ((typed instanceof String text) && !row.inserted() && text.equals(QueryResult.format(row.original.get(index), NULL_TEXT))) {
                return;
            }
            row.values[index] = typed;
            if (!row.inserted() && same(typed, row.original.get(index))) {
                row.changed.remove(index);
            } else {
                row.changed.add(index);
            }
            fireTableRowsUpdated(rowIndex, rowIndex);
            updateStatus();
        }

        private static boolean same(Object a, Object b) {
            return (a == null) ? (b == null) : (b != null) && QueryResult.format(a, "").equals(QueryResult.format(b, ""));
        }
    }

    /**
     * Draws values as the grid shows them, and marks what was changed, added or deleted.
     */
    private final class Renderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable grid,
                                                       Object value,
                                                       boolean selected,
                                                       boolean focused,
                                                       int viewRow,
                                                       int viewColumn) {
            var column = grid.convertColumnIndexToModel(viewColumn);
            var text = (column == 0) ? String.valueOf(value) : QueryResult.format(value, NULL_TEXT);
            var line = text.indexOf('\n');
            var shown = (line < 0) ? text : text.substring(0, line) + " …";
            super.getTableCellRendererComponent(grid, shown, selected, focused, viewRow, viewColumn);
            var row = rows.get(grid.convertRowIndexToModel(viewRow));
            var numeric = (column > 0) && result.columns().get(column - 1).isNumeric();
            setHorizontalAlignment(((column == 0) || numeric) ? SwingConstants.RIGHT : SwingConstants.LEFT);
            var font = grid.getFont();
            if ((column > 0) && (value == null)) {
                font = font.deriveFont(Font.ITALIC);
            }
            setFont(font);
            Color background = null;
            if (row.deleted) {
                background = Theme.color(Key.DELETED);
            } else if (row.inserted()) {
                background = Theme.color(Key.INSERTED);
            } else if ((column > 0) && row.changed.contains(column - 1)) {
                background = Theme.color(Key.MODIFIED);
            }
            if (!selected) {
                setBackground((background != null) ? background : grid.getBackground());
                setForeground(((column == 0) || (value == null)) ? Theme.hint() : grid.getForeground());
            }
            setToolTipText((column > 0) && (text.length() > 60 || (line >= 0)) ? tooltip(text) : null);
            setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
            return this;
        }

        private static String tooltip(String text) {
            var shown = (text.length() > 2000) ? text.substring(0, 2000) + "…" : text;
            return "<html><pre>" + HTML.escape(shown) + "</pre></html>";
        }
    }

    @Override
    public Dimension getMinimumSize() {
        return new Dimension(0, 0);
    }

    /**
     * The column heading's tooltip: the column's type and the table it comes from.
     */
    static String columnTip(ResultColumn column) {
        var text = column.typeName();
        if (!column.table().isBlank()) {
            text += " · " + column.table() + "." + column.name();
        }
        return text + (column.nullable() ? "" : " · not null");
    }
}
