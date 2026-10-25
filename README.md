# SPW SMTC Fix

修复 Salt Player for Windows **Steam 版**在 Windows 系统媒体控制（SMTC）中缺失的应用名称和图标。歌曲标题、封面、播放状态和媒体按键仍由椒盐自身处理。

## 安装

1. 在椒盐的“设置 → 创意工坊”中导入 `spw-smtc-fix-0.1.0.spmod` 并启用，不要解压。
2. 完整退出椒盐后重新从 Steam 启动，再播放一首歌。
3. 打开 Windows 媒体控制面板，应显示 **Salt Player for Windows** 及椒盐原版应用图标。

适配依据为 Steam 版 1.19.2、Workshop API dev23。仅在 Windows 的 Steam 渠道启用；微软商店版保持其原有包身份。

## 修复方式与撤回

Steam 版的未打包媒体会话可能使用 `Salt Player for Windows.exe` 作为应用 ID，而开始菜单中的 Steam 链接使用 `steam://rungameid/3009140`，两者不能直接匹配。插件读取宿主显式应用 ID；没有显式 ID 时使用宿主可执行文件名，为这个 ID 补全：

- 当前用户 `Software\Classes\AppUserModelId\<应用 ID>` 下的 `DisplayName`、`IconUri`；图标引用当前椒盐安装目录内的原版 `app/resources/icon.ico`。
- 检查当前用户和所有用户的开始菜单，复用已有的椒盐 `.lnk` 或 Steam `.url` 入口，不修改原快捷方式。只有都没有时，才临时创建 `SPW SMTC Fix/Salt Player for Windows.lnk`。

不需要管理员权限，不替换安装目录文件，不另建媒体会话，不修改进程应用 ID，也不申请类转换权限。Windows 可能缓存旧的媒体卡片，首次启用后应完整重启椒盐。

正常退出椒盐、禁用插件或在 Mod 管理中删除插件时，都会恢复原来的两个注册值，并将插件临时创建且未被修改的快捷方式移入回收站。已有入口保持原样；若其他程序改过插件创建的内容，则保留修改。恢复记录保存在 `%LOCALAPPDATA%\spw-smtc-fix`，异常退出后下次启用会先恢复再注册。强制结束进程、断电或在椒盐未运行时直接删除插件文件，无法执行插件内的清理代码；此时可重新安装并启用后再停用以恢复。注册表中的空身份键可能保留，不影响其他程序。

如果开始菜单同一路径已有其他文件，插件会保留文件并在椒盐日志中报告失败。无法修复时请检查日志中的 `SPW SMTC Fix` 信息。

## 构建

需要 JDK 25，运行：

```powershell
.\gradlew.bat build plugin --no-daemon
```

安装包位于 `build/libs/`。构建仅引用宿主提供的 Workshop API、Kotlin、PF4J 和 JNA；安装包不重复携带运行库或原生 DLL。

实现分为插件入口、宿主身份检测、已有入口检测、Windows 接口、注册事务和退出清理，避免依赖椒盐内部混淆类。

相关 Windows 接口：[应用 ID 与快捷方式](https://learn.microsoft.com/en-us/windows/win32/shell/appids)、[应用名称与图标的注册方式](https://github.com/microsoft/WindowsAppSDK/blob/main/dev/AppNotifications/AppNotificationUtility.cpp)。
