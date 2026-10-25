package io.github.gaboron.spwsmtcfix;

import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Only a confirmation callback may request a restart, including on first use. */
final class RestartNotifications implements AutoCloseable {
    @FunctionalInterface interface RestartRequest { void restart(BooleanSupplier active) throws Exception; }
    interface Confirmation extends AutoCloseable {
        void show(Runnable confirmed);
        void failed();
        @Override void close();
    }

    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private final RestartRequest restart;
    private final BooleanSupplier active;
    private final Confirmation confirmation;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "spw-smtc-fix-restart");
        thread.setDaemon(true);
        thread.setContextClassLoader(ClassLoader.getPlatformClassLoader());
        return thread;
    });

    RestartNotifications(SteamApplicationRestart restart, BooleanSupplier active) {
        this(restart::restart, active, new RestartConfirmation());
    }

    RestartNotifications(RestartRequest restart, BooleanSupplier active, Confirmation confirmation) {
        this.restart = restart;
        this.active = active;
        this.confirmation = confirmation;
    }

    void handle(RestartPolicy.Action action) {
        if (action != RestartPolicy.Action.PROMPT || !isActive()) return;
        confirmation.show(() -> {
            if (!isActive()) return;
            try { worker.execute(this::requestRestart); }
            catch (RejectedExecutionException error) {
                if (isActive()) LOG.log(Level.WARNING, "重启请求未能提交。", error);
            }
        });
    }

    private void requestRestart() {
        try { restart.restart(this::isActive); }
        catch (Exception | LinkageError error) {
            if (!isActive()) return;
            LOG.log(Level.WARNING, "重启未完成，当前进程已保留。", error);
            confirmation.failed();
        }
    }

    private boolean isActive() { return !closed.get() && active.getAsBoolean(); }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        worker.shutdownNow();
        confirmation.close();
    }
}
