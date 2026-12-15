package decaf4j.views;

import decaf4j.format.JavaFormatter;
import decaf4j.models.JavaCodeStyle;
import decaf4j.models.JavaCodeStyle.Choice;
import decaf4j.models.JavaCodeStyle.Flag;
import decaf4j.models.JavaCodeStyle.Range;
import decaf4j.models.JavaCodeStyle.Section;
import decaf4j.models.JavaCodeStyle.Setting;
import decaf4j.models.Pos;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

/**
 * Settings › Code Style: how Reformat Code lays Java out, as IntelliJ IDEA's Java code style does, on a tab for each of
 * tabs and indents, spaces, wrapping and braces, and blank lines, each setting with a check box, a number or a choice.
 * A sample of untidy code on the right is reformatted with the settings as they are changed.
 */
final class CodeStylePage extends JPanel {

    /**
     * The sample: untidy code with something of every kind the settings change.
     */
    static final String SAMPLE = """
        package sample;

        import java.util.List;
        import java.util.Map;
        @SuppressWarnings("unused")
        public class Sample  extends Object implements Runnable{
        private int count=1,limit = 2;
        private static final String NAME="sample";
        private final int[] values={1,2,3};
        public void run(){
        if(count>0){count++;}else if (limit<0)
        {
        limit--;}
        else{ System.out.println( "count: "+count ); }
        for(int i=0;i<10;i++){count+=i*2;}
        while(count>limit) {count--;}
        do{count--;}while(count>0);
        switch(count){
        case 1: count=2; break;
        case 2 -> count = 3;
        default: break;
        }
        try{ count=compute(1,2,3); }catch(RuntimeException e){throw e;}finally{limit=0;}
        Runnable task=()->{System.out.println();};
        var label = count>0?"positive":"negative";
        List<Map<String,Integer>> rows=List.of();
        register(NAME, "a long argument that makes the line long", count, limit, values.length, label, rows, task);
          }
            int compute(int first,int second,int third){return first+second*third;}
        @Override public String toString(){return NAME;}
          private void register(String name, String description, int count, int limit, int length, String label, Object rows, Runnable task) {
          }
          enum Kind{SMALL,LARGE;int size(){return ordinal();}}
        }
        """;

    private final Map<Setting, JComponent> controls = new EnumMap<>(Setting.class);
    private final EditorTab preview;
    private final JLabel status = new JLabel(" ");
    private final AtomicInteger generation = new AtomicInteger();
    private JavaCodeStyle style;

    /**
     * The generation of the style the preview shows; read on the event thread only.
     */
    private int shown = -1;

    /**
     * Whether the controls are being set by the page, not by the user.
     */
    private boolean updating;

    CodeStylePage(JavaCodeStyle style, EditorTab preview) {
        super(new BorderLayout());
        this.style = style;
        this.preview = preview;
        preview.editor().setEditable(false);
        var tabs = new JTabbedPane();
        for (var section : Section.values()) {
            tabs.addTab(section.label(), new JScrollPane(sectionPanel(section)));
        }
        var defaults = new JButton("Defaults");
        defaults.addActionListener(_ -> {
            setStyle(JavaCodeStyle.DEFAULT);
            refresh();
        });
        var left = new JPanel(new BorderLayout());
        left.add(tabs, BorderLayout.CENTER);
        var bottom = new JPanel(new FlowLayout(FlowLayout.LEFT));
        bottom.add(defaults);
        left.add(bottom, BorderLayout.SOUTH);
        var right = new JPanel(new BorderLayout());
        Theme.follow(status, () -> status.setForeground(Theme.hint()));
        status.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        right.add(preview, BorderLayout.CENTER);
        right.add(status, BorderLayout.SOUTH);
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.45);
        split.setBorder(null);
        setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        add(split, BorderLayout.CENTER);
        setStyle(style);
        refresh();
    }

    /**
     * The style as the page has it.
     */
    JavaCodeStyle style() {
        return style;
    }

    /**
     * Shows a style in the controls.
     */
    void setStyle(JavaCodeStyle shown) {
        style = shown;
        updating = true;
        try {
            for (var entry : controls.entrySet()) {
                var value = shown.value(entry.getKey());
                switch (entry.getValue()) {
                    case JCheckBox box -> box.setSelected((Boolean) value);
                    case JSpinner spinner -> spinner.setValue(value);
                    case JComboBox<?> box -> box.setSelectedItem(value);
                    default -> {
                    }
                }
            }
        } finally {
            updating = false;
        }
    }

    /**
     * The control of a setting, for tests.
     */
    JComponent control(Setting setting) {
        return controls.get(setting);
    }

    /**
     * The sample as the preview shows it.
     */
    String previewText() {
        return preview.document().text();
    }

    /**
     * Whether the preview shows the style as the page has it, rather than still working it out.
     */
    boolean previewDone() {
        return generation.get() == shown;
    }

    private JPanel sectionPanel(Section section) {
        var panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        var row = 0;
        String group = null;
        for (var setting : Setting.values()) {
            if (setting.section() != section) {
                continue;
            }
            if (!setting.group().equals(group)) {
                group = setting.group();
                var title = new JLabel(group);
                title.setFont(title.getFont().deriveFont(Font.BOLD));
                panel.add(title, constraints(0, row++, 2, (row > 1) ? 10 : 0, 0));
            }
            var control = control(setting, setting.kind());
            controls.put(setting, control);
            if (control instanceof JCheckBox) {
                panel.add(control, constraints(0, row++, 2, 0, 12));
            } else {
                panel.add(new JLabel(setting.label() + ":"), constraints(0, row, 1, 0, 16));
                panel.add(control, constraints(1, row++, 1, 0, 8));
            }
        }
        var filler = constraints(0, row, 2, 0, 0);
        filler.weighty = 1;
        panel.add(new JPanel(), filler);
        return panel;
    }

    private JComponent control(Setting setting, JavaCodeStyle.Kind kind) {
        return switch (kind) {
            case Flag _ -> {
                var box = new JCheckBox(setting.label());
                box.addActionListener(_ -> edited(setting, box.isSelected()));
                yield box;
            }
            case Range(var min, var max) -> {
                var spinner = new JSpinner(new SpinnerNumberModel((int) (Integer) setting.defaultValue(), min, max, 1));
                spinner.addChangeListener(_ -> edited(setting, spinner.getValue()));
                yield spinner;
            }
            case Choice(var options) -> {
                var box = new JComboBox<Object>(options.toArray());
                box.addActionListener(_ -> edited(setting, box.getSelectedItem()));
                yield box;
            }
        };
    }

    private static GridBagConstraints constraints(int x, int y, int width, int top, int left) {
        var constraints = new GridBagConstraints();
        constraints.gridx = x;
        constraints.gridy = y;
        constraints.gridwidth = width;
        constraints.anchor = GridBagConstraints.WEST;
        constraints.weightx = (x == 1) ? 1 : 0;
        constraints.insets = new Insets(top + 2, left, 2, 4);
        return constraints;
    }

    private void edited(Setting setting, Object value) {
        if (updating) {
            return;
        }
        style = style.with(setting, value);
        refresh();
    }

    /**
     * Reformats the sample with the style as it is, in the background, and shows it unless the style changed again.
     */
    private void refresh() {
        var asked = generation.incrementAndGet();
        var wanted = style;
        Thread.ofVirtual().name("code-style-preview").start(() -> {
            String text;
            String problem = null;
            try {
                text = JavaFormatter.format(SAMPLE, wanted).text();
            } catch (JavaFormatter.FormatException | RuntimeException e) {
                text = SAMPLE;
                problem = "Cannot reformat the sample: " + e.getMessage();
            }
            var formatted = text;
            var note = problem;
            SwingUtilities.invokeLater(() -> {
                if (generation.get() != asked) {
                    return;
                }
                var document = preview.document();
                document.replace(new Pos(0, 0), document.end(), formatted, document.end());
                preview.editor().moveCaretTo(new Pos(0, 0));
                status.setText((note == null) ? "The sample reformatted with these settings" : note);
                shown = asked;
            });
        });
    }
}
