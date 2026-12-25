# HyperKit

**三合一 LSPosed 工具套件（Miuix 重构版）** — 将 **核心破解 N（CorePatch）**、**HyperOS 主题破解** 与 **InstallerX 风格安装器** 融为一体，全界面基于 [Miuix](https://github.com/compose-miuix-ui/miuix) 采用原生 HyperOS 四标签页架构重构。

---

> 当前最新版：**v1.2.8**，下载见 [Releases](https://github.com/yunyu614/HyperKit/releases/latest)。下方 v1.1.0 章节为历史重构说明。

## 核心功能

| 模块 | 功能覆盖 | 实现位置 |
|---|---|---|
| **核心破解 N（CorePatch）** | 降级安装、绕过最低 SDK、禁用签名验证、`resources.arsc` 对齐、禁用 APK 签名验证、禁用唯一签名匹配、使用已装签名、系统应用隐藏 API、共享用户签名、安装验证代理、开发者验证、HyperOS ADB 限制、Nothing 黑名单（支持运行时热重载） | `xposed/CorePatchHooks.kt` |
| **HyperOS 主题破解** | 付费主题 / 字体 / 大图标 / 小组件免费：主题商店已购买标记、折扣价归零、DRM 放行、负一屏与桌面小组件、自研 DEX 字符串扫描器定位大图标授权 | `xposed/ThemeCrackHooks.kt`<br>`xposed/DexStringFinder.kt` |
| **InstallerX 风格安装器** | 对话框 / 通知栏 / 静默 / 后台安装，ROOT / Shizuku / Dhizuku / 自定义 / 无特权及智能回退，单 APK / 分包 / APKS / XAPK，签名比对，Xposed 模块识别，Magisk / KernelSU / APatch 模块刷写，配置文件 + 作用域，黑名单，生物认证，历史筛选，JSON 备份与还原 | `install/*`<br>`privileged/*`<br>`ui/*` |

---

## v1.1.0 重构与修复亮点（历史版本说明，当前最新版 v1.2.8）

- **品牌升级**：更名为 **HyperKit**（包名 `com.hyperkit.module`）。
- **全新 Miuix 四标签页 UI**：
  - **概览**：Xposed 激活状态卡片、核心破解 / 主题破解 / 可用特权三宫格指标、快捷安装/卸载入口、常用快捷开关与最近记录预览。
  - **模块**：核心破解（分四组 + 一键重置）、主题破解、安装接管（支持包名 & SharedUID 黑名单增删）、一键复制推荐 LSPosed 作用域。
  - **安装器**：特权诊断（后台线程绑定 Shizuku、自动检测 Root 实现）、配置文件（顺序保留 + 可搜索作用域选择器）、安装/卸载/对话框设置、可筛选历史记录。
  - **设置**：深浅模式与 Monet 动态取色、实验室（电源菜单二次确认弹窗）、JSON 备份与还原（完整包含核心破解与主题破解设置）、关于与致谢。
  - 全应用统一使用 Miuix `WindowDialog`，移除原生 `AlertDialog`；深色模式返回图标自适应着色；支持系统返回键导航。
- **关键功能缺陷修复**：
  - 修复 `AndroidManifest.xml` 缺失 `xposedsharedprefs=true` 及 `XSharedPreferences` 未热重载导致开关不生效的问题。
  - 修复 `XposedInit` 未 Hook 模块自身激活检测方法导致首页始终显示未激活的问题。
  - 修复 `SettingsStore` 在 `store.edit` 内部读取旧快照写入 `XposedPrefs` 的延迟/竞态问题。
  - 修复 `ApkAnalyser.analyse` 将普通 `.apk` 误判为 ZIP 组合包以及非 `base.apk` 命名单包被误判为分包的致命问题。
  - 修复 `CorePatchHooks` 中 `MessageDigest.isEqual` 全局放行影响 `system_server` 加密校验、`SharedUserSetting` 反射字段错误、`VerifyingSession` / `InstallerXposedHooks.commit` 在方法执行后才 Hook 等问题。
  - 修复 `DexStringFinder` 遍历 `virtual_methods` 时未重置 `methodIdx` 的解析错误。
  - 修复无特权 `SessionInstaller` 未处理 `STATUS_PENDING_USER_ACTION` 确认弹窗及多包使用错误会话模式的问题。
  - 修复 `PrivilegedInstaller` 传递 `pm install` 特权限定参数导致 Shizuku 安装失败的问题。
  - 修复 `BiometricActivity` 未设置 `allowedAuthenticators` / 取消按钮在 Android 11+ 崩溃的问题。

---

## 推荐 Xposed 作用域

在 LSPosed 中启用 **HyperKit** 后勾选以下作用域并重启：

- `android`（系统框架）
- `com.android.thememanager`（主题壁纸）
- `com.miui.personalassistant`（智能助理 / 负一屏）
- `com.miui.home`（系统桌面）

---

## 构建

```bash
export ANDROID_HOME=/opt/android-sdk
gradle testDebugUnitTest assembleDebug
```

- AGP 8.13.2 · Kotlin 2.4.20 · Compose Multiplatform 1.12.0 · Miuix 0.9.4 · Shizuku API 13.1.5 · Dhizuku-API 2.5.3

---

## 开源致谢

| 项目 | 作者 | 仓库 | 许可证 |
|---|---|---|---|
| InstallerX Revived | wxxsfxyzm | https://github.com/wxxsfxyzm/InstallerX-Revived | GPL-3.0 |
| InstallerX | iamr0s | https://github.com/iamr0s/InstallerX | GPL-3.0 |
| CorePatch N | LSPosed | https://github.com/LSPosed/CorePatch | GPL-2.0 |
| Miuix | compose-miuix-ui | https://github.com/compose-miuix-ui/miuix | Apache-2.0 |
| Shizuku | RikkaApps | https://github.com/RikkaApps/Shizuku | Apache-2.0 |
| Dhizuku | iamr0s | https://github.com/iamr0s/Dhizuku | Apache-2.0 |
| KernelSU | tiann | https://github.com/tiann/KernelSU | GPL-3.0 |
| LSPosed / Xposed API | LSPosed / rovo89 | https://github.com/LSPosed/LSPosed | GPL-3.0 |

## 许可证

本项目基于 [GNU General Public License v3.0](LICENSE) 发布，仅供学习与研究使用。
