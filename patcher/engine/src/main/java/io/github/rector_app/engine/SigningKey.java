package io.github.rector_app.engine;

import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.List;

/** The key the patched app is signed with. See {@link io.github.rector_app.engine.sign.Keys}. */
public final class SigningKey {
    public final PrivateKey privateKey;
    public final List<X509Certificate> certificates;

    public SigningKey(PrivateKey privateKey, List<X509Certificate> certificates) {
        this.privateKey = privateKey;
        this.certificates = List.copyOf(certificates);
    }
}
