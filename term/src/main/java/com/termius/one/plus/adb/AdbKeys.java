/*
 * Copyright (C) 2026 TermOne Plus contributors.  All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.termius.one.plus.adb;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.interfaces.RSAPrivateCrtKey;

/**
 * Persistent RSA identity used for ADB over Wi-Fi authentication.
 *
 * <p>The private key lives in app-private storage and the public key is encoded
 * in the custom binary format expected by adbd, then base64 encoded with the
 * usual {@code user@host} comment.</p>
 */
final class AdbKeys {

    private static final String KEY_FILE = "adb_rsa_key.pk8";
    private static final int MODULUS_BYTES = 256;
    private static final BigInteger TWO_32 = BigInteger.ONE.shiftLeft(32);

    private final Context context;
    private PrivateKey privateKey;
    private byte[] publicKeyPayload;

    AdbKeys(Context context) {
        this.context = context.getApplicationContext();
    }

    synchronized byte[] sign(byte[] token) throws AdbException {
        ensureLoaded();
        try {
            Signature signer = Signature.getInstance("SHA1withRSA");
            signer.initSign(privateKey);
            signer.update(token);
            return signer.sign();
        } catch (Exception e) {
            throw new AdbException("Cannot sign ADB authentication token", e);
        }
    }

    /** AUTH_PUBLICKEY payload: base64 binary key, comment, and trailing NUL. */
    synchronized byte[] publicKeyPayload() throws AdbException {
        ensureLoaded();
        return publicKeyPayload.clone();
    }

    private void ensureLoaded() throws AdbException {
        if (privateKey != null) return;

        try {
            byte[] der;
            try (FileInputStream in = context.openFileInput(KEY_FILE)) {
                der = readAll(in);
            } catch (IOException missing) {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                KeyPair pair = generator.generateKeyPair();
                der = pair.getPrivate().getEncoded();
                try (FileOutputStream out = context.openFileOutput(KEY_FILE, Context.MODE_PRIVATE)) {
                    out.write(der);
                }
            }

            privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
            if (!(privateKey instanceof RSAPrivateCrtKey)) {
                throw new AdbException("ADB private key is not an RSA CRT key");
            }
            RSAPrivateCrtKey rsa = (RSAPrivateCrtKey) privateKey;
            byte[] binary = encodePublicKey(rsa.getModulus(), rsa.getPublicExponent());
            String base64 = Base64.encodeToString(binary, Base64.NO_WRAP);
            publicKeyPayload = (base64 + " mius-one-plus@android\0").getBytes("US-ASCII");
        } catch (AdbException e) {
            throw e;
        } catch (Exception e) {
            throw new AdbException("Cannot prepare ADB authentication key", e);
        }
    }

    /** Android's RSAPublicKey structure: all integers and words are little-endian. */
    private static byte[] encodePublicKey(BigInteger modulus, BigInteger exponent) throws IOException {
        if (modulus.bitLength() != MODULUS_BYTES * 8) {
            throw new IOException("ADB requires a 2048-bit RSA key");
        }

        BigInteger n0 = modulus.mod(TWO_32);
        BigInteger inverse = n0.modInverse(TWO_32);
        long n0inv = TWO_32.subtract(inverse).longValue();
        BigInteger rr = BigInteger.ONE.shiftLeft(MODULUS_BYTES * 8 * 2).mod(modulus);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU32Le(out, MODULUS_BYTES / 4);
        writeU32Le(out, n0inv);
        out.write(toLittleEndian(modulus, MODULUS_BYTES));
        out.write(toLittleEndian(rr, MODULUS_BYTES));
        writeU32Le(out, exponent.longValue());
        return out.toByteArray();
    }

    private static void writeU32Le(ByteArrayOutputStream out, long value) {
        out.write((int) (value & 0xff));
        out.write((int) ((value >>> 8) & 0xff));
        out.write((int) ((value >>> 16) & 0xff));
        out.write((int) ((value >>> 24) & 0xff));
    }

    private static byte[] toLittleEndian(BigInteger value, int length) {
        byte[] big = value.toByteArray();
        byte[] little = new byte[length];
        for (int i = 0; i < big.length && i < length; i++) {
            little[i] = big[big.length - 1 - i];
        }
        return little;
    }

    private static byte[] readAll(FileInputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = in.read(buffer)) > 0) out.write(buffer, 0, count);
        return out.toByteArray();
    }
}
