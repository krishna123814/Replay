package com.example.simplebrowser.shell;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;

/**
 * Mini-Shizuku ka ADB connection manager. Key + certificate ek baar banti hai aur files me
 * save hoti hai, taaki pairing baar-baar na karni pade (jab tak app data clear na ho).
 * Self-signed certificate khud DER me banayi hai (koi sun.security library nahi chahiye).
 */
public class AdbMgr extends AbsAdbConnectionManager {
    private static AdbMgr INSTANCE;

    public static synchronized AdbMgr get(Context ctx) throws Exception {
        if (INSTANCE == null) INSTANCE = new AdbMgr(ctx.getApplicationContext());
        return INSTANCE;
    }

    private PrivateKey mPrivateKey;
    private Certificate mCertificate;

    private AdbMgr(Context ctx) throws Exception {
        setApi(Build.VERSION.SDK_INT);
        File kf = new File(ctx.getFilesDir(), "adb_key.pk8");
        File cf = new File(ctx.getFilesDir(), "adb_cert.der");
        if (kf.exists() && cf.exists()) {
            try {
                mPrivateKey = KeyFactory.getInstance("RSA")
                        .generatePrivate(new PKCS8EncodedKeySpec(readAll(kf)));
                mCertificate = CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(readAll(cf)));
            } catch (Exception e) {
                mPrivateKey = null;
                mCertificate = null;
            }
        }
        if (mPrivateKey == null || mCertificate == null) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048, new SecureRandom());
            KeyPair kp = kpg.generateKeyPair();
            mPrivateKey = kp.getPrivate();
            byte[] der = selfSignedCert(kp.getPublic(), mPrivateKey, "LionShell");
            mCertificate = CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(der));
            writeAll(kf, mPrivateKey.getEncoded());
            writeAll(cf, der);
        }
    }

    // ───────────── minimal DER / X.509 builder ─────────────

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        for (byte[] p : parts) bo.write(p, 0, p.length);
        return bo.toByteArray();
    }

    private static byte[] tlv(int tag, byte[] body) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        bo.write(tag);
        int len = body.length;
        if (len < 128) {
            bo.write(len);
        } else if (len < 256) {
            bo.write(0x81);
            bo.write(len);
        } else {
            bo.write(0x82);
            bo.write(len >> 8);
            bo.write(len & 0xff);
        }
        bo.write(body, 0, body.length);
        return bo.toByteArray();
    }

    private static byte[] utcTime(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(new Date(ms)).getBytes());
    }

    private static byte[] name(String cn) {
        byte[] oidCn = new byte[]{0x06, 0x03, 0x55, 0x04, 0x03};
        byte[] val = tlv(0x0C, cn.getBytes());
        return tlv(0x30, tlv(0x31, tlv(0x30, cat(oidCn, val))));
    }

    private static byte[] selfSignedCert(PublicKey pub, PrivateKey priv, String cn) throws Exception {
        // sha256WithRSAEncryption
        byte[] sigAlg = tlv(0x30, cat(
                new byte[]{0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B},
                new byte[]{0x05, 0x00}));
        byte[] ver = tlv(0xA0, tlv(0x02, new byte[]{0x02}));
        byte[] sn = new byte[8];
        new SecureRandom().nextBytes(sn);
        sn[0] = (byte) ((sn[0] & 0x7f) | 0x01);
        byte[] serial = tlv(0x02, sn);
        long now = System.currentTimeMillis() - 60_000L;
        long end = now + 10L * 365L * 86400000L;
        byte[] validity = tlv(0x30, cat(utcTime(now), utcTime(end)));
        byte[] n = name(cn);
        byte[] tbs = tlv(0x30, cat(ver, serial, sigAlg, n, validity, n, pub.getEncoded()));

        Signature sg = Signature.getInstance("SHA256withRSA");
        sg.initSign(priv);
        sg.update(tbs);
        byte[] sig = sg.sign();
        byte[] bits = tlv(0x03, cat(new byte[]{0x00}, sig));
        return tlv(0x30, cat(tbs, sigAlg, bits));
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }

    private static void writeAll(File f, byte[] data) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }

    @NonNull
    @Override
    protected PrivateKey getPrivateKey() {
        return mPrivateKey;
    }

    @NonNull
    @Override
    protected Certificate getCertificate() {
        return mCertificate;
    }

    @NonNull
    @Override
    protected String getDeviceName() {
        return "LionShell";
    }
}
