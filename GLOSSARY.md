# Glossary

The words these nodes use in their code, help texts, errors and docs. Modcron's own words (node, trigger, flow,
service, alarm, simulate, working memory, saved place) mean what the Modcron Node API says. The plugin kit's words
(outage, refused sign-in, operator must change something, no resend once sent) mean what the kit's glossary says.

**API key** — The secret that signs every call to a console, sent as `X-API-KEY`. Made in the UniFi Network
application; held by the UniFi console service. _Avoid_: token, password, credentials.

**Changed** — An event of UniFi In: a client or device still listed whose name, address, type, uplink, access,
connection time (clients) or model, firmware, state (devices) differs from the last look. Says which properties
(`changedFields`).

**Client** — A thing connected to a site now: wired, wireless, VPN or Teleport. The console lists it only while it is
connected. Told apart by its id, MAC address or IP address. _Avoid_: station, sta, user, host.

**Console** — The UniFi hardware or server that runs the UniFi Network application (a Cloud Gateway, Dream Machine,
Cloud Key, UniFi OS Server), reached at its own address. Held by the UniFi console service. _Avoid_: controller,
gateway, hub.

**Device** — A UniFi device adopted in a site (gateway, switch, access point …), told apart by its id, MAC address or
name. _Avoid_: AP, unit, hardware.

**Guest** — A client held by the guest portal (`access.type` GUEST): the only kind the official API can authorize or
unauthorize. _Avoid_: visitor, voucher user.

**Joined / Left** — Events of UniFi In: a client or device that is on the list now and was not at the last look (joined),
or the other way round (left). A left event carries only the id and last known name.

**Largest count** — The most items a list reads, or UniFi In watches. More than it is told in words; a list says
`truncated`, a watch refuses. _Avoid_: limit (the console's own page `limit` is 200), maximum.

**Official API** — Ubiquiti's published local API of the UniFi Network application, the Integrations API, at
`/proxy/network/integration/v1/…`, called with an API key. The only API these nodes use. _Avoid_: controller API, local
API, REST API (without "official"), the old API.

**Pending device** — A device that waits to be adopted into a site.

**Saved list** — UniFi In's saved place: one entry for each client or device it saw at its last look, keyed by an
HMAC of the site and MAC address, with a key of the node's own. Holds names and ids, never a MAC or IP address.
_Avoid_: snapshot, cache, state.

**Site** — A division of a console (its name, id or internal reference, usually `default`). Devices and clients belong
to one. _Avoid_: network (a UniFi network is a VLAN), location.

**Trusted certificate** — The SHA-256 fingerprint of the one TLS certificate the nodes talk to. The only alternative is a
certificate the server already trusts; there is no accepting any. _Avoid_: ignore certificate errors, insecure, skip
verification.
