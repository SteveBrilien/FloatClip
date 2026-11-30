# Windows build61 hotfix — 2026-11-30

## Incident

The user's Windows 11 installation (FloatClip 0.7.9 build56, installed executable dated 2026-11-15) started but history/category UI repeatedly failed with IOException: 剪贴板记录格式无效 from ClipboardVault.ValidateEntries -> DecodeIndex. The encrypted DPAPI library must be preserved; do not delete, reset, or recreate it.

## Changes in candidate

- Clipboard source platform metadata is validated as a bounded safe token ([a-z][a-z0-9_-]{0,15}) instead of a hard-coded platform list. This permits future clients such as Linux ARM64 without rejecting the whole clipboard library.
- Vault validation errors now include only the record index and offending metadata field. Clipboard text, image bytes, device secrets and tokens are never included.
- Direct reconnect now waits for the authenticated FCP Hello after TCP/token admission. Failed application handshakes close the incomplete link and apply a per-peer 30-second cooldown. TCP connect errors use a 10-second cooldown. Manual reconnect, endpoint changes and network-address changes clear cooldowns.
- Windows DesktopChecks fake device service updated for the new Direct endpoint/pairing interface.

## Verification

- Clipboard LibraryChecks: 119 passed, including linux-arm64 forward-platform persistence.
- Cross-platform SyncChecks: 69 passed.
- FloatClip.Desktop build: 0 warnings, 0 errors.
- FloatClip.DesktopChecks: compiled successfully, 0 warnings, 0 errors. Not executed on Linux; requires a Windows UI session.
- Candidate package: analysis/deliveries/FloatClip-Windows-0.7.9-build61-hotfix.zip
- SHA-256: 9e93645d29e357326c98bb46fb88394c939d2b98c4d5102d231fc2524e0b75d8

## Not yet verified

- Opening the user's actual DPAPI-protected clipboard library with build61 on Windows.
- Confirming the exact offending record in that library. The build56 error is generic; build61 will report a record index and field if it still rejects the file.
- Live Windows/Android Direct sync after the backoff change.
- The Windows remote shell stopped responding during follow-up diagnostics, so no automatic install or restart was attempted.

## Safety

Install to a new folder and keep %LOCALAPPDATA%\\FloatClip untouched. Never remove the Library directory as a workaround.
