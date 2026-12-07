package com.kavach.desktop;

import com.kavach.desktop.ProfileSelection.Choice;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.net.URL;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The profile picker: a small native-looking Swing dialog listing the profiles with Open,
 * New profile... and Cancel. Thin on purpose: the decisions live in {@link ProfileSelection},
 * which is tested with a fake chooser (CI has no display).
 */
public final class ProfilePicker {

    private static final String TITLE = "Kavach - choose a profile";

    private ProfilePicker() {
    }

    /** Shows the picker and blocks until the user decides; Cancel on any UI failure. */
    public static Choice choose(Profiles profiles) {
        AtomicReference<Choice> result = new AtomicReference<>(new Choice.Cancel());
        try {
            SwingUtilities.invokeAndWait(() -> result.set(show(profiles)));
        } catch (Exception | LinkageError e) {
            return new Choice.Cancel();
        }
        return result.get();
    }

    /** Shows a start-up error to the user (Kavach.exe has no console). Never throws. */
    public static void showError(String message) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                lookAndFeel();
                JOptionPane.showMessageDialog(null, message, "Kavach", JOptionPane.ERROR_MESSAGE);
            });
        } catch (Exception | LinkageError ignored) {
            // The message is already in the log file.
        }
    }

    private static Choice show(Profiles profiles) {
        lookAndFeel();
        AtomicReference<Choice> result = new AtomicReference<>(new Choice.Cancel());

        JDialog dialog = new JDialog((java.awt.Frame) null, TITLE, true);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        URL icon = ProfilePicker.class.getResource("/tray-icon.png");
        if (icon != null) {
            Image image = Toolkit.getDefaultToolkit().getImage(icon);
            dialog.setIconImage(image);
        }

        DefaultListModel<String> model = new DefaultListModel<>();
        profiles.list().forEach(model::addElement);
        JList<String> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        if (!model.isEmpty()) {
            list.setSelectedIndex(0);
        }

        JButton open = new JButton("Open");
        JButton create = new JButton("New profile...");
        JButton cancel = new JButton("Cancel");
        open.setEnabled(!model.isEmpty());

        Runnable openSelected = () -> {
            String name = list.getSelectedValue();
            if (name != null) {
                result.set(new Choice.Open(name));
                dialog.dispose();
            }
        };
        open.addActionListener(e -> openSelected.run());
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    openSelected.run();
                }
            }
        });
        create.addActionListener(e -> {
            String name = askNewName(dialog, profiles);
            if (name != null) {
                result.set(new Choice.New(name));
                dialog.dispose();
            }
        });
        cancel.addActionListener(e -> dialog.dispose());

        String prompt = model.isEmpty()
                ? "There are no profiles yet. Create one to start."
                : "Which vault do you want to open?";
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(create);
        buttons.add(open);
        buttons.add(cancel);
        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        content.add(new JLabel(prompt), BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(list);
        scroll.setPreferredSize(new java.awt.Dimension(320, 160));
        content.add(scroll, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        if (!model.isEmpty()) {
            dialog.getRootPane().setDefaultButton(open);
        }
        dialog.pack();
        dialog.setLocationRelativeTo(null);
        dialog.setAlwaysOnTop(true);
        dialog.setVisible(true);
        return result.get();
    }

    /** Asks for a name until it is valid and unused; null when the user cancels. */
    private static String askNewName(JDialog parent, Profiles profiles) {
        String message = "Name for the new profile:";
        while (true) {
            Object input = JOptionPane.showInputDialog(parent, message, "New profile",
                    JOptionPane.PLAIN_MESSAGE, null, null, null);
            if (input == null) {
                return null;
            }
            String name = input.toString().trim();
            String problem = Profiles.nameProblem(name);
            if (problem == null && profiles.find(name).isPresent()) {
                problem = "A profile named \"" + profiles.find(name).get()
                        + "\" already exists (names are not case sensitive).";
            }
            if (problem == null) {
                return name;
            }
            message = problem + "\n\nName for the new profile:";
        }
    }

    private static void lookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // The default look is fine.
        }
    }
}
