# 0002 A console's certificate is named by its fingerprint, never accepted blindly

**Status:** Accepted (project decision, 2026-12-09)

**Context:** A console's own certificate is self-signed, so a server that checks certificates refuses it. Switching the
check off lets anyone on the path read the API key.

**Decision:** The service has an optional *Trusted certificate*, a SHA-256 fingerprint. When set, the nodes accept
that certificate and no other, whatever its name and dates. When empty, the certificate must be one the server
trusts. There is no "accept any" setting. When a certificate is refused, the error shows the fingerprint seen, read
by a call that carries no key.
Rejected: a "don't check" switch; remembering the first certificate seen (a person must compare it once, which
pasting the fingerprint makes them do).

**Consequences:** A console whose certificate is replaced (a firmware update may do it) stops working until the new
fingerprint is pasted: the error says what happened. The check is the plugin's own TLS context, not the server's
`skipsTlsChecks`.
