# Modcron UniFi nodes

Nodes for [Modcron](https://github.com/modcron) that work with a UniFi console on your own network, through
Ubiquiti's **official local API** (the "Integrations API" of the UniFi Network application, called with an API key).

**Beta: never tried against a real console.** Everything here is tested against a stand-in console that answers as
Ubiquiti's published API description (UniFi Network application 11.1.61) says. Ubiquiti publishes this API and
numbers it with the Network application, but it is young and may change between Network versions; this plugin was
written against 11.1.61. Run it on a console you can afford to try it on first.

## What it can and cannot do

It can do what the official API offers, and no more:

| Node | What it does |
|---|---|
| **UniFi List** | Lists sites, the adopted devices of a site, the clients connected to a site, or the devices waiting to be adopted. Reads page by page up to a *Largest count* (1000 unless set, at most 10000), with the console's own filter. |
| **UniFi Device** | One device, found by id, MAC address or name: its details and latest statistics; restart it; or power-cycle the PoE of one switch port. |
| **UniFi Client** | One connected client, found by id, MAC address or IP address: its details; authorize a guest (with a time, data and speed limit) or unauthorize one. |
| **UniFi In** | A trigger. Watches the clients or the devices and sends one message for each that **joined**, **left** or **changed**. |
| **UniFi Call** | Any other path of the official API (networks, Wi-Fi, firewall policies, hotspot vouchers …). |

**It cannot block, kick or forget an ordinary client**, and it cannot do anything else that Ubiquiti's published API
does not offer. Those are only in the console's old, undocumented API (a cookie sign-in), which this plugin does
not use and cannot reach: UniFi Call takes paths starting with `/v1/` of the official API only. Ubiquiti's
guest authorization is what the API gives for guests; for anything else, watch the API description for what is added.

## Set up

1. In the UniFi Network application make an API key (Settings, Control Plane, Integrations, Create API Key). It is
   shown once. It has the rights of the account that made it, so use an account that may do only what your flows need.
2. In Modcron, under Services, add a **UniFi console**: its address (`https://192.168.1.1`, no path; https only,
   because the key goes with every call) and the key. The key is kept in the server's encrypted secrets file and appears in no error,
   log line or message.
3. Put the service in each UniFi node.

### The console's certificate

A console's own certificate is usually self-signed, so a Modcron server does not trust it. The service has an
optional **Trusted certificate**: the SHA-256 fingerprint of the console's certificate (as a browser or
`openssl x509 -fingerprint -sha256` shows it). With it, the nodes talk to that certificate and no other. Its name and
dates are not looked at, but it must be exactly the one named. There is no "accept any certificate" switch.

Left empty, the certificate must be one the server trusts. When it is not, the error gives the fingerprint the console
showed, so you can compare it with the console's own and paste it into the service. To read that fingerprint the
node connects once and sends one empty request with no key; nothing else leaves.

## UniFi In

Every *Poll interval* (60 s unless set; at least 10) it reads the whole list, up to *Largest count* (1000 unless set,
at most 5000, all sites together), and compares it with the list it saved last time. The console has no way to push
events.

- A message is `{event, kind, site, client | device, changedFields}`. A client changes when its name, IP address,
  type, uplink device, access or connection time changes; a device when its name, IP address, model, firmware or
  state changes (and then the message says its `previous.state`).
- A client that left is no longer listed by the console, so a **left** message carries only the id and the name the
  node saw last.
- The first start, and a start after *Site* or *Filter* was changed, only learns what is there and sends nothing old.
- The saved list is the node's saved place in node context. It has one short entry for each client or device, keyed
  by an HMAC of the site and the MAC address with a key of the node's own, so **it holds no MAC or IP address**; it
  does hold the names, up to *Largest count* of them (about 150 bytes each). It is written only after the events
  it accounts for were sent, so a restart or an upgrade loses nothing and sends nothing twice. Its format is
  numbered: a newer plugin's list is refused in words, never guessed at.
- More clients or devices than *Largest count* is refused in words, and nothing is cut off or sent until the count is
  raised or a filter narrows the list.
- A burst is sent in pages of 100.
- A client that comes and goes between two looks is not seen.
- When the console cannot be reached, or answers "not now", the node raises its alarm and keeps trying. It also keeps
  trying, more slowly, when something needs a change (a 403, a site that is not there, a setting). A refused API key
  can end the polling, and only at a *Poll interval* under 150 seconds.
- A refused API key at a *Poll interval* under 150 seconds: the first new try comes after one interval, the others
  further apart. After 5 refusals with the same UniFi console service settings, spread over at least 16 intervals and
  331 seconds (the last try comes after about 22
  minutes at 60 seconds), the node makes no more calls and its alarm stays. When the UniFi console service is changed
  (the API key, the address or the trusted certificate), it tries again at the next interval and goes on by itself;
  the changes since the last look are sent, once. If the key is right after all, reset the node.
- A refused API key at 150 seconds or more: the node keeps trying at its interval, with its alarm on: it does not end its
  polling at all.

## Changes are sent once

A restart, a power cycle, a guest authorization or any UniFi Call that is not a GET is sent **once**. If its answer
is lost, or cannot be read, the error says it **may have been carried out** and to look before sending it again;
Modcron never sends it twice by itself. (A 429, where the console says it did nothing, is not waited out for these
either: the error says so.) Reads are tried again after a short outage, as Modcron's plugin kit does everywhere.

## Simulate

When a flow is simulated, reads run (UniFi List, the lookup of a device or client, a GET). Anything that would change
the console is not sent: the result says what would be done (`simulated: true`, `would: …`).

## Errors in words

- **An answer over 60 MB is refused**; for a call that changes something, the error says it may have been carried out.
- **401**: the console refused the API key, and where to make a new one.
- **A site or device that does not exist**: the error names the sites (or the devices of the site) that do.
- **A client that is not connected**: the console lists a client only while it is connected, and the error says so.
- **A certificate that is not the trusted one**: both fingerprints are named, and nothing was sent.

## Limits

Lists and the watch are bounded, and proven on a 128 MB server: a test runs UniFi List at its largest (10,000
clients) and UniFi In watching 4,000 with 1,000 more joining, two at once, in a JVM with `-Xmx128m`; each ends in a
result or in a refusal in words, never in an exit.

## Build

Needs Java 26 or newer and Maven, and the Modcron Node API, the plugin kit and Modcron's test harness in the local
Maven repository (none is published yet). `mvn verify` builds the jar in `target/` and runs the tests, which use a
stand-in console on `127.0.0.1` (a self-signed test certificate made with the JDK's `keytool`); no real console, and
nothing outside the machine, is ever called.

## Words and decisions

The words these nodes use are in [GLOSSARY.md](GLOSSARY.md); the decisions behind the surprising rules (only the
official API, the certificate named by its fingerprint, UniFi In's saved list) are in [docs/adr](docs/adr).

## Licence

Apache License 2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE). Copyright 2026 Luumo Factory Limited. Not
affiliated with Ubiquiti Inc.; UniFi is their trademark.
