package com.freshmart.security;

import com.freshmart.common.AppProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Field-level AES-256-GCM. Output: "v1:" + base64(nonce[12] || ciphertext+tag). The AAD binds a ciphertext to its
 * context (e.g. "user_mfa:&lt;userId&gt;") so a value copied to another row fails authentication.
 * The key comes from server configuration only (env / secret manager), never from the database or git.
 */
@Component
public class FieldCipher {
    private static final String PREFIX = "v1:";
    /** Stored in place of a ciphertext once the person asked for erasure. Not decryptable on purpose. */
    public static final String ERASED = "ERASED";

    public static boolean isErased(String stored) { return ERASED.equals(stored); }
    private static final int NONCE_LEN = 12;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    @org.springframework.beans.factory.annotation.Autowired
    public FieldCipher(AppProperties props) {
        this(props.security().encryptionKey());
    }

    public FieldCipher(String base64Key) {
        byte[] k;
        try {
            k = Base64.getDecoder().decode(base64Key == null ? "" : base64Key.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("app.security.encryption-key must be base64");
        }
        if (k.length != 32) throw new IllegalStateException("app.security.encryption-key must decode to exactly 32 bytes");
        this.key = new SecretKeySpec(k, "AES");
    }

    public String encrypt(String plaintext, String aad) {
        try {
            byte[] nonce = new byte[NONCE_LEN];
            random.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[NONCE_LEN + ct.length];
            System.arraycopy(nonce, 0, out, 0, NONCE_LEN);
            System.arraycopy(ct, 0, out, NONCE_LEN, ct.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public String decrypt(String envelope, String aad) {
        try {
            if (envelope == null || !envelope.startsWith(PREFIX)) throw new GeneralSecurityException("bad envelope");
            byte[] in = Base64.getDecoder().decode(envelope.substring(PREFIX.length()));
            if (in.length < NONCE_LEN + 16) throw new GeneralSecurityException("short envelope");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, in, 0, NONCE_LEN));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(in, NONCE_LEN, in.length - NONCE_LEN), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Decryption failed");   // no detail: avoids oracle behaviour
        }
    }
}
