package io.github.gaboron.spwsmtcfix;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Shutdown releases runtime resources; only disable/delete revokes the persistent repair. */
final class RegistrationLifetime implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private final ShellIdentityRegistration registration;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Thread shutdownHook;

    RegistrationLifetime(ShellIdentityRegistration registration) throws Exception {
        this.registration = registration;
        shutdownHook = new Thread(() -> {
            try { close(); }
            catch (Exception | LinkageError error) { LOG.log(Level.WARNING, "退出时撤回 SMTC 修复失败。", error); }
        }, "spw-smtc-fix-cleanup");
        shutdownHook.setContextClassLoader(ClassLoader.getPlatformClassLoader());
        try { Runtime.getRuntime().addShutdownHook(shutdownHook); }
        catch (RuntimeException error) {
            try { registration.revoke(); } catch (Exception rollback) { error.addSuppressed(rollback); }
            throw error;
        }
    }

    @Override public void close() throws Exception {
        if (!closed.compareAndSet(false, true)) return;
        try { Runtime.getRuntime().removeShutdownHook(shutdownHook); }
        catch (IllegalStateException ignored) { /* Shutdown is already running this same cleanup path. */ }
        finally { registration.close(); }
    }

    boolean isReleased() { return closed.get(); }

    void revoke() throws Exception {
        try { close(); } finally { registration.revoke(); }
    }
}
