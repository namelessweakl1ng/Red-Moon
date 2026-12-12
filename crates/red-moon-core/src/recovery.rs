//! Recovery keys replace the master password on passwordless (biometric) vaults.
//!
//! A recovery key is 32 random characters from an unambiguous 32-symbol alphabet (160 bits),
//! shown to the user once as eight hyphenated groups. It is used exactly where a master password
//! used to be: as the Argon2id input of the existing vault format. Backups therefore stay
//! independently decryptable with the recovery key, without the phone's Keystore.
use crate::{crypto, Result};
use secrecy::{ExposeSecret, SecretString};
use zeroize::Zeroizing;

const ALPHABET: &[u8; 32] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
const GROUP: usize = 4;
pub const LENGTH: usize = 32;

/// Generates a fresh recovery key in its canonical display form.
pub fn generate() -> Result<SecretString> {
    let bytes = Zeroizing::new(crypto::random::<LENGTH>()?);
    // 256 is a multiple of 32, so masking keeps every symbol equally likely.
    let chars: Zeroizing<Vec<u8>> =
        Zeroizing::new(bytes.iter().map(|b| ALPHABET[(b & 31) as usize]).collect());
    Ok(canonical(&chars))
}

fn canonical(chars: &[u8]) -> SecretString {
    let mut out = String::with_capacity(LENGTH + LENGTH / GROUP);
    for (i, c) in chars.iter().enumerate() {
        if i > 0 && i % GROUP == 0 {
            out.push('-');
        }
        out.push(*c as char);
    }
    SecretString::new(out)
}

/// Accepts a typed recovery key with any case, spaces or hyphens. Returns its canonical form,
/// or None when the text is not a recovery key.
pub fn normalize(input: &str) -> Option<SecretString> {
    let mut chars = Zeroizing::new(Vec::with_capacity(LENGTH));
    for c in input.chars() {
        if c == '-' || c.is_whitespace() {
            continue;
        }
        let upper = c.to_ascii_uppercase();
        if !upper.is_ascii() || !ALPHABET.contains(&(upper as u8)) || chars.len() == LENGTH {
            return None;
        }
        chars.push(upper as u8);
    }
    (chars.len() == LENGTH).then(|| canonical(&chars))
}

/// Secrets to try for user input, in order. The flag is true for a recovery key and false for
/// the raw text, which is how vaults and backups made before recovery keys (with a master
/// password) are still opened.
pub fn candidates(input: &str) -> Vec<(SecretString, bool)> {
    let mut list = Vec::with_capacity(2);
    if let Some(key) = normalize(input) {
        let identical = key.expose_secret() == input;
        list.push((key, true));
        if identical {
            return list;
        }
    }
    list.push((SecretString::new(input.to_owned()), false));
    list
}
