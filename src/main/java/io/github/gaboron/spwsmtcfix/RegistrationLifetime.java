package io.github.gaboron.spwsmtcfix;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One cleanup path shared by plugin stop/delete and a normal JVM shutdown. */
final class RegistrationLifetime implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private final AutoCloseable registration;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Thread shutdownHook;

    RegistrationLifetime(AutoCloseable registration) throws Exception {
        this.registration = registration;
        shutdownHook = new Thread(() -> {
            try { close(); }
            catch (Exception | LinkageError error) { LOG.log(Level.WARNING, "退出时撤回 SMTC 修复失败。", error); }
        }, "spw-smtc-fix-cleanup");
        shutdownHook.setContextClassLoader(ClassLoader.getPlatformClassLoader());
        try { Runtime.getRuntime().addShutdownHook(shutdownHook); }
        catch (RuntimeException error) {
            try { registration.close(); } catch (Exception rollback) { error.addSuppressed(rollback); }
            throw error;
        }
    }

    @Override public void close() throws Exception {
        if (!closed.compareAndSet(false, true)) return;
        try { Runtime.getRuntime().removeShutdownHook(shutdownHook); }
        catch (IllegalStateException ignored) { /* Shutdown is already running this same cleanup path. */ }
        finally { registration.close(); }
    }
}
