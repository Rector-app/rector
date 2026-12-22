package io.github.rector_app.engine.sign;

import io.github.rector_app.engine.SigningKey;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Calendar;
import java.util.Collections;
import java.util.TimeZone;

/**
 * The key the patched app is signed with: made on the phone, never leaves it (except as a
 * password-protected backup the user makes). The certificate is built by hand (DER) because
 * Android has no public API for self-signed certificates and BouncyCastle would add 1 MB.
 */
public final class Keys {
    private static final String ALIAS = "rector";
    private static final byte[] OID_SHA256_RSA = { 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B };
    private static final byte[] OID_CN = { 0x55, 0x04, 0x03 };

    private Keys() { }

    public static SigningKey generate() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048, new SecureRandom());
        KeyPair kp = g.generateKeyPair();
        byte[] serial = new byte[16];
        new SecureRandom().nextBytes(serial);
        serial[0] &= 0x7F;                                  // positive
        serial[0] |= 0x40;                                  // and no leading zero byte needed

        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_YEAR, -1);                    // a phone clock that is slightly behind
        byte[] from = time(c);
        c.add(Calendar.YEAR, 30);
        byte[] to = time(c);

        byte[] algId = seq(tlv(0x06, OID_SHA256_RSA), new byte[] { 0x05, 0x00 });
        byte[] name = seq(tlv(0x31, seq(tlv(0x06, OID_CN), tlv(0x0C, "Rector".getBytes(StandardCharsets.UTF_8)))));
        byte[] tbs = seq(
                tlv(0xA0, tlv(0x02, new byte[] { 2 })),     // v3
                tlv(0x02, serial),
                algId, name, seq(from, to), name,
                kp.getPublic().getEncoded());
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(kp.getPrivate());
        s.update(tbs);
        byte[] sig = s.sign();
        byte[] bits = new byte[sig.length + 1];
        System.arraycopy(sig, 0, bits, 1, sig.length);
        byte[] der = seq(tbs, algId, tlv(0x03, bits));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
        cert.verify(kp.getPublic());
        return new SigningKey(kp.getPrivate(), Collections.singletonList(cert));
    }

    /** PKCS12 with the key under alias "rector". */
    public static void save(SigningKey key, char[] password, OutputStream out) throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(ALIAS, key.privateKey, password, key.certificates.toArray(new Certificate[0]));
        ks.store(out, password);
    }

    public static SigningKey load(InputStream in, char[] password) throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(in, password);
        String alias = ks.containsAlias(ALIAS) ? ALIAS : ks.aliases().nextElement();
        PrivateKey k = (PrivateKey) ks.getKey(alias, password);
        Certificate[] chain = ks.getCertificateChain(alias);
        if (k == null || chain == null || chain.length == 0) throw new GeneralSecurityException("no key in file");
        java.util.List<X509Certificate> certs = new java.util.ArrayList<>();
        for (Certificate x : chain) certs.add((X509Certificate) x);
        return new SigningKey(k, certs);
    }

    // ---- DER --------------------------------------------------------------------------------

    private static byte[] time(Calendar c) {
        int y = c.get(Calendar.YEAR);
        String s = String.format(java.util.Locale.ROOT, "%04d%02d%02d%02d%02d%02dZ", y, c.get(Calendar.MONTH) + 1,
                c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND));
        if (y < 2050) return tlv(0x17, s.substring(2).getBytes(StandardCharsets.US_ASCII));   // UTCTime
        return tlv(0x18, s.getBytes(StandardCharsets.US_ASCII));                              // GeneralizedTime
    }

    private static byte[] seq(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return tlv(0x30, o.toByteArray());
    }

    private static byte[] tlv(int tag, byte[] v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = v.length;
        if (n < 0x80) o.write(n);
        else {
            byte[] len = BigInteger.valueOf(n).toByteArray();
            int st = len[0] == 0 ? 1 : 0;
            o.write(0x80 | (len.length - st));
            o.write(len, st, len.length - st);
        }
        o.write(v, 0, v.length);
        return o.toByteArray();
    }
}
