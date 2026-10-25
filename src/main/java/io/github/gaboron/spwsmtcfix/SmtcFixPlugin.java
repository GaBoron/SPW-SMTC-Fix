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

    public SmtcFixPlugin(PluginContext context) { super(context); }

    @Override public synchronized void start() {
        if (lifetime != null && !lifetime.isReleased()) return;
        if (getPluginContext().getSpwChannel() != Channel.Steam
                || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            LOG.info("仅适用于 Windows 上的 Steam 版，当前环境无需修复。");
            return;
        }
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
            if (restartNotifications != null) restartNotifications.close();
            restartNotifications = null;
            if (lifetime != null) {
                try { lifetime.revoke(); } catch (Exception rollback) { error.addSuppressed(rollback); }
                lifetime = null;
            }
            if (stateSubscription != null) stateSubscription.close();
            stateSubscription = null;
            LOG.log(Level.WARNING, "SMTC 身份修复未完成，原有播放控制继续由椒盐处理。", error);
        }
    }

    @Override public synchronized void stop() {
        if (restartNotifications != null) restartNotifications.close();
        restartNotifications = null;
        if (lifetime == null) return;
        try { lifetime.close(); }
        catch (Exception error) { LOG.log(Level.WARNING, "释放 SMTC 运行资源未完成，持久修复保持不变。", error); }
    }

    private synchronized void revoke() {
        if (restartNotifications != null) restartNotifications.close();
        restartNotifications = null;
        try {
            if (lifetime != null) lifetime.revoke();
            else if (getPluginContext().getSpwChannel() == Channel.Steam
                    && System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
                ShellIdentityRegistration.revokePersisted();
            }
        } catch (Exception error) { LOG.log(Level.WARNING, "撤回 SMTC 身份修复未完成，已保留自动恢复记录。", error); }
        finally {
            if (stateSubscription != null) stateSubscription.close();
            stateSubscription = null;
            lifetime = null;
        }
    }

    @Override public void delete() { revoke(); }
}
