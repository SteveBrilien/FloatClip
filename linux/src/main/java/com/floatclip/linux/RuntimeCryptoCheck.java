package com.floatclip.linux;

import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import javax.crypto.Cipher;

/** Build-time smoke check for crypto providers required by the trimmed jlink runtime. */
final class RuntimeCryptoCheck {
    public static void main(String[] args)throws Exception {
        KeyPairGenerator ec=KeyPairGenerator.getInstance("EC");ec.initialize(new ECGenParameterSpec("secp256r1"));ec.generateKeyPair();
        Cipher.getInstance("AES/GCM/NoPadding");
        System.out.println("PASS bundled runtime crypto: P-256 ECDH provider + AES/GCM available");
    }
}
