// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.ServiceType;

/**
 * A UniFi console (or any host of the UniFi Network application) and the API key to use it with.
 * Every UniFi node names one; nodes hold no key.
 */
@ServiceType(
    id = "unifi-console",
    name = "UniFi console",
    description =
        "A UniFi console (a Cloud Gateway, Dream Machine, Cloud Key or a UniFi OS Server) running the"
            + " UniFi Network application, and an API key for it. The UniFi nodes use it through"
            + " Ubiquiti's official local API (the Integrations API). It is reached on your own"
            + " network, never through Ubiquiti's cloud.",
    icon = "network")
public record UnifiConsole(
    @Field(
            label = "Console address",
            required = true,
            help =
                "Where the console is on your network, such as https://192.168.1.1 or"
                    + " https://unifi.example.com (https only: the key is sent with every call). No"
                    + " path: the nodes add /proxy/network/integration themselves.")
        String url,
    @Field(
            label = "API key",
            kind = FieldKind.SECRET,
            required = true,
            help =
                "An API key made in the UniFi Network application (Settings, Control Plane,"
                    + " Integrations, Create API Key). It is shown once, when it is made. Kept in the"
                    + " server's encrypted secrets file; never shown again, never written to a log line, an error or a"
                    + " Modcron message. The key has the rights of the account that made it, so make"
                    + " it with an account that may do only what the flows need.")
        String apiKey,
    @Field(
            label = "Trusted certificate",
            help =
                "Optional. The console's TLS certificate, so the nodes talk to that console and no"
                    + " other: its SHA-256 fingerprint, as the browser or openssl x509 -fingerprint"
                    + " -sha256 shows it (SHA256:AB:CD:…, or 64 hex digits). Checked exactly at"
                    + " every connection; the certificate's name and dates are then not checked,"
                    + " since a console's own certificate is usually self-signed. Empty: the"
                    + " certificate must be one this server trusts. When the console's certificate"
                    + " is not trusted, the error says its fingerprint, so you can compare it with"
                    + " the console's and paste it here.")
        String certificateFingerprint) {

  /** The address without trailing slashes. */
  String address() {
    String a = url == null ? "" : url.strip();
    while (a.endsWith("/")) {
      a = a.substring(0, a.length() - 1);
    }
    return a;
  }

  /** Without the key: for anything printed. */
  @Override
  public String toString() {
    return "UnifiConsole[url="
        + url
        + ", apiKey="
        + (apiKey == null || apiKey.isBlank() ? "none" : "set")
        + ", certificateFingerprint="
        + certificateFingerprint
        + "]";
  }
}
