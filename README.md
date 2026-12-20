# SPW SMTC Fix

> [!CAUTION]
> **独立插件已停止维护，SMTC 修复已并入 [Salt Enhancement](https://github.com/GaBoron/Salt-Enhancement#windows-媒体控制)。**
>
> 请勿同时启用两个插件的 SMTC 修复。此仓库及历史安装包仅供存档，后续更新和[问题反馈](https://github.com/GaBoron/Salt-Enhancement/issues)请前往新仓库。

## 如何迁移

1. 在椒盐的「设置 → 创意工坊」中停用 SPW SMTC Fix，完全退出并重新打开椒盐。若停用时出现报错，也请先重启椒盐。
2. **保留 `%LOCALAPPDATA%\spw-smtc-fix`**。其中的恢复记录和快捷方式备份可供 Salt Enhancement 继续使用。
3. 按[新插件的安装说明](https://github.com/GaBoron/Salt-Enhancement#安装)启用 Salt Enhancement，在插件配置的「Windows 媒体控制」中打开「修复 SMTC 应用名称和图标」。按提示重启后播放一首歌，检查媒体卡片。

## 关于独立版

SPW SMTC Fix 为 Steam 版 Salt Player for Windows 在 Windows 媒体控制中显示「未知应用」或缺少图标的问题提供非官方修复。微软商店版无需使用。原问题记录见 [Moriafly/SaltPlayerSource #1419](https://github.com/Moriafly/SaltPlayerSource/issues/1419)。

<p align="center">
  <img src="assets/workshop-cover.jpg" width="640" height="640" alt="SPW SMTC Fix：修复前后应用名称和图标对比">
</p>

## 独立版的修复方式与撤回

Steam 版的未打包媒体会话可能使用 `Salt Player for Windows.exe` 作为应用 ID，而开始菜单中的 Steam 链接使用 `steam://rungameid/3009140`，两者不能直接匹配。插件读取宿主显式应用 ID；没有显式 ID 时使用宿主可执行文件名，为这个 ID 补全：

- 当前用户 `Software\Classes\AppUserModelId\<应用 ID>` 下的 `DisplayName`、`IconUri`；图标引用当前椒盐安装目录内的原版 `app/resources/icon.ico`。
- 检查当前用户和所有用户的开始菜单，为已有 SPW `.lnk` 绑定同一媒体会话 ID，保留其名称和播放器启动参数。修复使用的入口必须指向实际的 `Salt Player for Windows.exe`；仅把同一 ID 写到指向 `Steam.exe` 的入口，不能正确关联播放器进程。
- Steam `.url` 入口不支持写入这个身份属性，启用期间会备份原文件，并在原位置替换为同名、直接指向 Steam 版 SPW 程序的 `.lnk`。已有 Steam 启动器 `.lnk` 也会在备份后调整目标。开始菜单保留一个可见入口，停用后还原原入口。
- 没有已有入口时，才临时创建 `SPW SMTC Fix/Salt Player for Windows.lnk`。已有入口必须可写，权限不足时保留原文件并报告失败。

不需要管理员权限，不替换安装目录文件，不另建媒体会话，不修改进程应用 ID，也不申请类转换权限。Windows 可能缓存旧的媒体卡片，因此首次启用及后续启动检测到失效时，插件会先完成修复，再弹窗提示“立即重启”或“稍后”。只有选择“立即重启”才会重启；关闭弹窗与选择“稍后”均保留当前进程。检查正常时不弹窗、不重启。

**正常退出椒盐会保留修复。** 下次启动会复用完整的应用身份和快捷方式。若入口已被其他程序修改，插件会保留现有文件和恢复记录，请检查椒盐日志后再处理。

在创意工坊中停用或删除独立插件时，插件会尝试恢复原注册值和开始菜单入口，并清理自行创建的临时快捷方式。任务栏上已固定的图标可能需要重新固定。

强制退出后，请保留插件及 `%LOCALAPPDATA%\spw-smtc-fix` 中的恢复记录和原入口备份。下次启动会尝试恢复未完成的操作或缺失的入口。直接在文件管理器删除插件会跳过清理。

如果开始菜单同一路径已有其他文件，插件会保留文件并在椒盐日志中报告失败。无法修复时请检查日志中的 `SPW SMTC Fix` 信息。

## 构建存档源码

存档源码使用 Workshop API dev23，面向 Steam 版 1.19.2。使用 JDK 25 构建独立版。

```powershell
.\gradlew.bat build plugin --no-daemon
```

运行 `.\gradlew.bat check` 可验证重启确认、取消和失败处理，使用模拟对话框及重启接口。在 Windows 上运行 `.\gradlew.bat identityCheck` 可用临时快捷方式和独立的当前用户注册表测试项验证身份修复、冲突处理和撤回。

安装包位于 `build/libs/`。构建仅引用宿主提供的 Workshop API、Kotlin、PF4J 和 JNA；安装包不重复携带运行库或原生 DLL。

实现分为插件入口、宿主身份检测、已有入口检测、Windows 接口、持久注册事务和插件状态监听。禁用状态通过 PF4J 监听，避免把宿主正常退出误判成禁用。

相关 Windows 接口：[应用 ID 与快捷方式](https://learn.microsoft.com/en-us/windows/win32/shell/appids)、[应用名称与图标的注册方式](https://github.com/microsoft/WindowsAppSDK/blob/main/dev/AppNotifications/AppNotificationUtility.cpp)。
