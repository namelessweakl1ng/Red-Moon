# Red Moon 2.0 validation — 2026-10-31

## Verified in this cloud instance

- Rust core/mobile suite: 28 passing tests after the final record-lifecycle regression was added; two independent fixture-generation tests deliberately ignored in normal runs. Zero-test library/doc-test targets are not counted.
- Coverage includes all six record kinds through create/edit/reopen/backup/restore/delete; typed fields, checklists, categories/reorder/delete/legacy-name preservation, authentic v1 fixtures, current-file biometric key authentication, stale-key failure after password changes, wrong/tampered backups, fresh-install recovery, exclusive writing and failed saves.
- `cargo fmt --all --check` and `cargo clippy -p red-moon-core -p red-moon-android --all-targets -- -D warnings` passed.
- `scripts/test-host-jni.sh`: real JVM→Rust JNI login and all-new-record operations, secret-free summaries, private body search, reveal, lock/unlock and full encrypted backup/restore passed. This is a host JVM test, not a phone test.
- Eight Kotlin JVM tests passed: bounded transfer, write failure, unavailable/mismatched read-back, optional metadata lookup failure and preservation of last successful/verified evidence after later failures/unverified writes.
- Android `testDebugUnitTest`, `assembleDebug`, `lintDebug`, `assembleDebugAndroidTest` passed; final lint XML has zero issues. Instrumentation APK compiled but was not executed.
- ARM64 and x86_64 Rust release libraries compiled. APK signature, 16KB ZIP alignment and 16KB ELF LOAD alignment for all packaged native libraries verified.
- Manifest inspection: package `com.redmoon.vault`, versionCode2/versionName2.0.0, API26 minimum/API35 target; biometric/fingerprint permissions and private receiver permission only, no Internet permission.
- Updated desktop Tauri consumer `cargo check -p red-moon` passed. This does not verify desktop runtime or new-record editing in the old desktop UI.
- Source security review identified custom legacy-category visibility, backup-history overwrite and optional provider-metadata error handling. Regression failures were observed and corrected; affected suites/builds rerun.

## Not verified

`adb devices -l` returned no connected device. The Samsung M31, biometric hardware/enrollment/cancellation/invalidation, OEM lifecycle behavior, document providers including Google Drive, cloud synchronization, clipboard timing/history, IME learning and screenshots have not been tested on a phone. Instrumentation envelope tests compile but remain unrun.

Follow `docs/ANDROID_RECOVERY_TEST.md` with synthetic data on your phone and an independent fresh installation before using real credentials. No independent external security audit has been performed.

RustSec reports zero findings in its vulnerability category, while still reporting the existing `glib` unsoundness advisory RUSTSEC-2024-0429 and unmaintained `proc-macro-error` advisory RUSTSEC-2024-0370 in the desktop dependency graph. These are unresolved; GTK/GLib are not shipped in the Android dependency graph. A complete Android/Maven dependency vulnerability audit remains outstanding.

Automatic cloud backup is deliberately not implemented/enabled until real-provider manual backup and new-device recovery are proven. See `docs/AUTOMATIC_BACKUP_DESIGN.md` for the gated follow-up. Do not interpret successful provider write/read-back or compilation as proof of remote synchronization or reliable fingerprint authentication.

## Flat UI 2.1.0 revision — 2026-10-31

UI-only redesign: compact divider list, reduced filtering chrome, flat navigation, focused standard fields with advanced field options, and explicit zero-radius application controls including buttons, chips, dialogs, slider and checkboxes. All5 theme shape sizes are0. Search chrome scrolls with the list and bottom navigation/FAB hide for the IME. Vault/Notes type/search state resets when changing sections.

Verified: eight existing Kotlin tests, Android app and instrumentation APK builds, lint with zero issues, signature/alignment and no-Internet manifest checks. No cryptographic/backend changes; the earlier core/JNI evidence remains applicable and was not represented as a new crypto-test run. Dark accent/surface contrast was measured6.81:1 (small text); primary/on-primary7.05:1. Code review findings about short-height search, contrast and independent Material rounded tokens were addressed and the Android checks rerun.

No current store-rating claim is made. Actual phone visual, touch/IME and accessibility validation remains unrun here; OS-owned biometric/provider screens are not restyled.

## 2.2.0 fingerprint-only unlock

The master password was replaced by fingerprint unlock with a recovery-key fallback.

Verified on Windows (2026-12-12):

- Rust: all core and bridge tests pass, including new coverage for recovery-key generation/normalization, create-after-confirmation, recovery-key and fingerprint-key unlock, recovery-key rotation retiring old keys and stale fingerprint material, restore approved by session/fingerprint key/recovery key, legacy master-password vault and backup migration, and fingerprint- or recovery-key-confirmed deletion. The whole workspace (including desktop) compiles. The host JNI smoke test passes.
- Android: `assembleDebug`, 8 unit tests, `lintDebug` (9 warnings, all dependency-version/target-API notices) and 4 instrumentation tests pass on an Android 16 x86_64 emulator.
- End to end on the emulator with a simulated fingerprint: create vault → recovery key → fingerprint setup; automatic prompt and fingerprint unlock after lock, after Home/return and after a fresh start; wrong finger rejected; **Use recovery key**; recovery key typed in lower case without hyphens; new recovery key (old key rejected, new key accepted, fingerprint re-enrolled); adding a second phone fingerprint turns fingerprint unlock off with an explanation and the recovery key re-enables it; a stale fingerprint key for a replaced vault is detected and retired; a master-password vault (`legacy-v1.rm`) opens once with its password, shows "Master password retired", keeps its record, then rejects the old password and accepts the new recovery key; vault deletion confirmed by fingerprint.

Emulator testing found and fixed two defects: associated data was added to the auth-per-use Keystore cipher before the fingerprint authenticated it (keystore2 rejects this with `KEY_USER_NOT_AUTHENTICATED`, so enrollment and unlock could never succeed; this predates 2.2), and a lock from both onPause and onStop queued two automatic prompts whose cancellation was misread as choosing the recovery key.

Physical phone, Vivo Y35 (model V2205, Android 14, arm64, power-button fingerprint sensor reported as strong), 2026-12-12: the 2.1.0 app was signed with a different key, so it was uninstalled (its vault was disposable) and 2.2.0 installed fresh. Passed: leaving the recovery-key screen before confirming writes nothing; create → recovery key → fingerprint setup; the automatic prompt and fingerprint unlock after Lock, after Home/return and after screen off/on, with no interference from Vivo's fingerprint overlay; an unenrolled finger does not unlock; **Use recovery key** with the key typed in lower case; a new recovery key rejects the old key and accepts the new one. The phone log showed no crashes or keystore errors.

Not verified on a physical phone: invalidation after the phone's fingerprints change, backup/restore through the document picker, fingerprint-confirmed deletion and the master-password upgrade (all passed on the emulator), the Samsung M31, and Android versions other than 14 and 16.
