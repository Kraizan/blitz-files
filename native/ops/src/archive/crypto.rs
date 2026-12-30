//! The two ways ZIP files are locked: the old ZIP cipher and WinZip's AES. The algorithms come
//! from the RustCrypto crates; only the way ZIP puts them together is here.

use aes::cipher::{BlockCipherEncrypt, KeyInit};
use hmac::{Hmac, Mac};
use sha1::Sha1;

const AES_BLOCK: usize = 16;
const PBKDF_ROUNDS: u32 = 1000;
pub(super) const CLASSIC_HEADER: usize = 12;
pub(super) const AES_VERIFY: usize = 2;
pub(super) const AES_TAG: usize = 10;

pub(super) fn salt_len(strength: u8) -> usize {
    4 + 4 * usize::from(strength)
}

fn crc_step(crc: u32, byte: u8) -> u32 {
    let mut c = (crc ^ u32::from(byte)) & 0xFF;
    for _ in 0..8 {
        c = if c & 1 != 0 { 0xEDB8_8320 ^ (c >> 1) } else { c >> 1 };
    }
    c ^ (crc >> 8)
}

pub(super) struct Classic([u32; 3]);

impl Classic {
    pub(super) fn new(password: &[u8]) -> Classic {
        let mut keys = Classic([0x1234_5678, 0x2345_6789, 0x3456_7890]);
        password.iter().for_each(|&b| keys.update(b));
        keys
    }

    fn update(&mut self, plain: u8) {
        let k = &mut self.0;
        k[0] = crc_step(k[0], plain);
        k[1] = k[1].wrapping_add(k[0] & 0xFF).wrapping_mul(134_775_813).wrapping_add(1);
        k[2] = crc_step(k[2], (k[1] >> 24) as u8);
    }

    pub(super) fn decrypt(&mut self, data: &mut [u8]) {
        for byte in data {
            let t = self.0[2] | 2;
            *byte ^= (t.wrapping_mul(t ^ 1) >> 8) as u8;
            self.update(*byte);
        }
    }
}

enum Cipher {
    Small(aes::Aes128),
    Middle(aes::Aes192),
    Large(aes::Aes256),
}

/// AES in counter mode, the counter little-endian and starting at 1, with a tag over the data
/// as stored.
pub(super) struct Aes {
    cipher: Cipher,
    counter: u128,
    pad: [u8; AES_BLOCK],
    used: usize,
    mac: Hmac<Sha1>,
}

impl Aes {
    /// The keys for `password`, and the two bytes that say whether it is the right one.
    pub(super) fn new(password: &[u8], salt: &[u8], strength: u8) -> Option<(Aes, [u8; 2])> {
        let key_len = 8 + 8 * usize::from(strength);
        let mut keys = vec![0; key_len * 2 + AES_VERIFY];
        pbkdf2::pbkdf2::<Hmac<Sha1>>(password, salt, PBKDF_ROUNDS, &mut keys).ok()?;
        let key = &keys[..key_len];
        let cipher = match strength {
            1 => Cipher::Small(aes::Aes128::new_from_slice(key).ok()?),
            2 => Cipher::Middle(aes::Aes192::new_from_slice(key).ok()?),
            _ => Cipher::Large(aes::Aes256::new_from_slice(key).ok()?),
        };
        let mac = <Hmac<Sha1> as hmac::KeyInit>::new_from_slice(&keys[key_len..key_len * 2]).ok()?;
        let verify = [keys[key_len * 2], keys[key_len * 2 + 1]];
        Some((Aes { cipher, counter: 0, pad: [0; AES_BLOCK], used: AES_BLOCK, mac }, verify))
    }

    pub(super) fn decrypt(&mut self, data: &mut [u8]) {
        self.mac.update(data);
        for byte in data {
            if self.used == AES_BLOCK {
                self.counter += 1;
                let mut block = self.counter.to_le_bytes().into();
                match &self.cipher {
                    Cipher::Small(c) => c.encrypt_block(&mut block),
                    Cipher::Middle(c) => c.encrypt_block(&mut block),
                    Cipher::Large(c) => c.encrypt_block(&mut block),
                }
                self.pad = block.into();
                self.used = 0;
            }
            *byte ^= self.pad[self.used];
            self.used += 1;
        }
    }

    pub(super) fn matches(self, tag: &[u8]) -> bool {
        self.mac.verify_truncated_left(tag).is_ok()
    }
}
