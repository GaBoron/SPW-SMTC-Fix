package io.github.gaboron.spwsmtcfix;

import org.pf4j.Plugin;
import org.pf4j.PluginClassLoader;
import org.pf4j.PluginManager;
import org.pf4j.PluginState;
import org.pf4j.PluginStateEvent;
import org.pf4j.PluginStateListener;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Observe the actual disabled state, which is different from SPW's ordinary shutdown stop. */
final class PluginStateSubscription implements AutoCloseable, PluginStateListener {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private final PluginManager manager;
    private final String pluginId;
    private volatile Runnable disabled;
    private volatile boolean closed;

    PluginStateSubscription(PluginManager manager, String pluginId, Runnable disabled) {
        this.manager = manager;
        this.pluginId = pluginId;
        this.disabled = disabled;
        manager.addPluginStateListener(this);
    }

    static PluginManager managerFor(Plugin plugin) throws ReflectiveOperationException {
        if (plugin.getWrapper() != null) return plugin.getWrapper().getPluginManager();
        // dev23 constructs SpwPlugin with PluginContext, so Plugin.wrapper is unset.
        // Read PF4J's stable loader reference instead of depending on obfuscated SPW fields.
        if (plugin.getClass().getClassLoader() instanceof PluginClassLoader loader) {
            var field = PluginClassLoader.class.getDeclaredField("pluginManager");
            if (!field.trySetAccessible()) throw new IllegalStateException("无法监听插件禁用状态");
            return (PluginManager) field.get(loader);
        }
        throw new IllegalStateException("当前插件加载器不支持禁用状态监听，未修改系统身份");
    }

    @Override public void pluginStateChanged(PluginStateEvent event) {
        if (closed) return;
        if (!event.getPlugin().getPluginId().equals(pluginId)) return;
        if (event.getPluginState() == PluginState.DISABLED) {
            var action = disabled;
            try { if (action != null) action.run(); } finally { close(); }
        } else if (event.getPluginState() == PluginState.UNLOADED) close();
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        disabled = null;
        // PF4J dispatches under the manager monitor while iterating an ArrayList.
        // A different thread must acquire that monitor after dispatch returns.
        var removal = new Thread(() -> {
            try {
                synchronized (manager) { manager.removePluginStateListener(this); }
            } catch (Exception | LinkageError error) {
                LOG.log(Level.WARNING, "取消插件状态监听未完成。", error);
            }
        }, "spw-smtc-fix-listener-release");
        removal.setDaemon(true);
        removal.setContextClassLoader(ClassLoader.getPlatformClassLoader());
        removal.start();
    }
}
