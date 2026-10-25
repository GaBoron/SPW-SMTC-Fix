package io.github.gaboron.spwsmtcfix;

import com.xuncorp.spw.workshop.api.Channel;
import com.xuncorp.spw.workshop.api.PluginContext;
import com.xuncorp.spw.workshop.api.SpwPlugin;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class SmtcFixPlugin extends SpwPlugin {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private RegistrationLifetime lifetime;
    private PluginStateSubscription stateSubscription;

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
            lifetime = new RegistrationLifetime(ShellIdentityRegistration.install(host));
            if (stateSubscription != null) stateSubscription.close();
            stateSubscription = new PluginStateSubscription(manager, getPluginContext().getPluginId(), this::revoke);
            LOG.info("已补全 SMTC 应用身份：" + host.appId()
                    + "。若系统仍显示旧信息，请完整退出并重新启动椒盐。");
        } catch (Exception | LinkageError error) {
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
        if (lifetime == null) return;
        try { lifetime.close(); }
        catch (Exception error) { LOG.log(Level.WARNING, "撤回身份修复未完成，下次启用时将重试恢复。", error); }
    }

    private synchronized void revoke() {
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
