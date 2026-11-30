# Windows build61 hotfix — 2026-11-30

## Incident

The user's Windows 11 installation (FloatClip 0.7.9 build56, installed executable dated 2026-11-15, commit 60b1d655) failed when opening the clipboard settings/category page. The exception was IOException: 剪贴板记录格式无效 from ClipboardVault.ValidateEntries -> DecodeIndex.

The exact root cause was confirmed by decrypting the DPAPI-protected vault under the user's Windows account: it contains 81 entries and record 81 is a valid text record with source.platform = linux. Build56 commit cb58690c hard-coded the allowed platform set to android, windows, ipad, and web, so one Linux-origin record from the Orange Pi caused the whole history index to be rejected. This is not vault corruption, a DPAPI failure, or damaged image data.

A byte-for-byte encrypted backup was created before diagnostics at %LOCALAPPDATA%\FloatClip\Library\clipboard.v1.bin.pre-diagnostic-20261130-205903.bak. Clipboard text was not read or logged. No user data or authorizations were modified.

## Changes in candidate

- Clipboard source platform metadata is validated as a bounded safe token ([a-z][a-z0-9_-]{0,15}) instead of a hard-coded platform list. This permits future clients such as Linux ARM64 without rejecting the whole clipboard library.
- Vault validation errors now include only the record index and offending metadata field. Clipboard text, image bytes, device secrets and tokens are never included.
- Direct reconnect now waits for the authenticated FCP Hello after TCP/token admission. Failed application handshakes close the incomplete link and apply a per-peer 30-second cooldown. TCP connect errors use a 10-second cooldown. Manual reconnect, endpoint changes and network-address changes clear cooldowns.
- Windows DesktopChecks fake device service updated for the new Direct endpoint/pairing interface.

## Verification

- Clipboard LibraryChecks: 119 passed, including linux-arm64 forward-platform persistence.
- Cross-platform SyncChecks: 69 passed, including Linux ARM64 device platform validation.
- FloatClip.Desktop build: 0 warnings, 0 errors.
- FloatClip.DesktopChecks: compiled successfully, 0 warnings, 0 errors. Not executed on Linux; requires a Windows UI session.
- Candidate package: analysis/deliveries/FloatClip-Windows-0.7.9-build61-hotfix.zip
- SHA-256: 15a3eb1733f527423e61543ab56910ff37b0fd0a32177a08e207375d1b41950e

## Real Windows verification

- Downloaded the package to the user's Windows 11 machine and verified the full ZIP SHA-256 before extraction.
- Staged build61 at D:\\FloatClip-build61-hotfix and launched it under the same Windows account against the existing DPAPI-protected vault.
- Used Windows UI Automation to activate the exact Settings navigation item. The settings/category page opened, the process remained responsive, and the old startup-error log timestamp did not change.
- The Devices page reports one device sync-ready. ConnectedCount filters ready links and de-duplicates by authenticated device ID.
- The previous build56 trace showed repeated 8-second Hello timeouts. After build61, no new Hello timeouts were recorded; failed Direct connects use the configured cooldown and later retry spacing.
- Updated the Start Menu shortcut to the verified build61 executable. Preserved the old D:\\FloatClip build56 folder and executable, and backed up the original shortcut as FloatClip.lnk.build56.bak.
- No clipboard history, image data, recovery files, device authorizations, or sync settings were reset.

## Not yet verified

- A successful Direct P2P reconnection after the peer becomes reachable; Bluetooth is currently Hello-ready and the Direct path is backing off failed connects as designed.

## Safety

Build61 is installed side-by-side at D:\\FloatClip-build61-hotfix and the Start Menu shortcut now targets it. The old D:\\FloatClip build56 folder is preserved. Keep %LOCALAPPDATA%\\FloatClip untouched. Never remove the Library directory as a workaround.
