package decaf4j.views;

import decaf4j.models.IdeSettings;
import decaf4j.models.IdeSettings.FontChoice;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

/**
 * Settings › Fonts: the family and size of the interface font, which menus, trees, lists, buttons and the rest of the
 * window are drawn in, and of the editor font, which the editor and the panes drawn like it are drawn in. The editor's
 * families are the monospaced ones, as the editor needs all letters to be as wide. Defaults puts back Roboto and
 * Roboto Mono, which come with decaf4j.
 *
 * <p>Each change is put in use at once, everywhere, so the dialog itself and the sample below show it; the dialog
 * keeps it or puts back what was in use.
 */
final class FontsPage extends JPanel {

    private final JComboBox<String> interfaceFamily = new JComboBox<>();
    private final JSpinner interfaceSize = sizeSpinner();
    private final JComboBox<String> editorFamily = new JComboBox<>();
    private final JSpinner editorSize = sizeSpinner();
    private final JButton defaults = new JButton("Defaults");
    private final Consumer<FontsPage> changed;

    /**
     * Whether the fields are being set by the page, not by the user.
     */
    private boolean updating;

    /**
     * A page showing the fonts given, that tells {@code changed} when the user chooses others; {@code sample} is drawn
     * in the editor font below the fields.
     */
    FontsPage(FontChoice interfaceFont, FontChoice editorFont, JComponent sample, Consumer<FontsPage> changed) {
        super(new BorderLayout());
        this.changed = changed;
        showFonts(interfaceFont, editorFont);
        interfaceFamily.addActionListener(_ -> edited());
        editorFamily.addActionListener(_ -> edited());
        interfaceSize.addChangeListener(_ -> edited());
        editorSize.addChangeListener(_ -> edited());
        defaults.addActionListener(_ -> {
            showFonts(IdeSettings.DEFAULT_INTERFACE_FONT, IdeSettings.DEFAULT_EDITOR_FONT);
            edited();
        });

        var form = new JPanel(new GridBagLayout());
        addRow(form, 0, new JLabel("Interface font:"), fields(interfaceFamily, interfaceSize));
        addRow(form, 1, new JLabel("Editor font:"), fields(editorFamily, editorSize));
        var hint = new JLabel("The editor lists monospaced fonts only. Roboto and Roboto Mono come with decaf4j.");
        Theme.follow(hint, () -> hint.setForeground(Theme.hint()));
        addRow(form, 2, null, line(hint));
        addRow(form, 3, null, line(defaults));
        var top = new JPanel(new BorderLayout());
        top.add(form, BorderLayout.WEST);

        setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        add(top, BorderLayout.NORTH);
        add(sample, BorderLayout.CENTER);
    }

    /**
     * The interface font chosen.
     */
    FontChoice interfaceFont() {
        return new FontChoice((String) interfaceFamily.getSelectedItem(), (Integer) interfaceSize.getValue());
    }

    /**
     * The editor font chosen.
     */
    FontChoice editorFont() {
        return new FontChoice((String) editorFamily.getSelectedItem(), (Integer) editorSize.getValue());
    }

    JComboBox<String> interfaceFamilyBox() {
        return interfaceFamily;
    }

    JSpinner interfaceSizeSpinner() {
        return interfaceSize;
    }

    JComboBox<String> editorFamilyBox() {
        return editorFamily;
    }

    JSpinner editorSizeSpinner() {
        return editorSize;
    }

    JButton defaultsButton() {
        return defaults;
    }

    /**
     * Shows fonts in the fields, without telling anyone.
     */
    void showFonts(FontChoice interfaceFont, FontChoice editorFont) {
        updating = true;
        try {
            interfaceFamily.setModel(families(Fonts.families(), interfaceFont.family()));
            editorFamily.setModel(families(Fonts.monospacedFamilies(), editorFont.family()));
            interfaceSize.setValue(interfaceFont.size());
            editorSize.setValue(editorFont.size());
        } finally {
            updating = false;
        }
    }

    private void edited() {
        if (!updating) {
            changed.accept(this);
        }
    }

    /**
     * The families to choose from, with the one chosen selected; added at the top when it is not one of them, as a
     * family that is not installed (which is drawn in the default one) or one the editor list leaves out.
     */
    private static DefaultComboBoxModel<String> families(List<String> available, String chosen) {
        var model = new DefaultComboBoxModel<String>();
        if (!available.contains(chosen)) {
            model.addElement(chosen);
        }
        model.addAll(available);
        model.setSelectedItem(chosen);
        return model;
    }

    private static JSpinner sizeSpinner() {
        var spinner = new JSpinner(new SpinnerNumberModel(12, FontChoice.MIN_SIZE, FontChoice.MAX_SIZE, 1));
        spinner.setEditor(new JSpinner.NumberEditor(spinner, "#"));
        return spinner;
    }

    /**
     * A family's combo box with its size beside it.
     */
    private static JPanel fields(JComboBox<String> family, JSpinner size) {
        family.setPrototypeDisplayValue("A rather long font family name");
        return line(family, size);
    }

    /**
     * Components side by side, each with the same gap before it, so the rows of the form line up.
     */
    private static JPanel line(JComponent... components) {
        var line = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        for (var component : components) {
            line.add(component);
        }
        return line;
    }

    /**
     * Adds a row to the form: a label, which may be null, and what it names, to the left of the column.
     */
    private static void addRow(JPanel form, int row, JLabel label, JComponent field) {
        if (label != null) {
            var labelPlace = new GridBagConstraints();
            labelPlace.gridx = 0;
            labelPlace.gridy = row;
            labelPlace.anchor = GridBagConstraints.WEST;
            labelPlace.insets = new Insets(4, 4, 4, 8);
            form.add(label, labelPlace);
        }
        var fieldPlace = new GridBagConstraints();
        fieldPlace.gridx = 1;
        fieldPlace.gridy = row;
        fieldPlace.anchor = GridBagConstraints.WEST;
        fieldPlace.insets = new Insets(4, 0, 4, 4);
        form.add(field, fieldPlace);
    }
}
