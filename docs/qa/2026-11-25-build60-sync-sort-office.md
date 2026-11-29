# FloatClip Android build60 / Windows build57 — sort, sync latency, PowerPoint rich clipboard

## User-visible changes

- Android app clipboard and floating clipboard add a three-line sort control. In the app it sits immediately left of the `全部` source tab; in the floating panel it sits immediately left of the clear/trash action.
- Windows clipboard adds the same sort control immediately left of `全部`.
- `按时间排序` is strict newest-first. `按重要性排序` ranks pinned, then protected/fixed, then ordinary records; each group remains newest-first. The selection is persisted.
- Windows clipboard capture no longer intentionally collapses PowerPoint drawing content to PNG when a supported editable Office byte-stream format is present. The PNG is retained only as preview/fallback.
- Editable Office payloads are restricted to a small allowlist, size-bounded, encrypted in independent sidecar files, covered by portable backup and independent recovery checkpoints, and never forwarded as arbitrary OLE/COM objects.
- Cross-device image sync remains image-only; Office-rich data is Windows-local until a future protocol explicitly defines a safe interoperable format.

## Sync latency fixes

- A Windows local copy now wakes both Bluetooth and LAN reconnect work immediately. It no longer waits for the LAN discovery loop's backoff window after a previous miss.
- Android's encrypted FIFO only lets currently connected recipients gate progress. A remembered but disconnected authorized peer no longer blocks every live recipient and cause a later burst. If no recipient is connected, the FIFO remains durable and waits.
- The existing authenticated ACK and encrypted journal are retained; this change does not weaken pairing or transport admission.

## Android image paste compatibility

- Clipboard images are exposed through a read-only `content://` provider and MIME metadata. A receiving editor still has to implement rich-content clipboard handling. Apps that only implement text paste cannot be made to accept image clipboard URIs by changing PNG/JPEG alone.
- `分享图片到…` remains the compatibility fallback because Android's share/attachment path is implemented by many chat apps even when their text editor does not implement rich clipboard paste.

## Verification status

- Windows desktop project builds with 0 warnings / 0 errors on the cross-targeting build.
- Clipboard LibraryChecks cover ordering, Office encrypted sidecar persistence, portable backup and recovery checkpoint restoration.
- Java/C# share and clipboard-sync protocol checks remain unchanged and passed before the final Office-storage-only refactor.
- Windows Remote is online and the exact build57 source was cloned onto the real workstation. Generic WPF `DataObject` round-trip coverage and live Microsoft PowerPoint application-level acceptance have both completed successfully.

## 2026-11-30 continuation verification

- Android candidate is now versionCode **60**. Full `:app:testDebugUnitTest :app:assembleDebug --offline` completed successfully on Orange Pi ARM64: **148 tests, 0 failures, 0 errors**. Existing Android API deprecation warnings remain non-fatal.
- Android build60 debug APK SHA-256: `496034506506209254a51947ea587da984af5bded2dd9df74ffc0e687a0b423d`.
- Java share/sync/crypto/discovery checks passed: Share core 122, clipboard sync 56, transport crypto 16, discovery 5.
- Windows LibraryChecks passed: 112 checks. C# sync interoperability checks passed: 58 C# checks plus Java persistent-socket and C#↔Java restart/ACK coverage.
- Windows build57 cross-target build completed with **0 warnings / 0 errors** after incrementing the native update build number to 57. `DesktopChecks` compile on Linux but cannot execute there because `Microsoft.WindowsDesktop.App` is Windows-only; real-Windows execution remains required.
- Real Microsoft PowerPoint is present on the connected Windows machine (`Office16\POWERPNT.EXE`). The exact branch passed the live PowerPoint harness: **6/6 checks**. `Art::GVML ClipFormat` survived encrypted FloatClip vault persistence/restoration byte-for-byte and pasted back as **AutoShape type 1** with editable text, not as an image/metafile.
- Real-Windows `DesktopChecks` completed with **262 checks passed**, isolated user clipboard, and **0 UI failures**. Windows LibraryChecks completed with **116 checks** including CurrentUser DPAPI.
- Do not publish build60/build57 as fully accepted until Android device QA completes; the Windows build/DPAPI/DesktopChecks/PowerPoint blockers are now cleared.
