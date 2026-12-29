package com.freshmart.security;

import com.freshmart.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {
    private final PasswordPolicy p = new PasswordPolicy();

    @Test void acceptsLongPassphrase() { p.validate("correct horse battery staple", "owner@shop.in"); }
    @Test void rejectsShortCommonLowVarietyAndEmailDerived() {
        for (String bad : new String[]{"short1!", "password1234", "aaaaaaaaaaaaaaaa", "xyz-rajesh-9876-xyz"})
            assertThatThrownBy(() -> p.validate(bad, "rajesh@shop.in")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> p.validate(null, "a@b.in")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> p.validate("x".repeat(129) + "yz", "a@b.in")).isInstanceOf(ApiException.class);
    }
    @Test void errorMessagesNeverEchoThePassword() {
        for (String bad : new String[]{"Sup3rSecr3t", "password1234", "zzzzzzzzzzzzzz"}) {
            try { p.validate(bad, "a@b.in"); } catch (ApiException e) { assertThat(e.getMessage()).doesNotContain(bad); }
        }
    }
}
