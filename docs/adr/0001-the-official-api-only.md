# 0001 Only Ubiquiti's official API is used

**Status:** Accepted (project decision, 2026-12-09)

**Context:** A UniFi console has two local APIs. The official one (Integrations API, `/proxy/network/integration/v1`,
API key, published and numbered by Ubiquiti) offers reads, device restart, PoE power cycle, guest authorization and
many configuration paths. The old one (cookie sign-in with a user and password, undocumented, used by most
home-automation integrations) also offers blocking, kicking and forgetting clients.

**Decision:** The nodes call only the official API, with an API key. UniFi Call refuses any path outside `/v1/`.
Rejected: the old API (a stored user and password, no published contract, changes without notice); offering both.

**Consequences:** There is no block, kick or forget of an ordinary client until Ubiquiti adds it. The README says so
plainly. A new official action is a small addition to UniFi Client or UniFi Device.
