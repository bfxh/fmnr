package dev.fmnr.hub;

import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor;
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters;
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator;
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters;
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters;
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * FMH1 密码学：X25519 + ML-KEM-768 混合握手、Ed25519 身份、HKDF-SHA256、AES-256-GCM 帧。
 * 与 Rust crate fmnr-hub 的 crypto.rs 逐字节一致。
 */
public final class Crypto {
    public static final int VERSION = 1;
    public static final int KEM_EK_LEN = 1184;
    public static final int KEM_CT_LEN = 1088;
    public static final int SIG_LEN = 64;
    public static final int NAME_MAX = 64;

    public static final int HS_HELLO = 1;
    public static final int HS_HELLO_ACK = 2;
    public static final int HS_CLIENT_AUTH = 3;
    public static final int HS_PAIR_STATE = 4;
    public static final int HS_PAIR_ACCEPT = 5;
    public static final int HS_PAIR_DECLINE = 6;
    public static final int HS_PAIR_RESULT = 7;
    public static final int HS_CLIENT_READY = 8;

    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Crypto() {}

    public static byte[] random(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }

    public static String hex(byte[] b) {
        char[] out = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xff;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 15];
        }
        return new String(out);
    }

    public static byte[] unhex(String s) {
        if (s == null || (s.length() & 1) != 0) return null;
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (byte[] p : parts) md.update(p);
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] hmacSha256(byte[] key, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            for (byte[] p : parts) mac.update(p);
            return mac.doFinal();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(n);
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    public static String truncateName(String name) {
        String t = name == null ? "" : name.trim();
        if (t.isEmpty()) return "设备";
        int count = t.codePointCount(0, t.length());
        if (count <= NAME_MAX) return t;
        return t.substring(0, t.offsetByCodePoints(0, NAME_MAX));
    }

    public static String deviceIdOf(byte[] pub) {
        return hex(Arrays.copyOf(sha256(pub), 16));
    }

    public static boolean verifyEd25519(byte[] pub, byte[] msg, byte[] sig) {
        try {
            Ed25519Signer v = new Ed25519Signer();
            v.init(false, new Ed25519PublicKeyParameters(pub, 0));
            v.update(msg, 0, msg.length);
            return v.verifySignature(sig);
        } catch (Exception e) {
            return false;
        }
    }

    /** 长期身份：Ed25519（32 字节种子）。 */
    public static final class Identity {
        public final byte[] seed;
        public final byte[] pub;
        private final Ed25519PrivateKeyParameters priv;

        private Identity(byte[] seed) {
            this.seed = seed;
            this.priv = new Ed25519PrivateKeyParameters(seed, 0);
            this.pub = priv.generatePublicKey().getEncoded();
        }

        public static Identity generate() {
            return new Identity(random(32));
        }

        public static Identity fromSeed(byte[] seed) {
            return new Identity(seed);
        }

        public String deviceId() {
            return deviceIdOf(pub);
        }

        public byte[] sign(byte[] msg) {
            Ed25519Signer s = new Ed25519Signer();
            s.init(true, priv);
            s.update(msg, 0, msg.length);
            return s.generateSignature();
        }
    }

    public static byte[] signedMsg(byte[] label, byte[] transcript) {
        return concat(label, transcript);
    }

    public static byte[] transcriptHash(byte[] hello, byte[] ackNoSigWithLabel) {
        return sha256(utf8("FMH1-transcript"), hello, ackNoSigWithLabel);
    }

    public static final class Session {
        public byte[] c2s;
        public byte[] s2c;
        public String sas;
        public byte[] transcript;
        public byte[] serverPub;
        public String serverName;
    }

    /** HKDF-SHA256 派生会话密钥（与 Rust derive_keys 一致）。 */
    public static Session deriveKeys(byte[] xss, byte[] pqss, byte[] transcript) {
        byte[] ikm = concat(xss, pqss);
        byte[] prk = hmacSha256(transcript, ikm); // salt = transcript
        Session s = new Session();
        s.c2s = hmacSha256(prk, utf8("fmnr-hub v1 c2s"), new byte[]{1});
        s.s2c = hmacSha256(prk, utf8("fmnr-hub v1 s2c"), new byte[]{1});
        byte[] sasRaw = hmacSha256(prk, utf8("fmnr-hub v1 sas"), new byte[]{1});
        long n = (((sasRaw[0] & 0xffL) << 24) | ((sasRaw[1] & 0xffL) << 16)
                | ((sasRaw[2] & 0xffL) << 8) | (sasRaw[3] & 0xffL)) % 1_000_000L;
        s.sas = String.format(java.util.Locale.ROOT, "%06d", n);
        s.transcript = transcript;
        return s;
    }

    /** 客户端握手：生成 HELLO，处理 HELLO_ACK。 */
    public static final class ClientHandshake {
        public final byte[] hello;
        private final byte[] clientRandom = random(32);
        private final X25519PrivateKeyParameters eph = new X25519PrivateKeyParameters(RNG);
        private final AsymmetricCipherKeyPair kem;

        public ClientHandshake(Identity identity, String name) {
            MLKEMKeyPairGenerator gen = new MLKEMKeyPairGenerator();
            gen.init(new MLKEMKeyGenerationParameters(RNG, MLKEMParameters.ml_kem_768));
            this.kem = gen.generateKeyPair();
            MLKEMPublicKeyParameters ek = (MLKEMPublicKeyParameters) kem.getPublic();
            byte[] nameBytes = utf8(truncateName(name));
            ByteArrayOutputStream out = new ByteArrayOutputStream(1400);
            out.write(0);
            out.write(VERSION);
            out.write(clientRandom, 0, 32);
            byte[] xpub = eph.generatePublicKey().getEncoded();
            out.write(xpub, 0, 32);
            byte[] ekBytes = ek.getEncoded();
            out.write(ekBytes, 0, ekBytes.length);
            out.write(identity.pub, 0, 32);
            out.write((nameBytes.length >>> 8) & 0xff);
            out.write(nameBytes.length & 0xff);
            out.write(nameBytes, 0, nameBytes.length);
            this.hello = out.toByteArray();
        }

        public Session finish(byte[] ack) throws Exception {
            if (ack.length < 32 + 32 + KEM_CT_LEN + 32 + 2 + SIG_LEN) {
                throw new IllegalArgumentException("电脑回复太短");
            }
            int p = 0;
            p += 32; // server_random
            byte[] serverX = Arrays.copyOfRange(ack, p, p + 32);
            p += 32;
            byte[] ct = Arrays.copyOfRange(ack, p, p + KEM_CT_LEN);
            p += KEM_CT_LEN;
            byte[] serverPub = Arrays.copyOfRange(ack, p, p + 32);
            p += 32;
            int nlen = ((ack[p] & 0xff) << 8) | (ack[p + 1] & 0xff);
            p += 2;
            if (nlen > NAME_MAX || ack.length < p + nlen + SIG_LEN) {
                throw new IllegalArgumentException("电脑回复格式不对");
            }
            String serverName = new String(ack, p, nlen, StandardCharsets.UTF_8);
            p += nlen;
            byte[] sig = Arrays.copyOfRange(ack, p, p + SIG_LEN);
            if (p + SIG_LEN != ack.length) {
                throw new IllegalArgumentException("电脑回复有多余字节");
            }
            byte[] ackNoSig = Arrays.copyOf(ack, ack.length - SIG_LEN);
            byte[] transcript = transcriptHash(hello, concat(ackNoSig, utf8("FMH1-ack")));
            if (!verifyEd25519(serverPub, signedMsg(utf8("FMH1-server-auth"), transcript), sig)) {
                throw new SecurityException("电脑身份签名不对，握手被中断");
            }
            byte[] xss = new byte[32];
            eph.generateSecret(new X25519PublicKeyParameters(serverX, 0), xss, 0);
            MLKEMPrivateKeyParameters dk = (MLKEMPrivateKeyParameters) kem.getPrivate();
            byte[] pqss = new MLKEMExtractor(dk).extractSecret(ct);
            Session s = deriveKeys(xss, pqss, transcript);
            s.serverPub = serverPub;
            s.serverName = serverName;
            return s;
        }
    }

    public static byte[] clientAuthSignature(Identity identity, byte[] transcript) {
        return identity.sign(signedMsg(utf8("FMH1-client-auth"), transcript));
    }

    /** 帧加密器：发送/接收独立计数器，nonce = 0x00000000 || counter_be64，AAD = "FMH1"。 */
    public static final class FrameCipher {
        private final Cipher sendCipher;
        private final Cipher recvCipher;
        private final SecretKeySpec sKey;
        private final SecretKeySpec rKey;
        private long sendCtr;
        private long recvCtr;
        private final Object sendLock = new Object();
        private final Object recvLock = new Object();
        private final byte[] aad = utf8("FMH1");

        public FrameCipher(byte[] sendKey, byte[] recvKey) throws Exception {
            this.sendCipher = Cipher.getInstance("AES/GCM/NoPadding");
            this.recvCipher = Cipher.getInstance("AES/GCM/NoPadding");
            this.sKey = new SecretKeySpec(sendKey, "AES");
            this.rKey = new SecretKeySpec(recvKey, "AES");
        }

        /** 客户端视角：发 c2s、收 s2c。 */
        public static FrameCipher forClient(Session s) throws Exception {
            return new FrameCipher(s.c2s, s.s2c);
        }

        private static byte[] nonce(long ctr) {
            byte[] n = new byte[12];
            for (int i = 0; i < 8; i++) {
                n[11 - i] = (byte) (ctr >>> (8 * i));
            }
            return n;
        }

        public byte[] seal(byte[] plaintext) throws Exception {
            synchronized (sendLock) {
                sendCipher.init(Cipher.ENCRYPT_MODE, sKey, new GCMParameterSpec(128, nonce(sendCtr)));
                sendCipher.updateAAD(aad);
                sendCtr++;
                return sendCipher.doFinal(plaintext);
            }
        }

        public byte[] open(byte[] ciphertext) throws Exception {
            synchronized (recvLock) {
                recvCipher.init(Cipher.DECRYPT_MODE, rKey, new GCMParameterSpec(128, nonce(recvCtr)));
                recvCipher.updateAAD(aad);
                recvCtr++;
                return recvCipher.doFinal(ciphertext);
            }
        }
    }
}