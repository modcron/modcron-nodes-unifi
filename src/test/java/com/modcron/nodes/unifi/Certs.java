// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Test certificates, made with the JDK's own keytool: a self-signed certificate for 127.0.0.1, as a
 * console has. Nothing here is a real certificate.
 */
final class Certs {
  private Certs() {}

  static final char[] PASSWORD = "changeit".toCharArray();

  /** A server's TLS context and the fingerprint of its certificate, as browsers show it. */
  record Identity(SSLContext context, String fingerprint, String fingerprintHex) {}

  /** Makes a self-signed certificate called {@code name} in a temporary folder. */
  static Identity make(String name) throws Exception {
    Path dir = Files.createTempDirectory("unifi-cert-");
    Path store = dir.resolve(name + ".p12");
    String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
    Process p =
        new ProcessBuilder(
                keytool,
                "-genkeypair",
                "-alias",
                name,
                "-keyalg",
                "RSA",
                "-keysize",
                "2048",
                "-validity",
                "2",
                "-dname",
                "CN=" + name + ".example.test",
                "-ext",
                "san=ip:127.0.0.1",
                "-keystore",
                store.toString(),
                "-storetype",
                "PKCS12",
                "-storepass",
                new String(PASSWORD))
            .redirectErrorStream(true)
            .start();
    String out = new String(p.getInputStream().readAllBytes());
    if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
      throw new IllegalStateException("keytool failed: " + out);
    }
    KeyStore ks = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(store)) {
      ks.load(in, PASSWORD);
    }
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(ks, PASSWORD);
    SSLContext ctx = SSLContext.getInstance("TLS");
    ctx.init(kmf.getKeyManagers(), null, null);
    String hex = Pin.fingerprintOf((X509Certificate) ks.getCertificate(name));
    return new Identity(ctx, Pin.show(hex), hex);
  }
}
