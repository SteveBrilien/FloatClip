# 文档入口

当前原生开发线：**0.7.9 / Windows build34 / Android build31 候选**。构建成功、候选可下载、GitHub Release 与公共签名更新是不同发布阶段。

| 用途 | 当前资料 |
| --- | --- |
| Linux ARM64 / Direct-Reachable 进展 | [Linux ARM64 状态](LINUX_ARM64_STATUS.md) |\n| Windows build61 紧急修复 | [Windows 剪贴板库与 Direct 重连修复](WINDOWS_BUILD61_HOTFIX_20261130.md) |
| 本轮修订与未验收项 | [本轮续接、PowerToys兼容与验收边界](TAKEOVER_2026-10-25.md) |
| Windows 唯一设计规范 | [Design System](design/FLOATCLIP_WINDOWS_DESIGN_SYSTEM.md) |
| 设计改动记录 | [设计变更](design/CHANGELOG.md) |
| 更新源、验签、发布步骤 | [原生更新](NATIVE_UPDATES_2026-10-23.md) |
| ZIP 编码及系统网络修复 | [build 24](WINDOWS_078_HOTFIX_2026-10-23.md) |
| 云端接续 | [交接文档](CLOUD_CONTINUATION_2026-10-23.md) |
| 仓库维护范围与权限 | [维护记录](REPOSITORY_MAINTENANCE_2026-10-23.md) |
| 公共旧版本 | [0.7.1](RELEASE_0.7.1.md)、[0.6.0](RELEASE_0.6.0.md) |

`design/` 是 Windows 当前规范。`ui/` 中 HTML/图片是设计参考；不能把参考稿当成已交付的原生功能。带版本或日期的旧报告保留当时结论，不覆盖本页当前入口。

[历史首页](archive/README_PRE_078.md)与[历史状态](archive/STATUS_PRE_078.md)收纳了先前互相冲突的首页说明。原来的专题文档链接仍保留，便于追溯既有决策。

- [2026-10-28 更新 build 标识与悬浮窗响应](FEEDBACK_2026-10-28.md)

- [2026-10-28 Android build33 恢复与回归记录](RECOVERY_2026-10-28.md)

## 跨端同步待办

- [消息来源与多端去重](ISSUE_MULTI_DEVICE_ORIGIN_DEDUP.md)（GitHub #5）
- [Android 后台剪贴板读取](ISSUE_ANDROID_BACKGROUND_CLIPBOARD.md)（GitHub #6）
- [悬浮剪贴板排序与搜索](ISSUE_FLOATING_CLIPBOARD_SORT_SEARCH.md)（GitHub #7，低优先级）
\n## Windows 2026-11-30 紧急修复\n\n- [build61 Hotfix 验收与部署边界](WINDOWS_BUILD61_HOTFIX_20261130.md)\n- GitHub #8 Direct reconnect storm\n- GitHub #9 Windows clipboard vault forward compatibility\n