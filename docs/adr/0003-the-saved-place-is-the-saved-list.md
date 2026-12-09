# 0003 UniFi In keeps the whole watched list as its saved place

**Status:** Accepted (project decision, 2026-12-09); the 5000 limit is for now

**Context:** The official API has no change feed, so events can only come from comparing two looks. A cursor cannot do
that: the previous look must be kept, across restarts and upgrades, in the node's bounded context.

**Decision:** The saved place is a numbered-format list with one short entry for each client or device: its id, site,
a 4-character hash of each compared property, the device state and the name. Entries are keyed by an HMAC of site and
MAC address with a key of the node's own, so no MAC or IP address is stored. It is saved after each page of events
was sent, with just those events applied, so the kit's rule (a place is written only after its items were sent) gives
no loss and no repeat. At most *Largest count* (5000) entries; more is refused in words, never cut.
Rejected: storing whole clients (too large for node context); storing only hashes (a left event could not say who
left); unkeyed hashes of MAC addresses (a MAC can be guessed back).

**Consequences:** Names are kept. A newer format is refused, never guessed at. Changing Site or Filter starts the list
afresh without sending anything.
