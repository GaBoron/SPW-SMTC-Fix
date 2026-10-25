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

    public SmtcFixPlugin(PluginContext context) { super(context); }

    @Override public synchronized void start() {
        if (lifetime != null) return;
        if (getPluginContext().getSpwChannel() != Channel.Steam
                || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            LOG.info("仅适用于 Windows 上的 Steam 版，当前环境无需修复。");
            return;
        }
        try {
            var host = HostApplication.current();
            lifetime = new RegistrationLifetime(ShellIdentityRegistration.install(host));
            LOG.info("已补全 SMTC 应用身份：" + host.appId()
                    + "。若系统仍显示旧信息，请完整退出并重新启动椒盐。");
        } catch (Exception | LinkageError error) {
            LOG.log(Level.WARNING, "SMTC 身份修复未完成，原有播放控制继续由椒盐处理。", error);
        }
    }

    @Override public synchronized void stop() {
        if (lifetime == null) return;
        try { lifetime.close(); }
        catch (Exception error) { LOG.log(Level.WARNING, "撤回身份修复未完成，下次启用时将重试恢复。", error); }
        finally { lifetime = null; }
    }

    @Override public void delete() { stop(); }
}
