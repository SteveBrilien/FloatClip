## Observed behavior

Two distinct flows need to be separated:

1. Desktop -> Android network messages arrive while the floating panel is closed. The item should already be persisted in FloatClip history; the panel only renders that history when opened.
2. A user copies text in another Android app, but FloatClip imports the phone's system clipboard only when the floating panel is opened/focused. The floating bubble and sync foreground service may already be running.

## Current architecture / investigation

The Android sync service calls `ClipStore.receiveShared(entry)` and broadcasts `HISTORY_CHANGED` when a remote text event arrives. The overlay service refreshes the list when open and reloads persisted history when the panel is expanded. This path should not require a clipboard read or a user paste action.

Local Android clipboard capture is separate. Android 10+ restricts ordinary background applications' access to clipboard contents. A running process, foreground service, or visible non-focusable overlay does not automatically grant foreground clipboard-read privileges. FloatClip also has an optional `ADB 后台采集增强` path: it must be enabled in FloatClip settings and its ADB capture companion must actually connect. Having the Remote ADB tunnel online alone does not prove that this separate capture bridge is connected.

The settings status distinguishes `ADB 后台采集已连接`, `后台采集增强等待 ADB 激活`, and normal mode (`打开 App 或悬浮剪贴板时读取`). Verify exact behavior on vivo T1 / Android 11 / OriginOS.

## Required behavior

- Network receive and durable FloatClip history insertion must never depend on opening the floating UI.
- Opening the panel should render persisted history, not trigger first network receive/import.
- Distinguish received into FloatClip history from written to Android system clipboard.
- For local copies in other apps, use `OnPrimaryClipChangedListener` and foreground/user-initiated refresh where permitted; do not silently steal focus.
- Make ADB background capture state and last-frame timestamp visible; clearly report if the helper bridge is disconnected.
- Document OS limits if background system-clipboard reads require privileged access; evaluate optional Shizuku only if normal APIs and the ADB helper cannot meet the desired behavior.

## Acceptance tests

- Receive a Windows/Linux message while panel is closed; it is persisted and appears immediately when opened.
- Copy text in another app while FloatClip UI is not visible; with ADB capture enabled and connected, it is imported without opening the panel.
- With ADB capture disabled, clearly explain that normal capture requires FloatClip foreground/focus on Android 11.
- Applying a received item does not echo as a new local copy.
- Report separately whether the item is in FloatClip history, whether Android system clipboard was updated, and whether background reads were allowed.
- Verify on vivo T1 / Android 11 / OriginOS target build.

GitHub: issue #6.

