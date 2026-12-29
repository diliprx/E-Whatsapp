package com.freshmart.support;

import java.util.Base64;

/** Exposes the per-run test HMAC key as raw bytes (for computing phone hashes in assertions). */
public final class TestInfraKeys {
    private TestInfraKeys() {}
    public static byte[] hmac() { return Base64.getDecoder().decode(TestInfra.HMAC_KEY); }
}
