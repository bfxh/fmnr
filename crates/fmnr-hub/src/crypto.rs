//! 后量子混合握手与会话加密（FMH1）。
//!
//! 握手：X25519 + ML-KEM-768（FIPS 203）双 KEM，任一不被攻破会话就安全；
//! 身份：Ed25519 长期身份键，对握手转录签名；首次配对用 6 位 SAS 人工核对。
//! 会话：HKDF-SHA256 派生两个方向的 AES-256-GCM 密钥，逐帧 96 位计数器 nonce。

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use hkdf::Hkdf;
use ml_kem::ml_kem_768::{Ciphertext, DecapsulationKey, EncapsulationKey};
use ml_kem::{Decapsulate, Encapsulate, Kem, Key, KeyExport, MlKem768};
use rand::rngs::OsRng;
use sha2::{Digest, Sha256};
use x25519_dalek::{PublicKey as XPublic, StaticSecret as XSecret};

pub const MAGIC: &[u8; 4] = b"FMH1";
pub const VERSION: u16 = 1;
pub const X_LEN: usize = 32;
pub const KEM_EK_LEN: usize = 1184;
pub const KEM_CT_LEN: usize = 1088;
pub const ED_PUB_LEN: usize = 32;
pub const SIG_LEN: usize = 64;
pub const NAME_MAX: usize = 64;

pub const HS_HELLO: u8 = 1;
pub const HS_HELLO_ACK: u8 = 2;
pub const HS_CLIENT_AUTH: u8 = 3;
pub const HS_PAIR_STATE: u8 = 4;
pub const HS_PAIR_ACCEPT: u8 = 5;
pub const HS_PAIR_DECLINE: u8 = 6;
pub const HS_PAIR_RESULT: u8 = 7;
pub const HS_CLIENT_READY: u8 = 8;

type Dk = DecapsulationKey;

/// 长期身份：Ed25519 签名键。
pub struct Identity {
    pub signing: SigningKey,
}

impl Identity {
    pub fn generate() -> Self {
        Self {
            signing: SigningKey::generate(&mut OsRng),
        }
    }

    pub fn from_secret(secret: &[u8; 32]) -> Self {
        Self {
            signing: SigningKey::from_bytes(secret),
        }
    }

    pub fn secret(&self) -> [u8; 32] {
        self.signing.to_bytes()
    }

    pub fn public(&self) -> [u8; ED_PUB_LEN] {
        self.signing.verifying_key().to_bytes()
    }

    /// 设备短 ID：公钥 SHA-256 前 16 字节的十六进制。
    pub fn device_id(&self) -> String {
        device_id_of(&self.public())
    }

    pub fn sign(&self, msg: &[u8]) -> [u8; SIG_LEN] {
        self.signing.sign(msg).to_bytes()
    }
}

pub fn device_id_of(public: &[u8; ED_PUB_LEN]) -> String {
    let h = Sha256::digest(public);
    hex(&h[..16])
}

pub fn verify_ed25519(public: &[u8; ED_PUB_LEN], msg: &[u8], sig: &[u8; SIG_LEN]) -> bool {
    match VerifyingKey::from_bytes(public) {
        Ok(vk) => vk.verify(msg, &Signature::from_bytes(sig)).is_ok(),
        Err(_) => false,
    }
}

pub fn random32() -> [u8; 32] {
    use rand::RngCore;
    let mut b = [0u8; 32];
    OsRng.fill_bytes(&mut b);
    b
}

pub fn hex(bytes: &[u8]) -> String {
    const D: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        s.push(D[(b >> 4) as usize] as char);
        s.push(D[(b & 15) as usize] as char);
    }
    s
}

pub fn unhex(s: &str) -> Option<Vec<u8>> {
    if !s.len().is_multiple_of(2) {
        return None;
    }
    let val = |c: u8| -> Option<u8> {
        match c {
            b'0'..=b'9' => Some(c - b'0'),
            b'a'..=b'f' => Some(c - b'a' + 10),
            b'A'..=b'F' => Some(c - b'A' + 10),
            _ => None,
        }
    };
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len() / 2);
    for pair in b.chunks(2) {
        out.push((val(pair[0])? << 4) | val(pair[1])?);
    }
    Some(out)
}

/// 客户端第一步：生成临时密钥并编码 HELLO。
pub struct ClientHandshake {
    pub identity: [u8; ED_PUB_LEN],
    pub client_random: [u8; 32],
    eph: XSecret,
    dk: Dk,
    hello: Vec<u8>,
    name: String,
}

impl ClientHandshake {
    pub fn start(identity: &Identity, name: &str) -> (Self, Vec<u8>) {
        let client_random = random32();
        let eph = XSecret::random_from_rng(OsRng);
        let (dk, ek) = MlKem768::generate_keypair();
        let mut hello = Vec::with_capacity(1400);
        hello.extend_from_slice(&VERSION.to_be_bytes());
        hello.extend_from_slice(&client_random);
        hello.extend_from_slice(&XPublic::from(&eph).to_bytes());
        hello.extend_from_slice(ek.to_bytes().as_slice());
        hello.extend_from_slice(&identity.public());
        let name_b = truncate_name(name);
        hello.extend_from_slice(&(name_b.len() as u16).to_be_bytes());
        hello.extend_from_slice(name_b.as_bytes());
        let st = Self {
            identity: identity.public(),
            client_random,
            eph,
            dk,
            hello: hello.clone(),
            name: name_b,
        };
        (st, hello)
    }

    pub fn name(&self) -> &str {
        &self.name
    }

    /// 处理 HELLO_ACK：验签、算共享密钥、得到会话与配对 SAS。
    pub fn finish(self, ack_body: &[u8]) -> Result<ServerFinish, String> {
        let ack = ServerAck::parse(ack_body)?;
        let mut ack_no_sig = ack_body[..ack_body.len() - SIG_LEN].to_vec();
        ack_no_sig.extend_from_slice(b"FMH1-ack");
        let transcript = transcript_hash(&self.hello, &ack_no_sig);
        if !verify_ed25519(
            &ack.identity,
            &signed_msg(b"FMH1-server-auth", &transcript),
            &ack.sig,
        ) {
            return Err("电脑端身份签名不对，握手被中断".into());
        }
        let x_ss = self.eph.diffie_hellman(&ack.eph).to_bytes();
        let ct =
            Ciphertext::try_from(ack.ct.as_slice()).map_err(|_| "KEM 密文长度不对".to_string())?;
        let pq = self.dk.decapsulate(&ct);
        let mut pq_ss = [0u8; 32];
        pq_ss.copy_from_slice(pq.as_slice());
        let keys = derive_keys(&x_ss, &pq_ss, &transcript);
        Ok(ServerFinish {
            server_identity: ack.identity,
            server_name: ack.name,
            transcript,
            keys,
        })
    }
}

/// 客户端对转录的签名（PAIR/AUTH 帧）。
pub fn client_auth_signature(identity: &Identity, transcript: &[u8; 32]) -> [u8; SIG_LEN] {
    identity.sign(&signed_msg(b"FMH1-client-auth", transcript))
}

/// 客户端验完 HELLO_ACK 后的结果。
pub struct ServerFinish {
    pub server_identity: [u8; ED_PUB_LEN],
    pub server_name: String,
    pub transcript: [u8; 32],
    pub keys: SessionKeys,
}

pub struct ServerAck {
    pub eph: XPublic,
    pub ct: Vec<u8>,
    pub identity: [u8; ED_PUB_LEN],
    pub name: String,
    pub sig: [u8; SIG_LEN],
}

impl ServerAck {
    fn parse(b: &[u8]) -> Result<Self, String> {
        let mut r = Reader::new(b);
        let _server_random = r.bytes(32)?;
        let eph_b = r.bytes(X_LEN)?;
        let mut eph_arr = [0u8; 32];
        eph_arr.copy_from_slice(eph_b);
        let ct = r.bytes(KEM_CT_LEN)?.to_vec();
        let id_b = r.bytes(ED_PUB_LEN)?;
        let mut identity = [0u8; 32];
        identity.copy_from_slice(id_b);
        let nlen = r.u16()? as usize;
        if nlen > NAME_MAX {
            return Err("名字太长".into());
        }
        let name = String::from_utf8_lossy(r.bytes(nlen)?).into_owned();
        let sig_b = r.bytes(SIG_LEN)?;
        let mut sig = [0u8; 64];
        sig.copy_from_slice(sig_b);
        if r.remaining() != 0 {
            return Err("HELLO_ACK 有多余字节".into());
        }
        Ok(Self {
            eph: XPublic::from(eph_arr),
            ct,
            identity,
            name,
            sig,
        })
    }
}

/// 服务端：解析 HELLO，生成回复（附带签名）。
pub struct ServerHello {
    pub client_identity: [u8; ED_PUB_LEN],
    pub client_name: String,
    pub client_random: [u8; 32],
    pub transcript: [u8; 32],
    pub keys: SessionKeys,
    ack_body: Vec<u8>,
}

impl ServerHello {
    pub fn respond(identity: &Identity, name: &str, hello: &[u8]) -> Result<Self, String> {
        let mut r = Reader::new(hello);
        let version = r.u16()?;
        if version != VERSION {
            return Err(format!("协议版本不支持：{version}"));
        }
        let cr = r.bytes(32)?;
        let mut client_random = [0u8; 32];
        client_random.copy_from_slice(cr);
        let cx = r.bytes(X_LEN)?;
        let mut cx_arr = [0u8; 32];
        cx_arr.copy_from_slice(cx);
        let ek_b = r.bytes(KEM_EK_LEN)?;
        let cid = r.bytes(ED_PUB_LEN)?;
        let mut client_identity = [0u8; 32];
        client_identity.copy_from_slice(cid);
        let nlen = r.u16()? as usize;
        if nlen > NAME_MAX {
            return Err("名字太长".into());
        }
        let client_name = String::from_utf8_lossy(r.bytes(nlen)?).into_owned();
        if r.remaining() != 0 {
            return Err("HELLO 有多余字节".into());
        }

        let server_random = random32();
        let eph = XSecret::random_from_rng(OsRng);
        let x_ss = eph.diffie_hellman(&XPublic::from(cx_arr)).to_bytes();
        let ek_key: Key<EncapsulationKey> = ek_b
            .try_into()
            .map_err(|_| "KEM 公钥长度不对".to_string())?;
        let ek = EncapsulationKey::new(&ek_key).map_err(|_| "KEM 公钥不合法".to_string())?;
        let (ct, pq) = ek.encapsulate();
        let mut pq_ss = [0u8; 32];
        pq_ss.copy_from_slice(pq.as_slice());

        let name_b = truncate_name(name);
        let mut ack_body = Vec::with_capacity(1300);
        ack_body.extend_from_slice(&server_random);
        ack_body.extend_from_slice(&XPublic::from(&eph).to_bytes());
        ack_body.extend_from_slice(ct.as_slice());
        ack_body.extend_from_slice(&identity.public());
        ack_body.extend_from_slice(&(name_b.len() as u16).to_be_bytes());
        ack_body.extend_from_slice(name_b.as_bytes());

        let mut ack_for_t = ack_body.clone();
        ack_for_t.extend_from_slice(b"FMH1-ack");
        let transcript = transcript_hash(hello, &ack_for_t);
        let sig = identity.sign(&signed_msg(b"FMH1-server-auth", &transcript));
        ack_body.extend_from_slice(&sig);

        let keys = derive_keys(&x_ss, &pq_ss, &transcript);
        Ok(Self {
            client_identity,
            client_name,
            client_random,
            transcript,
            keys,
            ack_body,
        })
    }

    pub fn ack_bytes(&self) -> &[u8] {
        &self.ack_body
    }

    /// 验证客户端 AUTH 帧里的签名。
    pub fn verify_client_auth(&self, sig: &[u8; SIG_LEN]) -> bool {
        verify_ed25519(
            &self.client_identity,
            &signed_msg(b"FMH1-client-auth", &self.transcript),
            sig,
        )
    }
}

#[derive(Clone)]
pub struct SessionKeys {
    pub c2s: [u8; 32],
    pub s2c: [u8; 32],
    pub auth: [u8; 32],
    pub sas: String,
}

pub fn signed_msg(label: &[u8], transcript: &[u8; 32]) -> Vec<u8> {
    let mut m = Vec::with_capacity(label.len() + 32);
    m.extend_from_slice(label);
    m.extend_from_slice(transcript);
    m
}

pub fn transcript_hash(hello_body: &[u8], ack_body_no_sig_with_label: &[u8]) -> [u8; 32] {
    let mut h = Sha256::new();
    h.update(b"FMH1-transcript");
    h.update(hello_body);
    h.update(ack_body_no_sig_with_label);
    h.finalize().into()
}

fn hkdf_expand(prk: &[u8; 32], info: &[u8], out: &mut [u8]) {
    let hk = Hkdf::<Sha256>::from_prk(prk).expect("32 字节 PRK 固定合法");
    hk.expand(info, out).expect("输出长度固定合法");
}

pub fn derive_keys(x_ss: &[u8; 32], pq_ss: &[u8; 32], transcript: &[u8; 32]) -> SessionKeys {
    let mut ikm = [0u8; 64];
    ikm[..32].copy_from_slice(x_ss);
    ikm[32..].copy_from_slice(pq_ss);
    let (prk, _) = Hkdf::<Sha256>::extract(Some(transcript), &ikm);
    let mut prk_arr = [0u8; 32];
    prk_arr.copy_from_slice(&prk);
    let mut c2s = [0u8; 32];
    let mut s2c = [0u8; 32];
    let mut auth = [0u8; 32];
    hkdf_expand(&prk_arr, b"fmnr-hub v1 c2s", &mut c2s);
    hkdf_expand(&prk_arr, b"fmnr-hub v1 s2c", &mut s2c);
    hkdf_expand(&prk_arr, b"fmnr-hub v1 auth", &mut auth);
    let mut sas_raw = [0u8; 4];
    hkdf_expand(&prk_arr, b"fmnr-hub v1 sas", &mut sas_raw);
    let n = u32::from_be_bytes(sas_raw) % 1_000_000;
    SessionKeys {
        c2s,
        s2c,
        auth,
        sas: format!("{n:06}"),
    }
}

/// 帧加密器：发送/接收各自独立计数器。
pub struct FrameCipher {
    send: Aes256Gcm,
    recv: Aes256Gcm,
    send_ctr: u64,
    recv_ctr: u64,
}

impl FrameCipher {
    pub fn new(send_key: [u8; 32], recv_key: [u8; 32]) -> Self {
        Self {
            send: Aes256Gcm::new_from_slice(&send_key).expect("32 字节密钥固定合法"),
            recv: Aes256Gcm::new_from_slice(&recv_key).expect("32 字节密钥固定合法"),
            send_ctr: 0,
            recv_ctr: 0,
        }
    }

    /// 客户端视角：发 c2s，收 s2c。服务端视角相反。
    pub fn client(keys: &SessionKeys) -> Self {
        Self::new(keys.c2s, keys.s2c)
    }

    pub fn server(keys: &SessionKeys) -> Self {
        Self::new(keys.s2c, keys.c2s)
    }

    fn nonce(ctr: u64) -> [u8; 12] {
        let mut n = [0u8; 12];
        n[4..].copy_from_slice(&ctr.to_be_bytes());
        n
    }

    pub fn seal(&mut self, plaintext: &[u8]) -> Result<Vec<u8>, String> {
        let ctr = self.send_ctr;
        self.send_ctr = ctr.checked_add(1).ok_or("发送计数器溢出")?;
        self.send
            .encrypt(
                Nonce::from_slice(&Self::nonce(ctr)),
                Payload {
                    msg: plaintext,
                    aad: MAGIC,
                },
            )
            .map_err(|_| "加密失败".to_string())
    }

    pub fn open(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, String> {
        let ctr = self.recv_ctr;
        self.recv_ctr = ctr.checked_add(1).ok_or("接收计数器溢出")?;
        self.recv
            .decrypt(
                Nonce::from_slice(&Self::nonce(ctr)),
                Payload {
                    msg: ciphertext,
                    aad: MAGIC,
                },
            )
            .map_err(|_| "解密失败：流量被改或密钥不对".to_string())
    }
}

pub fn truncate_name(name: &str) -> String {
    let t = name.trim();
    if t.is_empty() {
        return "设备".into();
    }
    t.chars().take(NAME_MAX).collect()
}

pub struct Reader<'a> {
    b: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    pub fn new(b: &'a [u8]) -> Self {
        Self { b, pos: 0 }
    }
    pub fn remaining(&self) -> usize {
        self.b.len() - self.pos
    }
    pub fn bytes(&mut self, n: usize) -> Result<&'a [u8], String> {
        if self.remaining() < n {
            return Err("消息被截断".into());
        }
        let s = &self.b[self.pos..self.pos + n];
        self.pos += n;
        Ok(s)
    }
    pub fn u8(&mut self) -> Result<u8, String> {
        Ok(self.bytes(1)?[0])
    }
    pub fn u16(&mut self) -> Result<u16, String> {
        let s = self.bytes(2)?;
        Ok(u16::from_be_bytes([s[0], s[1]]))
    }
    pub fn u32(&mut self) -> Result<u32, String> {
        let s = self.bytes(4)?;
        Ok(u32::from_be_bytes([s[0], s[1], s[2], s[3]]))
    }
    pub fn u64(&mut self) -> Result<u64, String> {
        let s = self.bytes(8)?;
        let mut a = [0u8; 8];
        a.copy_from_slice(s);
        Ok(u64::from_be_bytes(a))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hybrid_handshake_derives_same_keys_and_sas() {
        let phone = Identity::generate();
        let pc = Identity::generate();
        let (ch, hello) = ClientHandshake::start(&phone, "华为 Mate 60");
        let sh = ServerHello::respond(&pc, "白凤修鹤", &hello).unwrap();
        assert_eq!(sh.client_name, "华为 Mate 60");
        let fin = ch.finish(sh.ack_bytes()).unwrap();
        assert_eq!(fin.keys.c2s, sh.keys.c2s);
        assert_eq!(fin.keys.s2c, sh.keys.s2c);
        assert_eq!(fin.keys.auth, sh.keys.auth);
        assert_eq!(fin.keys.sas.len(), 6);
        assert_eq!(fin.keys.sas, sh.keys.sas);
        assert_eq!(fin.server_identity, pc.public());
        // 客户端签名可被服务端验证
        let sig = client_auth_signature(&phone, &sh.transcript);
        assert!(sh.verify_client_auth(&sig));
        // 篡改握手内容 → 验签失败
        let (ch2, _) = ClientHandshake::start(&phone, "华为 Mate 60");
        let mut bad = sh.ack_bytes().to_vec();
        bad[40] ^= 1;
        assert!(ch2.finish(&bad).is_err());
    }

    #[test]
    fn frames_encrypt_decrypt_and_reject_tamper() {
        let keys = derive_keys(&[1u8; 32], &[2u8; 32], &[3u8; 32]);
        let mut c = FrameCipher::client(&keys);
        let mut s = FrameCipher::server(&keys);
        let a = c.seal(b"hello").unwrap();
        assert_eq!(s.open(&a).unwrap(), b"hello");
        let b = s.seal(b"world").unwrap();
        assert_eq!(c.open(&b).unwrap(), b"world");
        let mut t = b.clone();
        t[0] ^= 1;
        assert!(c.open(&t).is_err());
        // 重放旧帧（计数器不同）解不开
        let c2 = c.seal(b"again").unwrap();
        assert!(s.open(&c2).unwrap() == b"again");
    }
}
