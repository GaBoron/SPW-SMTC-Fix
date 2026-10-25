package io.github.gaboron.spwsmtcfix;

import com.xuncorp.spw.workshop.api.Channel;
import com.xuncorp.spw.workshop.api.PluginContext;
import com.xuncorp.spw.workshop.api.SpwPlugin;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class SmtcFixPlugin extends SpwPlugin {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private volatile RegistrationLifetime lifetime;
    private PluginStateSubscription stateSubscription;
    private RestartNotifications restartNotifications;
    private final boolean cleanupPrepared;

    public SmtcFixPlugin(PluginContext context) {
        super(context);
        cleanupPrepared = isSupported() && CleanupClassPreloader.prepare(getClass().getClassLoader());
    }

    private boolean isSupported() {
        return getPluginContext().getSpwChannel() == Channel.Steam
                && System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    @Override public synchronized void start() {
        if (lifetime != null && !lifetime.isReleased()) return;
        if (!isSupported()) {
            LOG.info("仅适用于 Windows 上的 Steam 版，当前环境无需修复。");
            return;
        }
        if (!cleanupPrepared) return;
        try {
            var host = HostApplication.current();
            var manager = PluginStateSubscription.managerFor(this);
            var registration = ShellIdentityRegistration.install(host);
            lifetime = new RegistrationLifetime(registration);
            if (stateSubscription != null) stateSubscription.close();
            stateSubscription = new PluginStateSubscription(manager, getPluginContext().getPluginId(), this::revoke);
            restartNotifications = new RestartNotifications(new SteamApplicationRestart(registration.stateDirectory(), host.executable()),
                    () -> lifetime != null && !lifetime.isReleased());
            String processKey = ProcessHandle.current().pid() + ":" + ProcessHandle.current().info().startInstant().orElseThrow();
            var action = new RestartPolicy(registration.stateDirectory()).afterCheck(registration.changedThisRun(), processKey);
            restartNotifications.handle(action);
            LOG.info(action == RestartPolicy.Action.AUTOMATIC ? "首次身份修复完成，准备通过 Steam 自动重启一次。"
                    : registration.changedThisRun() ? "身份修复完成，将提示用户重启椒盐。" : "身份校验通过，复用现有修复。");
        } catch (Exception | LinkageError error) {
            if (restartNotifications != null) runCleanup("关闭重启提示", restartNotifications::close);
            restartNotifications = null;
            if (lifetime != null) {
                try { lifetime.revoke(); } catch (Exception | LinkageError rollback) { if (rollback != error) error.addSuppressed(rollback); }
                lifetime = null;
            }
            if (stateSubscription != null) runCleanup("取消插件状态监听", stateSubscription::close);
            stateSubscription = null;
            LOG.log(Level.WARNING, "SMTC 身份修复未完成，原有播放控制继续由椒盐处理。", error);
        }
    }

    @Override public synchronized void stop() {
        if (!cleanupPrepared) return;
        if (restartNotifications != null) runCleanup("关闭重启提示", restartNotifications::close);
        restartNotifications = null;
        if (lifetime == null) return;
        runCleanup("释放 SMTC 运行资源，保留持久修复", lifetime::close);
    }

    private synchronized void revoke() {
        if (!cleanupPrepared) return;
        stop();
        runCleanup("撤回 SMTC 身份修复，保留失败时的恢复记录", () -> {
            if (lifetime != null) lifetime.revoke();
            else ShellIdentityRegistration.revokePersisted();
        });
        if (stateSubscription != null) runCleanup("取消插件状态监听", stateSubscription::close);
        stateSubscription = null;
        lifetime = null;
    }

    private static void runCleanup(String action, CleanupAction cleanup) {
        try { cleanup.run(); }
        catch (Exception | LinkageError error) { LOG.log(Level.WARNING, action + "未完成。", error); }
    }

    @FunctionalInterface interface CleanupAction { void run() throws Exception; }

    @Override public void delete() {
        try { revoke(); }
        catch (Exception | LinkageError error) { LOG.log(Level.WARNING, "删除清理未完成，已保留恢复记录。", error); }
    }
}
