// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import java.net.Socket;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * A console's certificate named by its SHA-256 fingerprint: the one certificate the nodes talk to.
 * The certificate's name and dates are not looked at (a console's own certificate is usually
 * self-signed, and made for a name nobody uses); the certificate itself must be exactly the one
 * named, so the fingerprint is the whole check. There is no way here to accept any certificate.
 */
final class Pin {
  private final String fingerprint; // 64 lower-case hex digits
  private final AtomicReference<String> lastSeen = new AtomicReference<>();

  private Pin(String fingerprint) {
    this.fingerprint = fingerprint;
  }

  /**
   * Reads a fingerprint as people write it: hex with or without colons or spaces, with or without
   * a leading {@code SHA256:} or {@code SHA-256:}, or the base64 form ssh-keygen prints.
   *
   * @throws IllegalArgumentException in words if it is not a SHA-256 fingerprint
   */
  static Pin parse(String text) {
    String t = text.strip();
    String lower = t.toLowerCase(Locale.ROOT);
    boolean labelled = false;
    for (String label : new String[] {"sha256:", "sha-256:", "sha256 fingerprint=", "sha256="}) {
      if (lower.startsWith(label)) {
        t = t.substring(label.length()).strip();
        labelled = true;
        break;
      }
    }
    String hex = t.replace(":", "").replace(" ", "").replace("-", "");
    if (hex.length() == 64 && hex.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
      return new Pin(hex.toLowerCase(Locale.ROOT));
    }
    if (labelled && t.matches("[A-Za-z0-9+/_-]{43}=?")) {
      try {
        byte[] raw = java.util.Base64.getUrlDecoder().decode(t.replace('+', '-').replace('/', '_'));
        if (raw.length == 32) {
          return new Pin(HexFormat.of().formatHex(raw));
        }
      } catch (IllegalArgumentException ignored) {
        // falls through to the words below
      }
    }
    throw new IllegalArgumentException(
        "'"
            + (t.length() > 40 ? t.substring(0, 40) + "…" : t)
            + "' is not a SHA-256 fingerprint: give 64 hex digits (with or without colons), such"
            + " as the browser or openssl x509 -fingerprint -sha256 shows it");
  }

  /** The fingerprint as {@code SHA256:AB:CD:…}, the way browsers and openssl show it. */
  static String show(String hex) {
    StringBuilder b = new StringBuilder("SHA256:");
    for (int i = 0; i < hex.length(); i += 2) {
      if (i > 0) {
        b.append(':');
      }
      b.append(hex, i, i + 2);
    }
    return b.toString().toUpperCase(Locale.ROOT);
  }

  /** This pin's fingerprint as {@code SHA256:AB:CD:…}. */
  String shown() {
    return show(fingerprint);
  }

  /** The fingerprint of the certificate the console showed last, or null if none was seen. */
  String lastSeenShown() {
    String s = lastSeen.get();
    return s == null ? null : show(s);
  }

  static String fingerprintOf(X509Certificate cert) throws CertificateException {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A TLS context that trusts exactly the pinned certificate. */
  SSLContext context() {
    try {
      SSLContext c = SSLContext.getInstance("TLS");
      c.init(null, new TrustManager[] {new Only()}, null);
      return c;
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Trusts the one certificate; reading the name and dates is left out on purpose. */
  private final class Only extends X509ExtendedTrustManager {
    private void check(X509Certificate[] chain) throws CertificateException {
      if (chain == null || chain.length == 0) {
        throw new CertificateException("the console showed no certificate");
      }
      String seen = fingerprintOf(chain[0]);
      lastSeen.set(seen);
      if (!MessageDigest.isEqual(seen.getBytes(), fingerprint.getBytes())) {
        throw new CertificateException(
            "the console's certificate is " + show(seen) + ", not the trusted " + show(fingerprint));
      }
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType)
        throws CertificateException {
      check(chain);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
        throws CertificateException {
      check(chain);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
        throws CertificateException {
      check(chain);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType)
        throws CertificateException {
      throw new CertificateException("not a server");
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
        throws CertificateException {
      throw new CertificateException("not a server");
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
        throws CertificateException {
      throw new CertificateException("not a server");
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
      return new X509Certificate[0];
    }
  }
}
