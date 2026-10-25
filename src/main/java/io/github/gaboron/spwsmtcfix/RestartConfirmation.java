package io.github.gaboron.spwsmtcfix;

import java.awt.EventQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JDialog;
import javax.swing.JOptionPane;

/** Own the restart dialog so disabling or removing the plugin also dismisses it. */
final class RestartConfirmation implements RestartNotifications.Confirmation {
    private final AtomicBoolean closed = new AtomicBoolean();
    private JDialog dialog; // Accessed only on the AWT event thread.

    @Override public void show(Runnable confirmed) {
        display("SMTC 的应用名称和图标关联已修复。\n重启椒盐后，Windows 媒体控制卡片可重新读取这些信息。",
                "SPW SMTC Fix · 需要重启", new String[]{"立即重启", "稍后"}, confirmed);
    }

    @Override public void failed() {
        display("SMTC 修复已完成，但未能完成重启。\n请完整退出椒盐，再从 Steam 重新打开。",
                "SPW SMTC Fix", new String[]{"确定"}, null);
    }

    private void display(String message, String title, String[] options, Runnable confirmed) {
        EventQueue.invokeLater(() -> {
            if (closed.get() || dialog != null) return;
            var pane = new JOptionPane(message, JOptionPane.INFORMATION_MESSAGE, JOptionPane.DEFAULT_OPTION,
                    null, options, options[options.length - 1]);
            var current = pane.createDialog(null, title);
            dialog = current;
            try { if (!closed.get()) current.setVisible(true); }
            finally { current.dispose(); dialog = null; }
            if (!closed.get() && confirmed != null && options[0].equals(pane.getValue())) confirmed.run();
        });
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        EventQueue.invokeLater(() -> { if (dialog != null) dialog.dispose(); });
    }
}
