package decaf4j.views;

import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JPopupMenu;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * A read-only table of records, one per row, with columns given as functions of a record. Double-click or Enter
 * activates a row; right-click selects it and shows a menu; a click on a heading sorts, where {@link #sortBy} lets it.
 */
final class RowTable<T> extends JTable {

    /**
     * A column: its heading, how to show a record in it, and its preferred width (0 to share what is left).
     */
    value record Column<T>(String name, Function<T, Object> value, int width) {
    }

    private final List<Column<T>> columns;
    private final Model model = new Model();
    private final Map<Integer, Comparator<T>> orders = new HashMap<>();
    private List<T> rows = List.of();

    /**
     * The order the user chose by a click on a heading, or null for the order the rows are given in.
     */
    private Comparator<T> order;
    private int sortedColumn = -1;
    private boolean descending;

    RowTable(List<Column<T>> columns) {
        this.columns = List.copyOf(columns);
        setModel(model);
        setFillsViewportHeight(true);
        setShowGrid(false);
        setRowHeight(getRowHeight() + 4);
        setIntercellSpacing(new Dimension(10, 0));
        getTableHeader().setReorderingAllowed(false);
        setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        for (var i = 0; i < columns.size(); i++) {
            var width = columns.get(i).width();
            if (width > 0) {
                getColumnModel().getColumn(i).setPreferredWidth(width);
                getColumnModel().getColumn(i).setMaxWidth(width * 3);
            }
        }
    }

    /**
     * Has a click on a column's heading sort the rows by it, the largest first, and another click turn them round.
     */
    void sortBy(int column, Comparator<T> order) {
        if (orders.isEmpty()) {
            getTableHeader().addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent event) {
                    sortByColumn(columnAtPoint(event.getPoint()));
                }
            });
        }
        orders.put(column, order);
    }

    private void sortByColumn(int column) {
        var chosen = orders.get(column);
        if (chosen == null) {
            return;
        }
        if (sortedColumn == column) {
            descending = !descending;
        } else {
            sortedColumn = column;
            descending = true;
        }
        order = descending ? chosen.reversed() : chosen;
        setRows(rows);
    }

    /**
     * Shows a column's values at the right, as numbers are.
     */
    void alignRight(int column) {
        var renderer = new DefaultTableCellRenderer();
        renderer.setHorizontalAlignment(SwingConstants.RIGHT);
        getColumnModel().getColumn(column).setCellRenderer(renderer);
    }

    void setRows(List<T> newRows) {
        var keep = selected();
        rows = (order == null) ? List.copyOf(newRows) : newRows.stream().sorted(order).toList();
        model.fireTableDataChanged();
        if (keep != null) {
            var index = rows.indexOf(keep);
            if (index >= 0) {
                setRowSelectionInterval(index, index);
            }
        }
    }

    List<T> rows() {
        return rows;
    }

    /**
     * The first selected record, or null.
     */
    T selected() {
        var row = getSelectedRow();
        return ((row >= 0) && (row < rows.size())) ? rows.get(row) : null;
    }

    /**
     * The selected records, top to bottom.
     */
    List<T> selectedAll() {
        var chosen = new ArrayList<T>();
        for (var row : getSelectedRows()) {
            if (row < rows.size()) {
                chosen.add(rows.get(row));
            }
        }
        return chosen;
    }

    /**
     * Has {@code keys} activate the selected row too, as Enter does, for a table whose rows open a diff: Ctrl+D, IntelliJ's
     * Show Diff. Call after {@link #onActivate}.
     */
    void activateAlsoOn(String keys) {
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(keys), "decaf4j.activate");
    }

    void onActivate(Consumer<T> action) {
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if ((event.getClickCount() == 2) && (selected() != null)) {
                    action.accept(selected());
                }
            }
        });
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ENTER"), "decaf4j.activate");
        getActionMap().put("decaf4j.activate", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                if (selected() != null) {
                    action.accept(selected());
                }
            }
        });
    }

    /**
     * Shows a menu on right-click, built when needed so it reflects the selection; the row clicked is selected first
     * unless it already is.
     */
    void onMenu(Supplier<JPopupMenu> menu) {
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                show(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                show(event);
            }

            private void show(MouseEvent event) {
                if (!event.isPopupTrigger()) {
                    return;
                }
                var row = rowAtPoint(event.getPoint());
                if ((row >= 0) && !isRowSelected(row)) {
                    setRowSelectionInterval(row, row);
                }
                if (selected() != null) {
                    menu.get().show(RowTable.this, event.getX(), event.getY());
                }
            }
        });
    }

    private final class Model extends AbstractTableModel {

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return columns.size();
        }

        @Override
        public String getColumnName(int column) {
            return columns.get(column).name();
        }

        @Override
        public Object getValueAt(int row, int column) {
            var value = columns.get(column).value().apply(rows.get(row));
            return (value == null) ? "" : value;
        }
    }
}
