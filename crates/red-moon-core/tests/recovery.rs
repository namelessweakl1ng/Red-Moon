use red_moon_core::{
    recovery,
    vault::{Authorization, VaultService},
};
use secrecy::{ExposeSecret, SecretString};
#[test]
fn generated_keys_are_canonical_unique_and_unambiguous() {
    let a = recovery::generate().unwrap();
    let b = recovery::generate().unwrap();
    assert_ne!(a.expose_secret(), b.expose_secret());
    let groups: Vec<&str> = a.expose_secret().split('-').collect();
    assert_eq!(groups.len(), 8);
    assert!(groups.iter().all(|g| g.len() == 4));
    assert!(!a.expose_secret().contains(|c: char| "01IO".contains(c)));
    let normalized = recovery::normalize(a.expose_secret()).unwrap();
    assert_eq!(normalized.expose_secret(), a.expose_secret());
}
#[test]
fn normalize_accepts_spacing_and_case_but_rejects_other_text() {
    let key = "ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789";
    let typed = " abcd efgh-jklm npqr stuvwxyz 2345 6789 ";
    assert_eq!(recovery::normalize(typed).unwrap().expose_secret(), key);
    assert!(recovery::normalize("ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345").is_none());
    assert!(recovery::normalize("ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-67890").is_none());
    assert!(recovery::normalize("ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-678O").is_none());
    assert!(recovery::normalize("a long old master password").is_none());
    let both = recovery::candidates(typed);
    assert_eq!(both.len(), 2);
    assert!(both[0].1 && !both[1].1);
    assert_eq!(recovery::candidates(key).len(), 1);
    assert!(!recovery::candidates("a long old master password")[0].1);
}
#[test]
fn recovery_key_vault_rekeys_and_restores_without_a_master_password() {
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("vault.rm");
    let key = recovery::generate().unwrap();
    let mut v = VaultService::open(path.clone()).unwrap();
    v.create(&key).unwrap();
    let snapshot = v.backup_snapshot().unwrap();
    let fingerprint = v.current_key().unwrap();
    v.lock();
    assert!(v.current_key().is_err());
    assert!(v.unlock_recovery(&key.expose_secret().to_lowercase()).unwrap());
    let next = recovery::generate().unwrap();
    v.rekey(&next).unwrap();
    assert_ne!(*v.current_key().unwrap(), *fingerprint);
    v.lock();
    assert!(v.unlock_recovery(key.expose_secret()).is_err());
    assert!(v.unlock_with_key(&fingerprint).is_err());
    assert!(v.unlock_recovery(next.expose_secret()).unwrap());
    let src = d.path().join("backup.rm");
    std::fs::write(&src, snapshot).unwrap();
    // The old backup still opens with the key it was made with.
    v.lock();
    assert!(v
        .restore_with(&src, key.expose_secret(), Authorization::None)
        .is_err());
    assert!(v
        .restore_with(&src, key.expose_secret(), Authorization::Secret(next.expose_secret().as_str()))
        .unwrap());
    assert!(v
        .restore_with(&src, key.expose_secret(), Authorization::Unlocked)
        .unwrap());
}
#[test]
fn master_password_vault_is_reported_as_legacy() {
    let d = tempfile::tempdir().unwrap();
    let mut v = VaultService::open(d.path().join("vault.rm")).unwrap();
    let password = SecretString::new("an older long master password".into());
    v.create(&password).unwrap();
    v.lock();
    assert!(!v.unlock_recovery("an older long master password").unwrap());
    v.rekey(&recovery::generate().unwrap()).unwrap();
    v.lock();
    assert!(v.unlock_recovery("an older long master password").is_err());
}
