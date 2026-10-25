package io.github.gaboron.spwsmtcfix;

import java.awt.EventQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.JOptionPane;

/** Restart once on first use; later repairs ask the user after repair has already finished. */
final class RestartNotifications implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private final SteamApplicationRestart restart;
    private final BooleanSupplier active;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "spw-smtc-fix-restart");
        thread.setDaemon(true);
        thread.setContextClassLoader(ClassLoader.getPlatformClassLoader());
        return thread;
    });

    RestartNotifications(SteamApplicationRestart restart, BooleanSupplier active) { this.restart = restart; this.active = active; }

    void handle(RestartPolicy.Action action) {
        if (action == RestartPolicy.Action.AUTOMATIC) worker.schedule(this::requestRestart, 1500, TimeUnit.MILLISECONDS);
        else if (action == RestartPolicy.Action.PROMPT) EventQueue.invokeLater(() -> {
            if (!isActive()) return;
            int result = JOptionPane.showOptionDialog(null,
                    "SMTC 的应用名称和图标关联已自动修复。\n重启椒盐后，Windows 媒体控制卡片即可重新读取这些信息。",
                    "SPW SMTC Fix · 需要重启", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
                    null, new String[]{"立即重启", "稍后"}, "稍后");
            if (result == 0 && isActive()) worker.execute(this::requestRestart);
        });
    }

    private void requestRestart() {
        try { restart.restart(this::isActive); }
        catch (Exception error) {
            if (!isActive()) return;
            LOG.log(Level.WARNING, "自动重启未完成，当前进程已保留。", error);
            EventQueue.invokeLater(() -> {
                if (isActive()) JOptionPane.showMessageDialog(null,
                        "SMTC 修复已完成，但未能自动重启。\n请完整退出椒盐，再从 Steam 重新打开。",
                        "SPW SMTC Fix", JOptionPane.INFORMATION_MESSAGE);
            });
        }
    }

    private boolean isActive() { return !closed.get() && active.getAsBoolean(); }
    @Override public void close() { closed.set(true); worker.shutdownNow(); }
}
