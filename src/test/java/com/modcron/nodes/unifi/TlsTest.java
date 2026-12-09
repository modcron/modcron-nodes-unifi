// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.testing.NodeHarness;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The console's certificate: named by its fingerprint, never accepted blindly. */
class TlsTest {
  StandInConsole console;

  @BeforeEach
  void start() throws Exception {
    console = StandInConsole.start();
  }

  @AfterEach
  void stop() {
    console.close();
  }

  UnifiConsole pinned(String fingerprint) {
    return new UnifiConsole(console.url(), StandInConsole.KEY, fingerprint);
  }

  String sitesWith(UnifiConsole service) {
    try (NodeHarness h = Rig.node(UnifiList.class, console, service, Map.of("what", "sites")).start()) {
      h.send("{}");
      // a connection that was never made is tried again after waits; the test's clock moves them
      for (int i = 0; i < 60; i++) {
        var e = h.poll("error", java.time.Duration.ofMillis(100));
        if (e != null) {
          return "ERROR: " + e.error().what();
        }
        if (h.poll("out", java.time.Duration.ofMillis(100)) != null) {
          return "OK";
        }
        h.advance(java.time.Duration.ofSeconds(10));
      }
      return "NOTHING";
    }
  }

  @Test
  void theNamedCertificateIsTrustedWhateverItsNameAndDates() {
    // The console's certificate is for CN=console.example.test, self-signed: no authority knows it.
    assertThat(sitesWith(pinned(console.fingerprint))).isEqualTo("OK");
  }

  @Test
  void theFingerprintMayBeWrittenAsBrowsersOpensslOrSshKeygenShowIt() throws Exception {
    assertThat(sitesWith(pinned(console.fingerprintHex))).isEqualTo("OK");
    assertThat(sitesWith(pinned(console.fingerprintHex.toUpperCase()))).isEqualTo("OK");
    assertThat(sitesWith(pinned("sha256 Fingerprint=" + console.fingerprint.substring(7)))).isEqualTo("OK");
    byte[] raw = java.util.HexFormat.of().parseHex(console.fingerprintHex);
    String b64 = java.util.Base64.getEncoder().withoutPadding().encodeToString(raw);
    assertThat(sitesWith(pinned("SHA256:" + b64))).isEqualTo("OK");
  }

  @Test
  void anotherCertificateIsRefusedNamingBothAndNothingIsSent() throws Exception {
    Certs.Identity other = Certs.make("impostor");
    String result = sitesWith(pinned(other.fingerprint()));
    assertThat(result)
        .startsWith("ERROR: ")
        .contains("did not show the trusted certificate")
        .contains(console.fingerprint)
        .contains(other.fingerprint())
        .contains("Nothing was sent");
    assertThat(console.seen).as("not even a handshake-time request").isEmpty();
  }

  @Test
  void anUntrustedSelfSignedCertificateIsRefusedWithItsFingerprintToCompare() {
    String result = sitesWith(pinned(null));
    assertThat(result)
        .startsWith("ERROR: ")
        .contains("does not trust the certificate")
        .contains(console.fingerprint)
        .contains("Trusted certificate")
        .contains("Nothing was sent");
    // The fingerprint was read by a call that carries no key and nothing else.
    assertThat(console.seen).allMatch(s -> s.headers().get("x-api-key") == null);
    assertThat(console.seen).allMatch(s -> s.method().equals("HEAD") && s.path().equals("/"));
  }

  @Test
  void httpIsRefusedBecauseTheKeyGoesWithEveryCall() {
    String result = sitesWith(new UnifiConsole(console.url().replace("https", "http"), StandInConsole.KEY, null));
    assertThat(result).contains("must start with https://").contains("http is refused");
    assertThat(console.seen).isEmpty();
  }

  @Test
  void aTextThatIsNotAFingerprintIsSaidSo() {
    assertThat(sitesWith(pinned("trust me")))
        .contains("Trusted certificate:")
        .contains("is not a SHA-256 fingerprint");
    assertThat(console.seen).isEmpty();
  }

  @Test
  void theAddressIsOnlyTheConsole() {
    assertThat(sitesWith(new UnifiConsole(console.url() + "/proxy/network/integration", StandInConsole.KEY, console.fingerprint)))
        .contains("only the console");
  }

  @Test
  void aChangeToACertificateThatIsNotTheTrustedOneIsNotSentAndIsNotSaidToHaveHappened() throws Exception {
    Certs.Identity other = Certs.make("impostor2");
    long t0 = System.nanoTime();
    try (NodeHarness h =
        Rig.node(UnifiDevice.class, console, pinned(other.fingerprint()), Map.of("operation", "restart", "device", "Office AP")).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what).contains("did not show the trusted certificate").contains("Nothing was sent").doesNotContain("may have been carried out");
    }
    assertThat(console.seen).isEmpty();
    assertThat((System.nanoTime() - t0) / 1_000_000_000).as("no waiting on a refused certificate").isLessThan(10);
  }
}
