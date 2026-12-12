use red_moon_android::Bridge;
use serde_json::{json, Value};
fn create(b: &mut Bridge, now: u64) -> String {
    let shown = b.request(r#"{"action":"create"}"#, now);
    let key = shown["ok"]["recovery_key"].as_str().unwrap().to_owned();
    assert!(b.request(r#"{"action":"create_confirm"}"#, now)["ok"].is_object());
    key
}
fn biometric_key(b: &mut Bridge, now: u64) -> String {
    b.request(r#"{"action":"biometric_key"}"#, now)["ok"]["key"]
        .as_str()
        .unwrap()
        .to_owned()
}
fn ok(v: &Value) -> bool {
    v.get("error").is_none()
}
#[test]
fn create_has_no_master_password_and_commits_only_after_confirmation() {
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("vault.rm");
    let mut b = Bridge::open(path.clone()).unwrap();
    assert!(b.request(r#"{"action":"list"}"#, 0)["error"].is_string());
    let shown = b.request(r#"{"action":"create"}"#, 0);
    let key = shown["ok"]["recovery_key"].as_str().unwrap();
    assert_eq!(key.len(), 39);
    assert_eq!(key.matches('-').count(), 7);
    assert!(!path.exists(), "nothing is written before the key is confirmed");
    // Leaving the screen (which locks) discards the unseen key.
    b.request(r#"{"action":"lock"}"#, 1);
    assert!(b.request(r#"{"action":"create_confirm"}"#, 1)["error"].is_string());
    assert!(!path.exists());
    create(&mut b, 2);
    assert!(path.exists());
    assert!(b.request(r#"{"action":"list"}"#, 3)["ok"]["entries"].is_array());
    assert!(b.request(r#"{"action":"list"}"#, 400)["error"].is_string());
    assert!(b.request(r#"{"action":"create"}"#, 401)["error"].is_string());
    assert!(b.request("malformed", 402)["error"].is_string());
}
#[test]
fn recovery_key_unlocks_with_any_spacing_and_case() {
    let d = tempfile::tempdir().unwrap();
    let mut b = Bridge::open(d.path().join("vault.rm")).unwrap();
    let key = create(&mut b, 0);
    b.request(r#"{"action":"lock"}"#, 1);
    let wrong = json!({"action":"unlock","recovery_key":"AAAA-AAAA-AAAA-AAAA-AAAA-AAAA-AAAA-AAAA"});
    assert!(b.request(&wrong.to_string(), 2)["error"].is_string());
    let typed = key.replace('-', " ").to_lowercase();
    let unlocked = b.request(&json!({"action":"unlock","recovery_key":typed}).to_string(), 3);
    assert_eq!(unlocked["ok"]["legacy"], false);
    assert!(b.request(r#"{"action":"list_records"}"#, 4)["ok"]["records"].is_array());
}
#[test]
fn fingerprint_key_unlocks_and_authenticates_ciphertext() {
    let d = tempfile::tempdir().unwrap();
    let mut b = Bridge::open(d.path().join("vault.rm")).unwrap();
    create(&mut b, 0);
    let key = biometric_key(&mut b, 1);
    b.request(r#"{"action":"lock"}"#, 2);
    assert!(b.request(r#"{"action":"biometric_key"}"#, 3)["error"].is_string());
    assert!(
        b.request(r#"{"action":"biometric_unlock","key":"not-base64"}"#, 4)["error"].is_string()
    );
    let other = json!({"action":"biometric_unlock","key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="});
    assert!(b.request(&other.to_string(), 5)["error"].is_string());
    let unlocked = b.request(
        &json!({"action":"biometric_unlock","key":key}).to_string(),
        6,
    );
    assert!(ok(&unlocked));
    assert!(b.request(r#"{"action":"list_records"}"#, 7)["ok"]["records"].is_array());
}
#[test]
fn master_password_actions_are_rejected() {
    let d = tempfile::tempdir().unwrap();
    let mut b = Bridge::open(d.path().join("vault.rm")).unwrap();
    let key = create(&mut b, 0);
    let change = json!({"action":"change_password","current":key,"new":"another long passphrase"});
    assert!(b.request(&change.to_string(), 1)["error"].is_string());
    assert!(b.request(r#"{"action":"biometric_enroll","password":"x"}"#, 2)["error"].is_string());
}
#[test]
fn rotating_the_recovery_key_retires_the_old_key_and_fingerprint_material() {
    let d = tempfile::tempdir().unwrap();
    let mut b = Bridge::open(d.path().join("vault.rm")).unwrap();
    let old = create(&mut b, 0);
    let old_fingerprint = biometric_key(&mut b, 1);
    let new = b.request(r#"{"action":"recovery_key_new"}"#, 2)["ok"]["recovery_key"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_ne!(old, new);
    assert!(ok(&b.request(r#"{"action":"recovery_key_confirm"}"#, 3)));
    assert!(b.request(r#"{"action":"recovery_key_confirm"}"#, 4)["error"].is_string());
    b.request(r#"{"action":"lock"}"#, 5);
    let stale = json!({"action":"biometric_unlock","key":old_fingerprint});
    assert!(b.request(&stale.to_string(), 6)["error"].is_string());
    assert!(
        b.request(&json!({"action":"unlock","recovery_key":old}).to_string(), 7)["error"]
            .is_string()
    );
    assert!(ok(&b.request(
        &json!({"action":"unlock","recovery_key":new}).to_string(),
        8
    )));
}
#[test]
fn backup_restores_with_recovery_key_and_never_needs_the_phone() {
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("vault.rm");
    let mut b = Bridge::open(path.clone()).unwrap();
    let key = create(&mut b, 0);
    let data = b.request(r#"{"action":"backup"}"#, 1)["ok"]["data"]
        .as_str()
        .unwrap()
        .to_owned();
    let before = std::fs::read(&path).unwrap();
    let bad = json!({"action":"restore","data":data,"recovery_key":"incorrect"});
    assert!(b.request(&bad.to_string(), 2)["error"].is_string());
    assert_eq!(before, std::fs::read(&path).unwrap());
    // Unlocked session authorizes replacing the current vault.
    let good = json!({"action":"restore","data":data,"recovery_key":key});
    let restored = b.request(&good.to_string(), 3);
    assert_eq!(restored["ok"]["legacy"], false);
    // A fresh phone restores with the backup's recovery key alone.
    let fresh = tempfile::tempdir().unwrap();
    let mut other = Bridge::open(fresh.path().join("vault.rm")).unwrap();
    assert!(ok(&other.request(&good.to_string(), 0)));
    assert!(other.request(r#"{"action":"list_records"}"#, 1)["ok"]["records"].is_array());
    // A locked existing vault needs its own recovery key to be replaced.
    b.request(r#"{"action":"lock"}"#, 4);
    assert!(b.request(&good.to_string(), 5)["error"].is_string());
    let with_current = json!({"action":"restore","data":data,"recovery_key":key,"current":key});
    assert!(ok(&b.request(&with_current.to_string(), 6)));
    // Or the current vault's fingerprint-released key approves it.
    let fingerprint = biometric_key(&mut b, 7);
    b.request(r#"{"action":"lock"}"#, 8);
    let bad_key = json!({"action":"restore","data":data,"recovery_key":key,"current_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="});
    assert!(b.request(&bad_key.to_string(), 9)["error"].is_string());
    let with_key = json!({"action":"restore","data":data,"recovery_key":key,"current_key":fingerprint});
    assert!(ok(&b.request(&with_key.to_string(), 10)));
}
#[test]
fn master_password_vault_opens_once_then_moves_to_a_recovery_key() {
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("vault.rm");
    let password = secrecy::SecretString::new("long mobile master passphrase".into());
    let mut legacy = red_moon_core::vault::VaultService::open(path.clone()).unwrap();
    legacy.create(&password).unwrap();
    let old_backup = legacy.backup_snapshot().unwrap();
    drop(legacy);
    let mut b = Bridge::open(path).unwrap();
    let opened = b.request(
        r#"{"action":"unlock","recovery_key":"long mobile master passphrase"}"#,
        0,
    );
    assert_eq!(opened["ok"]["legacy"], true);
    let key = b.request(r#"{"action":"recovery_key_new"}"#, 1)["ok"]["recovery_key"]
        .as_str()
        .unwrap()
        .to_owned();
    assert!(ok(&b.request(r#"{"action":"recovery_key_confirm"}"#, 2)));
    b.request(r#"{"action":"lock"}"#, 3);
    let password_again = b.request(
        r#"{"action":"unlock","recovery_key":"long mobile master passphrase"}"#,
        4,
    );
    assert!(password_again["error"].is_string());
    let migrated = b.request(&json!({"action":"unlock","recovery_key":key}).to_string(), 5);
    assert_eq!(migrated["ok"]["legacy"], false);
    // Older master-password backups still restore, and are flagged for migration.
    use base64::Engine;
    let data = base64::engine::general_purpose::STANDARD.encode(old_backup);
    let restore = json!({"action":"restore","data":data,"recovery_key":"long mobile master passphrase"});
    assert_eq!(b.request(&restore.to_string(), 6)["ok"]["legacy"], true);
}
#[test]
fn deleting_requires_fingerprint_key_or_recovery_key() {
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("vault.rm");
    let mut b = Bridge::open(path.clone()).unwrap();
    let key = create(&mut b, 0);
    let fingerprint = biometric_key(&mut b, 1);
    let wrong = json!({"action":"delete_vault","key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="});
    assert!(b.request(&wrong.to_string(), 2)["error"].is_string());
    let wrong = json!({"action":"delete_vault","recovery_key":"nope"});
    assert!(b.request(&wrong.to_string(), 3)["error"].is_string());
    assert!(path.exists());
    assert!(ok(&b.request(
        &json!({"action":"delete_vault","key":fingerprint}).to_string(),
        4
    )));
    assert!(!path.exists());
    let key2 = create(&mut b, 5);
    assert_ne!(key, key2);
    assert!(ok(&b.request(
        &json!({"action":"delete_vault","recovery_key":key2}).to_string(),
        6
    )));
    assert!(!path.exists());
}
#[test]
fn master_password_with_surrounding_spaces_matches_exactly() {
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("vault.rm");
    let padded = "  padded old master passphrase  ";
    let mut legacy = red_moon_core::vault::VaultService::open(path.clone()).unwrap();
    legacy
        .create(&secrecy::SecretString::new(padded.into()))
        .unwrap();
    drop(legacy);
    let mut b = Bridge::open(path).unwrap();
    let trimmed = json!({"action":"unlock","recovery_key":padded.trim()});
    assert!(b.request(&trimmed.to_string(), 0)["error"].is_string());
    let exact = json!({"action":"unlock","recovery_key":padded});
    assert_eq!(b.request(&exact.to_string(), 1)["ok"]["legacy"], true);
}
