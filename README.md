# SPW SMTC Fix

<p align="center">
  <img src="assets/workshop-cover.jpg" width="640" height="640" alt="SPW SMTC Fix：修复前后应用名称和图标对比">
</p>

针对 Salt Player for Windows 在 Windows 系统媒体控制（SMTC）中显示“未知应用”、缺失应用图标的问题提供临时修复。歌曲标题、封面、播放状态和媒体按键仍由椒盐自身处理。

**此问题仅限 Steam 版本，微软商店版正常，无需安装。** 问题记录见 [Moriafly/SaltPlayerSource #1419](https://github.com/Moriafly/SaltPlayerSource/issues/1419)。本插件是对此问题的**非官方临时修复，不代表官方修复结果**；官方修复该问题后，本仓库将归档。

> **使用前请注意：** 由于 Windows 的应用身份识别限制，插件使用期间，开始菜单中至少需要存在一个 SPW 快捷方式。已有入口会复用并修复身份绑定，不重复增加可见图标。**如果介意这一点，请不要使用本插件。**

修复会调整该入口的应用身份和图标来源，已固定到任务栏的项目可能需要重新固定；不会修改歌曲和曲库。

> **已知问题（0.1.0）：** 禁用或删除本插件时，SPW 仍会报错，需要重启椒盐后才能应用操作结果。本版本暂未修复此问题。其余功能已完成真实环境验收。

## 安装

1. 从 [GitHub Releases](https://github.com/GaBoron/SPW-SMTC-Fix/releases/latest) 下载 `spw-smtc-fix-0.1.0.spmod`，在椒盐的“设置 → 创意工坊”中导入并启用，不要解压。
2. 首次启用完成修复后，会弹窗提示“立即重启”或“稍后”，由你选择；插件不会自行重启。重启后播放一首歌即可。
3. 打开 Windows 媒体控制面板，应显示 **Salt Player for Windows** 及椒盐原版应用图标。

适配依据为 Steam 版 1.19.2、Workshop API dev23。仅在 Windows 的 Steam 渠道启用；微软商店版保持其原有包身份。

从本地测试包更新时，请先**完全退出椒盐**，再将 `%APPDATA%\Salt Player for Windows\workshop\plugins` 中旧的 `spw-smtc-fix-0.1.0` 文件夹及同名 `.spmod` 文件移出该目录，留作备份；重复导入产生的 `-1` 等同插件副本也一并移出。重新启动椒盐后导入发布包，只保留一个副本。已加载的旧代码无法热替换。**保留 `%LOCALAPPDATA%\spw-smtc-fix`，其中包含恢复记录和原入口备份。**

## 修复方式与撤回

Steam 版的未打包媒体会话可能使用 `Salt Player for Windows.exe` 作为应用 ID，而开始菜单中的 Steam 链接使用 `steam://rungameid/3009140`，两者不能直接匹配。插件读取宿主显式应用 ID；没有显式 ID 时使用宿主可执行文件名，为这个 ID 补全：

- 当前用户 `Software\Classes\AppUserModelId\<应用 ID>` 下的 `DisplayName`、`IconUri`；图标引用当前椒盐安装目录内的原版 `app/resources/icon.ico`。
- 检查当前用户和所有用户的开始菜单，为已有 SPW `.lnk` 绑定同一媒体会话 ID，保留其名称和播放器启动参数。修复使用的入口必须指向实际的 `Salt Player for Windows.exe`；仅把同一 ID 写到指向 `Steam.exe` 的入口，不能正确关联播放器进程。
- Steam `.url` 入口不支持写入这个身份属性，启用期间会备份原文件，并在原位置替换为同名、直接指向 Steam 版 SPW 程序的 `.lnk`。已有 Steam 启动器 `.lnk` 也会在备份后调整目标。开始菜单保留一个可见入口，停用后还原原入口。
- 没有已有入口时，才临时创建 `SPW SMTC Fix/Salt Player for Windows.lnk`。已有入口必须可写，权限不足时保留原文件并报告失败。

不需要管理员权限，不替换安装目录文件，不另建媒体会话，不修改进程应用 ID，也不申请类转换权限。Windows 可能缓存旧的媒体卡片，因此首次启用及后续启动检测到失效时，插件会先完成修复，再弹窗提示“立即重启”或“稍后”。只有选择“立即重启”才会重启；关闭弹窗与选择“稍后”均保留当前进程。检查正常时不弹窗、不重启。

**正常退出椒盐会保留修复。** 下次启动只检查应用身份、图标及开始菜单入口是否完整；完整时直接复用，不重新创建或替换快捷方式。

在 Mod 管理中**禁用或删除插件**时，插件会尝试恢复原来的注册值和开始菜单入口，并直接删除插件自行创建的临时快捷方式与临时文件，不放入回收站；当前版本此流程仍会引发 SPW 报错，需要重启后应用结果。原有用户入口从备份恢复；如果启用期间其他程序修改了入口，插件会保留修改及恢复记录，不覆盖它们。

**强制退出后无需手动处理。** 下次启动加载插件时，完整状态会直接复用；如果上次操作未完成或修复内容受损，会自动恢复并重新应用修复。恢复记录与原入口备份保存在 `%LOCALAPPDATA%\spw-smtc-fix`。强制退出后请保留插件及该目录，让下一次启动完成自动检查；如果直接在文件管理器删除插件，插件将无法运行清理代码。注册表中的空身份键可能保留，不影响其他程序。

如果开始菜单同一路径已有其他文件，插件会保留文件并在椒盐日志中报告失败。无法修复时请检查日志中的 `SPW SMTC Fix` 信息。

## 构建

需要 JDK 25，运行：

```powershell
.\gradlew.bat build plugin --no-daemon
```

可单独运行 `.\gradlew.bat check`，执行 `test/` 中的重启确认、取消和失败处理回归检查；使用模拟对话框及重启接口，不修改注册表、开始菜单或 SPW 进程。Windows 身份修复与真实宿主生命周期仍需相应环境验证。

安装包位于 `build/libs/`。构建仅引用宿主提供的 Workshop API、Kotlin、PF4J 和 JNA；安装包不重复携带运行库或原生 DLL。

实现分为插件入口、宿主身份检测、已有入口检测、Windows 接口、持久注册事务和插件状态监听。禁用状态通过 PF4J 监听，避免把宿主正常退出误判成禁用。

相关 Windows 接口：[应用 ID 与快捷方式](https://learn.microsoft.com/en-us/windows/win32/shell/appids)、[应用名称与图标的注册方式](https://github.com/microsoft/WindowsAppSDK/blob/main/dev/AppNotifications/AppNotificationUtility.cpp)。
