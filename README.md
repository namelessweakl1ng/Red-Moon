# Red Moon

Offline encrypted password manager using Rust, Tauri 2, React/TypeScript and Tailwind. Minimal dark interface with square corners.

**Incomplete validation: do not store real credentials yet.** Linux native compilation and automated core/frontend tests have passed. Full desktop workflows and Windows behavior remain unverified. The application has not been independently audited.

## Development

Install Rust, Node.js 24 and platform Tauri 2 prerequisites (GTK3/WebKitGTK 4.1 development libraries on Linux; Visual Studio C++ tools and WebView2 on Windows).

```sh
npm ci
cargo test -p red-moon-core
npm run typecheck
npm run lint
npm test
npm run tauri dev
npm run tauri build
```

In this cloud workspace, source `scripts/cloud-env.sh` to activate the local toolchain and extracted Linux libraries. Desktop launch currently fails because WebKit expects its helper processes at a system path. Normal system package installation is recommended on a development machine.

## Vault and recovery

The vault lives in the OS per-user application-data directory for `com.redmoon.vault`, as `vault.rm`. Argon2id derives a 256-bit key; XChaCha20-Poly1305 authenticates and encrypts the complete payload and authenticates its technical header. No plaintext temporary files or exports are intended. Use at least 14 characters for a master password.

Backups are encrypted `.rm` files. Restore validates the backup password and preserves an encrypted safety copy before replacing an existing vault. Old backups retain their original passwords after a master-password change. Forgotten passwords may permanently prevent recovery; there is no reset service or backdoor.

Inactivity lock defaults to five minutes. Foreground loss provides additional locking. Windows native lock/suspend hooks are implemented but unverified on Windows. Clipboard cleanup checks content ownership after 20 seconds; identical text copied later cannot always be distinguished. JavaScript memory cannot reliably be wiped.

Protects a locked vault against file theft, not malware, keyloggers, compromised operating systems, clipboard history or rollback to an older valid vault.

## Remaining work

Real desktop integration and clipboard/dialog tests, Windows builds/ACL/suspend verification, final independent code review and cloud configuration persistence are outstanding. RustSec reports unresolved transitive GLib RUSTSEC-2024-0429 and unmaintained proc-macro-error RUSTSEC-2024-0370. Do not interpret passing tests as an audit or production-security claim.

## Android Studio / phone application

A native Kotlin/Jetpack Compose Android project is now available in [`android`](android/README.md), sharing the Rust encrypted vault core. See its README for Rust/NDK setup, Android Studio import and USB installation instructions. Desktop-specific Linux WebKit limitations do not apply to this native Android app. Device behavior must still be verified before storing real credentials.


## Red Moon 2.0 Android upgrade

The Android app now supports encrypted typed personal records, independent secure notes/checklists, categories, a redesigned Material3 UI, fingerprint unlock with no master password (a one-time recovery key is the fallback) and encrypted SAF backups. See [Android setup](android/README.md), [security/format](docs/RED_MOON_2_SECURITY.md), [device recovery test](docs/ANDROID_RECOVERY_TEST.md) and [verified results](android/VALIDATION.md). Automatic cloud backup remains gated on real-provider recovery validation. The desktop UI has not been redesigned for the new record types; its updated Rust core preserves them.

## Red Moon 2.2 Android: fingerprint unlock, no master password

The Android app no longer has a master password. A new vault shows a 32-character **recovery key** once (eight groups of four, about 160 bits); write it down. From then on the vault opens with your fingerprint. The recovery key is the only other way in: use it when fingerprint unlock is unavailable (for example after you add a fingerprint to the phone, which deliberately invalidates the old fingerprint key), and to restore a backup on a new phone. Settings can create a new recovery key while the vault is unlocked.

Existing vaults upgrade in place: unlock once with the old master password (or the fingerprint you already set up) and Red Moon replaces the master password with a new recovery key. Backups made with a master password still restore with it and are moved to a recovery key the same way. The desktop app is unchanged and still uses a master password.
