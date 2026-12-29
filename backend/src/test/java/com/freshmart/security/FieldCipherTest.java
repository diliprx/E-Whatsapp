package com.freshmart.security;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FieldCipherTest {
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String OTHER = Base64.getEncoder().encodeToString(new byte[]{1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32});

    @Test void roundTrips() {
        var c = new FieldCipher(KEY);
        String env = c.encrypt("secret-value", "ctx:1");
        assertThat(env).startsWith("v1:").doesNotContain("secret-value");
        assertThat(c.decrypt(env, "ctx:1")).isEqualTo("secret-value");
    }
    @Test void nonceIsRandomSoCiphertextsDiffer() {
        var c = new FieldCipher(KEY);
        assertThat(c.encrypt("x", "a")).isNotEqualTo(c.encrypt("x", "a"));
    }
    @Test void wrongContextIsRejected() {
        var c = new FieldCipher(KEY);
        String env = c.encrypt("x", "user_mfa:A");
        assertThatThrownBy(() -> c.decrypt(env, "user_mfa:B")).isInstanceOf(IllegalStateException.class);
    }
    @Test void wrongKeyAndTamperingAreRejected() {
        var c = new FieldCipher(KEY);
        String env = c.encrypt("x", "a");
        assertThatThrownBy(() -> new FieldCipher(OTHER).decrypt(env, "a")).isInstanceOf(IllegalStateException.class);
        char flipped = env.charAt(env.length() - 3) == 'A' ? 'B' : 'A';
        String tampered = env.substring(0, env.length() - 3) + flipped + env.substring(env.length() - 2);
        assertThatThrownBy(() -> c.decrypt(tampered, "a")).isInstanceOf(IllegalStateException.class);
    }
    @Test void rejectsBadKeys() {
        assertThatThrownBy(() -> new FieldCipher("not base64 !!")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new FieldCipher(Base64.getEncoder().encodeToString(new byte[16]))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new FieldCipher((String) null)).isInstanceOf(IllegalStateException.class);
    }
}
