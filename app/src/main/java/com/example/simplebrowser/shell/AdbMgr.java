package com.example.simplebrowser.shell;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;
import java.util.Random;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import sun.security.x509.AlgorithmId;
import sun.security.x509.CertificateAlgorithmId;
import sun.security.x509.CertificateExtensions;
import sun.security.x509.CertificateIssuerName;
import sun.security.x509.CertificateSerialNumber;
import sun.security.x509.CertificateSubjectName;
import sun.security.x509.CertificateValidity;
import sun.security.x509.CertificateVersion;
import sun.security.x509.CertificateX509Key;
import sun.security.x509.KeyIdentifier;
import sun.security.x509.PrivateKeyUsageExtension;
import sun.security.x509.SubjectKeyIdentifierExtension;
import sun.security.x509.X500Name;
import sun.security.x509.X509CertImpl;
import sun.security.x509.X509CertInfo;

/**
 * Mini-Shizuku ka ADB connection manager. Key + certificate ek baar banti hai aur files me
 * save hoti hai, taaki pairing baar-baar na karni pade (jab tak app data clear na ho).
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
            kpg.initialize(2048, SecureRandom.getInstance("SHA1PRNG"));
            KeyPair kp = kpg.generateKeyPair();
            PublicKey publicKey = kp.getPublic();
            mPrivateKey = kp.getPrivate();

            String subject = "CN=Lion Shell";
            String algorithmName = "SHA512withRSA";
            long expiry = System.currentTimeMillis() + 10L * 365L * 86400000L;
            CertificateExtensions ext = new CertificateExtensions();
            ext.set("SubjectKeyIdentifier", new SubjectKeyIdentifierExtension(
                    new KeyIdentifier(publicKey).getIdentifier()));
            X500Name name = new X500Name(subject);
            Date notBefore = new Date();
            Date notAfter = new Date(expiry);
            ext.set("PrivateKeyUsage", new PrivateKeyUsageExtension(notBefore, notAfter));
            CertificateValidity validity = new CertificateValidity(notBefore, notAfter);
            X509CertInfo info = new X509CertInfo();
            info.set("version", new CertificateVersion(2));
            info.set("serialNumber", new CertificateSerialNumber(new Random().nextInt() & Integer.MAX_VALUE));
            info.set("algorithmID", new CertificateAlgorithmId(AlgorithmId.get(algorithmName)));
            info.set("subject", new CertificateSubjectName(name));
            info.set("key", new CertificateX509Key(publicKey));
            info.set("validity", validity);
            info.set("issuer", new CertificateIssuerName(name));
            info.set("extensions", ext);
            X509CertImpl cert = new X509CertImpl(info);
            cert.sign(mPrivateKey, algorithmName);
            mCertificate = cert;

            writeAll(kf, mPrivateKey.getEncoded());
            writeAll(cf, mCertificate.getEncoded());
        }
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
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
