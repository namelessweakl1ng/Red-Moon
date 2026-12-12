use base64::{engine::general_purpose::STANDARD, Engine};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use red_moon_core::{
    api::{Backend, Request},
    recovery,
    vault::Authorization,
    Error,
};
use secrecy::{ExposeSecret, SecretString};
use serde_json::{json, Value};
use std::{
    path::PathBuf,
    sync::{Mutex, OnceLock},
};
use zeroize::Zeroizing;
/// The Android app has no master password. A vault is opened by a fingerprint-released key, or
/// by its recovery key. Vaults and backups made with a master password still open with it once,
/// and the app then moves them to a recovery key.
pub struct Bridge {
    backend: Backend,
    directory: PathBuf,
    /// A recovery key shown to the user but not yet committed. It only takes effect after the user
    /// confirms they saved it, so leaving the screen never strands a vault behind an unseen key.
    pending: Option<SecretString>,
}
fn text<'a>(v: &'a Value, names: &[&str]) -> Option<&'a str> {
    names.iter().find_map(|n| v[*n].as_str())
}
fn decode_key(encoded: Option<&str>) -> red_moon_core::Result<Zeroizing<Vec<u8>>> {
    let encoded = encoded.ok_or(Error::Authentication)?;
    if encoded.len() > 64 {
        return Err(Error::Authentication);
    }
    let key = Zeroizing::new(
        STANDARD
            .decode(encoded)
            .map_err(|_| Error::Authentication)?,
    );
    if key.len() != 32 {
        return Err(Error::Authentication);
    }
    Ok(key)
}
impl Bridge {
    pub fn open(path: PathBuf) -> Result<Self, String> {
        let directory = path.parent().ok_or("Invalid storage path")?.to_owned();
        Ok(Self {
            backend: Backend::open(path).map_err(|e| e.to_string())?,
            directory,
            pending: None,
        })
    }
    fn new_pending(&mut self) -> red_moon_core::Result<Value> {
        let key = recovery::generate()?;
        let shown = json!({"recovery_key":key.expose_secret()});
        self.pending = Some(key);
        Ok(shown)
    }
    fn take_pending(&mut self) -> red_moon_core::Result<SecretString> {
        self.pending
            .take()
            .ok_or(Error::Invalid("recovery key expired; start again"))
    }
    pub fn request(&mut self, input: &str, now: u64) -> Value {
        let result = (|| -> red_moon_core::Result<Value> {
            if input.len() > 24 * 1024 * 1024 {
                return Err(Error::Format);
            }
            let v: Value = serde_json::from_str(input)?;
            match v["action"].as_str() {
                Some("create") => {
                    if self.backend.vault.exists() {
                        return Err(Error::Invalid("vault already exists"));
                    }
                    self.new_pending()
                }
                Some("create_confirm") => {
                    if self.backend.vault.exists() {
                        return Err(Error::Invalid("vault already exists"));
                    }
                    let key = self.take_pending()?;
                    self.backend.vault.create(&key)?;
                    self.backend.start(now)?;
                    Ok(json!({"generation":self.backend.session.generation}))
                }
                Some("unlock") => {
                    self.pending = None;
                    let secret = Zeroizing::new(
                        text(&v, &["recovery_key", "password"])
                            .ok_or(Error::Authentication)?
                            .to_owned(),
                    );
                    self.backend.session.lock();
                    let is_recovery_key = self.backend.vault.unlock_recovery(&secret)?;
                    self.backend.start(now)?;
                    Ok(
                        json!({"generation":self.backend.session.generation,"legacy":!is_recovery_key}),
                    )
                }
                Some("recovery_key_new") => {
                    self.backend.guard(now)?;
                    self.new_pending()
                }
                Some("recovery_key_confirm") => {
                    self.backend.guard(now)?;
                    let key = self.take_pending()?;
                    self.backend.vault.rekey(&key)?;
                    self.backend.start(now)?;
                    Ok(json!({"generation":self.backend.session.generation}))
                }
                Some("biometric_key") => {
                    self.backend.guard(now)?;
                    let key = self.backend.vault.current_key()?;
                    Ok(json!({"key":STANDARD.encode(&*key)}))
                }
                Some("biometric_unlock") => {
                    self.pending = None;
                    let key = decode_key(v["key"].as_str())?;
                    self.backend.session.lock();
                    // A distinct error lets the app retire a fingerprint key that no longer
                    // matches the vault (after a new recovery key or a restore).
                    self.backend
                        .vault
                        .unlock_with_key(&key)
                        .map_err(|e| match e {
                            Error::Authentication => Error::Invalid("stale fingerprint key"),
                            e => e,
                        })?;
                    self.backend.start(now)?;
                    Ok(json!({"generation":self.backend.session.generation}))
                }
                Some("delete_vault") => {
                    self.backend.guard(now)?;
                    if v["key"].is_string() {
                        let key = decode_key(v["key"].as_str())?;
                        self.backend.vault.delete_vault_with_key(&key)?;
                    } else {
                        let secret = Zeroizing::new(
                            text(&v, &["recovery_key", "password"])
                                .ok_or(Error::Authentication)?
                                .to_owned(),
                        );
                        self.backend.vault.delete_vault_recovery(&secret)?;
                    }
                    self.pending = None;
                    self.backend.session.lock();
                    Ok(Value::Null)
                }
                Some("change_password") | Some("biometric_enroll") => Err(Error::Invalid(
                    "master passwords are no longer used; use your recovery key",
                )),
                Some("backup") => {
                    self.backend.guard(now)?;
                    Ok(json!({"data":STANDARD.encode(self.backend.vault.backup_snapshot()?)}))
                }
                Some("restore") => {
                    let data = STANDARD
                        .decode(v["data"].as_str().ok_or(Error::Format)?)
                        .map_err(|_| Error::Format)?;
                    if data.len() > red_moon_core::crypto::MAX_FILE {
                        return Err(Error::Format);
                    }
                    let backup_secret = Zeroizing::new(
                        text(&v, &["recovery_key", "password"])
                            .ok_or(Error::Authentication)?
                            .to_owned(),
                    );
                    let current = v["current"].as_str().map(|c| Zeroizing::new(c.to_owned()));
                    let current_key = match v["current_key"].as_str() {
                        Some(key) => Some(decode_key(Some(key))?),
                        None => None,
                    };
                    let unlocked =
                        self.backend.check(now) && self.backend.vault.document().is_ok();
                    let authorization = if unlocked {
                        Authorization::Unlocked
                    } else if let Some(key) = &current_key {
                        Authorization::Key(key.as_slice())
                    } else if let Some(c) = &current {
                        Authorization::Secret(c.as_str())
                    } else {
                        Authorization::None
                    };
                    let name = red_moon_core::crypto::random::<16>()?
                        .iter()
                        .map(|b| format!("{b:02x}"))
                        .collect::<String>();
                    let path = self.directory.join(format!(".restore-{name}.rm"));
                    red_moon_core::storage::copy_new(&data, &path)?;
                    let restored =
                        self.backend
                            .vault
                            .restore_with(&path, &backup_secret, authorization);
                    let _ = std::fs::remove_file(path);
                    let is_recovery_key = restored?;
                    self.pending = None;
                    self.backend.start(now)?;
                    let document = self.backend.vault.document()?;
                    Ok(json!({
                        "record_count":document.entries.len()+document.records.len(),
                        "category_count":document.categories.len(),
                        "legacy":!is_recovery_key,
                    }))
                }
                Some("copy_password") | Some("copy_username") => {
                    let p = self.backend.secret(
                        v["id"].as_str().ok_or(Error::Format)?,
                        now,
                        v["action"] == "copy_password",
                    )?;
                    Ok(json!({"text":p.expose_secret()}))
                }
                action => {
                    if action == Some("lock") {
                        self.pending = None;
                    }
                    self.backend
                        .execute(serde_json::from_str::<Request>(input)?, now)
                }
            }
        })();
        match result {
            Ok(v) => json!({"ok":v}),
            Err(Error::Authentication) => {
                json!({"error":"Incorrect recovery key, or the vault is damaged."})
            }
            Err(e) => json!({"error":e.to_string()}),
        }
    }
}
static BRIDGE: OnceLock<Mutex<Bridge>> = OnceLock::new();
fn output(env: &mut JNIEnv<'_>, value: String) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}
#[no_mangle]
pub extern "system" fn Java_com_redmoon_vault_NativeVault_initialize(
    mut env: JNIEnv,
    _: JClass,
    path: JString,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if BRIDGE.get().is_some() {
            return json!({"ok":true});
        }
        let path: String = match env.get_string(&path) {
            Ok(p) => p.into(),
            Err(_) => return json!({"error":"Invalid storage path"}),
        };
        match Bridge::open(PathBuf::from(path)) {
            Ok(b) => {
                let _ = BRIDGE.set(Mutex::new(b));
                json!({"ok":true})
            }
            Err(e) => json!({"error":e}),
        }
    }))
    .unwrap_or_else(|_| json!({"error":"Vault initialization failed"}));
    output(&mut env, result.to_string())
}
#[no_mangle]
pub extern "system" fn Java_com_redmoon_vault_NativeVault_request(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
    now: jni::sys::jlong,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let input: Zeroizing<String> = match env.get_string(&input) {
            Ok(s) => Zeroizing::new(s.into()),
            Err(_) => return json!({"error":"Invalid request"}),
        };
        match BRIDGE.get().and_then(|m| m.lock().ok()) {
            Some(mut b) => b.request(&input, now.max(0) as u64),
            None => json!({"error":"Vault unavailable"}),
        }
    }))
    .unwrap_or_else(|_| json!({"error":"Vault operation failed safely"}));
    output(&mut env, result.to_string())
}
