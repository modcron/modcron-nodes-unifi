// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitHttp;
import com.modcron.kit.KitRequest;
import com.modcron.kit.PollingTrigger;
import com.modcron.kit.Sleeper;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A node's connection to one UniFi console: calls under {@code /proxy/network/integration}, the
 * words for what goes wrong, and finding sites, devices and clients by the names people use.
 * Reads are tried again by the kit as its house rules say; a call that changes something is sent
 * once and never again once it may have arrived.
 */
final class Console implements AutoCloseable {

  /** Where the official local API lives on a UniFi OS console. */
  static final String PREFIX = "/proxy/network/integration";

  /** The most the console gives in one page. */
  static final int PAGE = 200;

  /** How long a list of sites is kept before it is asked for again. */
  static final Duration SITES_KEPT = Duration.ofMinutes(1);

  /** How many sites, devices or names an error lists. */
  static final int NAMED = 20;

  /** A site: its id, its name and the name older APIs call it by. */
  record Site(String id, String name, String reference) {
    @Override
    public String toString() {
      return name + " (" + id + ")";
    }

    ObjectNode json() {
      return Support.F.objectNode().put("id", id).put("name", name).put("internalReference", reference);
    }
  }

  /** One page of a list, and what it says of the whole. */
  record Listed(ArrayNode data, long totalCount) {}

  /** What reading a whole list (up to a largest count) found. */
  record Read(long totalCount, int count, boolean truncated) {}

  private final NodeHost<?> host;
  private final UnifiConsole service;
  private final KitHttp http;
  private final Pin pin;
  private final String origin;
  private volatile List<Site> sites;
  private volatile Instant sitesAt;

  private final Sleeper waits;
  private KitHttp writes; // made when first needed; guarded by this

  private Console(
      NodeHost<?> host, UnifiConsole service, KitHttp http, Pin pin, String origin, Sleeper waits) {
    this.waits = waits;
    this.host = host;
    this.service = service;
    this.http = http;
    this.pin = pin;
    this.origin = origin;
  }

  /**
   * Opens the connection to the console a service names.
   *
   * @param waits how a try again waits: {@code host::sleep}, or a trigger's own wait
   */
  static Console open(NodeHost<?> host, String serviceName, Sleeper waits) throws NodeError {
    if (Support.blank(serviceName)) {
      throw new NodeError("Choose the UniFi console service this node uses.");
    }
    UnifiConsole s = host.service(serviceName, UnifiConsole.class);
    return open(host, s, waits);
  }

  static Console open(NodeHost<?> host, UnifiConsole s, Sleeper waits) throws NodeError {
    if (Support.blank(s.url())) {
      throw new NodeError("The UniFi console service has no console address.");
    }
    if (Support.blank(s.apiKey())) {
      throw new NodeError("The UniFi console service has no API key.");
    }
    String address = s.address();
    if (!address.regionMatches(true, 0, "https://", 0, 8)) {
      throw new NodeError(
          "The console address must start with https:// (the API key goes with every call, so"
              + " http is refused): '"
              + Support.cut(address, 60)
              + "'");
    }
    if (address.contains("?") || address.contains("#")) {
      throw new NodeError("The console address has no place for a ? or a #: give only its address.");
    }
    if (address.toLowerCase(java.util.Locale.ROOT).contains("/proxy/network")) {
      throw new NodeError(
          "The console address is only the console, such as https://192.168.1.1: the nodes add"
              + " /proxy/network/integration themselves.");
    }
    Pin pin = null;
    if (!Support.blank(s.certificateFingerprint())) {
      try {
        pin = Pin.parse(s.certificateFingerprint());
      } catch (IllegalArgumentException e) {
        throw new NodeError("Trusted certificate: " + e.getMessage());
      }
    }
    KitHttp http;
    try {
      http = client(host, s, pin, waits, address, 0);
    } catch (IllegalArgumentException e) {
      throw new NodeError("The console address is not valid: " + e.getMessage());
    }
    return new Console(host, s, http, pin, address, waits);
  }

  /**
   * The largest answer read, in bytes (the kit sets no limit of its own). The parser's working copy
   * of a long text is not counted, so a larger answer could end the server; see
   * docs/notes/answer-stop.md.
   */
  static final long ANSWER_STOP_BYTES = 60L << 20;

  /** The kit's client for this console: {@code maxTries} 0 is the kit's own, 1 sends each once. */
  private static KitHttp client(
      NodeHost<?> host, UnifiConsole s, Pin pin, Sleeper waits, String address, int maxTries) {
    String base = address + PREFIX;
    KitHttp.Builder b;
    if (pin == null) {
      b = KitHttp.of(host, base).waits(waits);
    } else {
      b = KitHttp.of(host, host.httpClient().sslContext(pin.context()), base).waits(waits);
    }
    if (maxTries > 0) {
      b.maxTries(maxTries);
    }
    return b.service("UniFi")
        .answerCap(ANSWER_STOP_BYTES)
        .secretHeader("X-API-KEY", s.apiKey())
        .header("Accept", "application/json")
        .errorWords(Console::words)
        .build();
  }

  /**
   * A client that sends each request once, whatever the method, for a call that changes
   * something: once it may have arrived it is never sent again, and a 429 is reported, not waited
   * out.
   */
  private synchronized KitHttp writer() {
    if (writes == null) {
      writes = client(host, service, pin, waits, origin, 1);
    }
    return writes;
  }

  /** As {@link #send}, once only: for a call that changes something. */
  KitAnswer sendOnce(KitRequest r) throws NodeError {
    try {
      return writer().send(r);
    } catch (CallFailed f) {
      throw failure(f);
    }
  }

  /** The service this connection was opened from, to tell whether it changed. */
  UnifiConsole service() {
    return service;
  }

  /** The service's own words for an error answer; null for the kit's. */
  static String words(int status, String answer) {
    String detail = detail(answer);
    return switch (status) {
      case 401 ->
          "UniFi answered 401: the console refused the API key (it is wrong, deleted or expired)."
              + " Check the API key in the UniFi console service; a new one is made in the UniFi"
              + " Network application under Settings, Control Plane, Integrations"
              + (detail.isEmpty() ? "" : " (" + detail + ")");
      case 403 ->
          "UniFi answered 403: the account that made the API key may not do this"
              + (detail.isEmpty() ? "" : " (" + detail + ")");
      case 404 -> "UniFi answered 404: not found" + (detail.isEmpty() ? "" : " (" + detail + ")");
      default -> detail.isEmpty() ? null : "UniFi answered " + status + ": " + detail;
    };
  }

  /** The console's own message from an error answer (its message and code), or "". */
  private static String detail(String answer) {
    if (answer == null || answer.isBlank()) {
      return "";
    }
    try {
      JsonNode n = new tools.jackson.databind.json.JsonMapper().readTree(answer);
      String m = Support.str(n, "message");
      String c = Support.str(n, "code");
      if (m.isEmpty()) {
        return "";
      }
      return Support.cut(m, 300) + (c.isEmpty() ? "" : " [" + c + "]");
    } catch (RuntimeException notJson) {
      return "";
    }
  }

  // ---- calls ----

  /** Sends a request; a failure to make the TLS connection is said in words with the fingerprint. */
  KitAnswer send(KitRequest r) throws NodeError {
    try {
      return http.send(r);
    } catch (CallFailed f) {
      throw failure(f);
    }
  }

  /** A GET, parsed. */
  JsonNode get(String path, Map<String, String> query) throws NodeError {
    return get(path, query, false);
  }

  JsonNode get(String path, Map<String, String> query, boolean holding) throws NodeError {
    KitRequest r = KitRequest.get(path);
    if (holding) {
      r.holding();
    }
    if (query != null) {
      query.forEach(r::query);
    }
    try (KitAnswer a = send(r)) {
      return a.json();
    } catch (CallFailed f) {
      throw failure(f);
    }
  }

  /**
   * A failure in the TLS handshake, which the kit reports as a lost connection (and, for a call that
   * changes something, as one that may have been carried out): nothing was sent, since the
   * handshake comes first, so it is said so here.
   */
  private NodeError failure(CallFailed f) {
    return f.kind() == CallFailed.Kind.CERTIFICATE ? tlsFailure(f) : f;
  }

  private NodeError tlsFailure(CallFailed f) {
    String words;
    if (pin != null) {
      String seen = pin.lastSeenShown();
      words =
          "The console at "
              + origin
              + " did not show the trusted certificate"
              + (seen == null ? "" : " (it showed " + seen + ")")
              + "; the trusted one is "
              + pin.shown()
              + ". If the console's certificate was replaced, paste the new fingerprint into the"
              + " UniFi console service's Trusted certificate; if you did not expect that, something"
              + " else is answering at that address. Nothing was sent.";
    } else {
      String seen = Probe.fingerprint(host, origin);
      words =
          "This server does not trust the certificate the console at "
              + origin
              + " shows"
              + (seen == null ? "" : " (" + seen + ")")
              + ". A console's own certificate is usually self-signed. If you trust it, compare"
              + " that fingerprint with the console's own (its certificate in the browser) and"
              + " paste it into the UniFi console service's Trusted certificate. Nothing was sent.";
    }
    return new ConsoleError(words, PollingTrigger.Trouble.UNREACHABLE, f);
  }

  // ---- lists ----

  /** One page of a list. */
  Listed page(String path, long offset, int limit, String filter) throws NodeError {
    return page(path, offset, limit, filter, false);
  }

  /**
   * One page of a list. {@code holding}: the caller holds working memory of its own (the items
   * gathered so far), so the read never waits for more: it is refused at once ({@code Overloaded}).
   */
  Listed page(String path, long offset, int limit, String filter, boolean holding)
      throws NodeError {
    Map<String, String> q = new LinkedHashMap<>();
    q.put("offset", Long.toString(offset));
    q.put("limit", Integer.toString(limit));
    if (!Support.blank(filter)) {
      q.put("filter", filter.strip());
    }
    JsonNode n = get(path, q, holding);
    JsonNode data = n.path("data");
    if (!data.isArray()) {
      throw new ConsoleError(
          "The console answered " + path + " with something that is not a UniFi list: is "
              + origin
              + " a UniFi Network application?",
          PollingTrigger.Trouble.OUTAGE,
          null);
    }
    return new Listed((ArrayNode) data, n.path("totalCount").asLong(data.size()));
  }

  /**
   * Reads a list page by page, giving each item to {@code each}, until it is read or {@code
   * largest} items have been given.
   */
  Read readAll(String path, String filter, int largest, Consumer<JsonNode> each) throws NodeError {
    return readAll(path, filter, largest, each, false);
  }

  /**
   * As {@link #readAll(String, String, int, Consumer)}; {@code holding}: the caller holds working
   * memory for the items it has been given, so a page after the first is read without waiting for
   * more (refused at once as {@code Overloaded}, which two lists each holding items and waiting for
   * the other's would otherwise wait out). The first page waits for room as any read.
   */
  Read readAll(
      String path, String filter, int largest, Consumer<JsonNode> each, boolean holding)
      throws NodeError {
    long offset = 0;
    int given = 0;
    long total = 0;
    while (true) {
      int want = Math.min(PAGE, largest - given);
      if (want <= 0) {
        return new Read(total, given, total > given);
      }
      Listed p = page(path, offset, want, filter, holding && given > 0);
      total = p.totalCount();
      for (JsonNode item : p.data()) {
        each.accept(item);
        given++;
      }
      offset += p.data().size();
      if (p.data().isEmpty() || offset >= total) {
        return new Read(total, given, false);
      }
    }
  }

  // ---- sites ----

  /** The console's sites, kept for a minute. */
  List<Site> sites(boolean fresh) throws NodeError {
    List<Site> kept = sites;
    Instant at = sitesAt;
    if (!fresh && kept != null && at != null && host.now().isBefore(at.plus(SITES_KEPT))) {
      return kept;
    }
    List<Site> found = new ArrayList<>();
    readAll(
        "/v1/sites",
        null,
        1000,
        s ->
            found.add(
                new Site(
                    Support.str(s, "id"),
                    Support.str(s, "name"),
                    Support.str(s, "internalReference"))));
    sites = List.copyOf(found);
    sitesAt = host.now();
    return sites;
  }

  /**
   * Finds a site by its id, name or internal reference ({@code default}). Empty means the console's
   * only site; with several, the error names them.
   */
  Site site(String ref) throws NodeError {
    String want = ref == null ? "" : ref.strip();
    for (boolean fresh : new boolean[] {false, true}) {
      List<Site> all = sites(fresh);
      if (want.isEmpty()) {
        if (all.size() == 1) {
          return all.get(0);
        }
        if (all.isEmpty()) {
          throw new NodeError("The console has no sites.");
        }
        if (fresh || all.size() > 1) {
          throw new NodeError(
              "This console has "
                  + all.size()
                  + " sites; say which one: "
                  + namesOf(all)
                  + ".");
        }
      }
      for (Site s : all) {
        if (s.id().equalsIgnoreCase(want)) {
          return s;
        }
      }
      List<Site> byName = new ArrayList<>();
      for (Site s : all) {
        if (s.name().equalsIgnoreCase(want) || s.reference().equalsIgnoreCase(want)) {
          byName.add(s);
        }
      }
      if (byName.size() == 1) {
        return byName.get(0);
      }
      if (byName.size() > 1) {
        throw new NodeError(
            "More than one site is called '"
                + Support.cut(want, 60)
                + "': give its id: "
                + namesOf(byName)
                + ".");
      }
      if (fresh) {
        throw new NodeError(
            "There is no site '"
                + Support.cut(want, 60)
                + "' on this console. The sites there are: "
                + namesOf(all)
                + ".");
      }
    }
    throw new IllegalStateException("unreachable");
  }

  static String namesOf(List<Site> all) {
    StringBuilder b = new StringBuilder();
    int n = 0;
    for (Site s : all) {
      if (n == NAMED) {
        b.append(", and ").append(all.size() - NAMED).append(" more");
        break;
      }
      if (n++ > 0) {
        b.append(", ");
      }
      b.append(s);
    }
    return b.toString();
  }

  // ---- devices and clients by name ----

  /**
   * Finds an adopted device of a site by its id, MAC address or name, giving its overview. Not
   * found, the error names the devices that exist.
   */
  JsonNode device(Site site, String ref) throws NodeError {
    String path = "/v1/sites/" + site.id() + "/devices";
    String want = ref.strip();
    if (Support.UUID.matcher(want).matches()) {
      try {
        return get(path + "/" + want.toLowerCase(java.util.Locale.ROOT), null);
      } catch (CallFailed f) {
        if (f.status() == 404) {
          throw noDevice(site, want);
        }
        throw f;
      }
    }
    String filter;
    if (Support.MAC.matcher(want).matches()) {
      filter = "macAddress.eq('" + Support.normaliseMac(want) + "')";
    } else {
      String q = Support.filterText(want);
      if (q == null) {
        throw new NodeError(
            "A device name with a ' or a \\ in it cannot be looked up by name: give the device's id"
                + " or MAC address.");
      }
      filter = "name.eq(" + q + ")";
    }
    Listed l = page(path, 0, 2, filter);
    if (l.data().isEmpty()) {
      throw noDevice(site, want);
    }
    if (l.totalCount() > 1 || l.data().size() > 1) {
      throw new NodeError(
          "More than one device in site "
              + site.name()
              + " is called '"
              + Support.cut(want, 60)
              + "': give its id or MAC address.");
    }
    return l.data().get(0);
  }

  private NodeError noDevice(Site site, String want) {
    String names;
    try {
      Listed l = page("/v1/sites/" + site.id() + "/devices", 0, NAMED, null);
      StringBuilder b = new StringBuilder();
      for (JsonNode d : l.data()) {
        if (b.length() > 0) {
          b.append(", ");
        }
        b.append(Support.str(d, "name"))
            .append(" (")
            .append(Support.str(d, "macAddress"))
            .append(", ")
            .append(Support.str(d, "id"))
            .append(")");
      }
      if (l.totalCount() > l.data().size()) {
        b.append(", and ").append(l.totalCount() - l.data().size()).append(" more");
      }
      names = b.length() == 0 ? "there are no devices in it" : "the devices there are: " + b;
    } catch (NodeError e) {
      names = "(could not list the devices: " + e.getMessage() + ")";
    }
    return new NodeError(
        "There is no device '" + Support.cut(want, 60) + "' in site " + site.name() + "; " + names + ".");
  }

  /**
   * Finds a connected client of a site by its id, MAC address or IP address, giving its overview.
   * Clients are listed only while they are connected.
   */
  JsonNode client(Site site, String ref) throws NodeError {
    String path = "/v1/sites/" + site.id() + "/clients";
    String want = ref.strip();
    if (Support.UUID.matcher(want).matches()) {
      try {
        return get(path + "/" + want.toLowerCase(java.util.Locale.ROOT), null);
      } catch (CallFailed f) {
        if (f.status() == 404) {
          throw noClient(site, want);
        }
        throw f;
      }
    }
    String filter;
    if (Support.MAC.matcher(want).matches()) {
      filter = "macAddress.eq('" + Support.normaliseMac(want) + "')";
    } else if (Support.IPV4.matcher(want).matches()
        || (want.contains(":") && want.matches("[0-9a-fA-F:.]+"))) {
      filter = "ipAddress.eq('" + want.toLowerCase(java.util.Locale.ROOT) + "')";
    } else {
      throw new NodeError(
          "Give the client's id, MAC address or IP address, not '" + Support.cut(want, 60) + "'.");
    }
    Listed l = page(path, 0, 2, filter);
    if (l.data().isEmpty()) {
      throw noClient(site, want);
    }
    if (l.data().size() > 1) {
      throw new NodeError(
          "More than one client in site "
              + site.name()
              + " has '"
              + Support.cut(want, 60)
              + "': give its id.");
    }
    return l.data().get(0);
  }

  private NodeError noClient(Site site, String want) {
    return new NodeError(
        "There is no connected client '"
            + Support.cut(want, 60)
            + "' in site "
            + site.name()
            + ". The console lists a client only while it is connected: check its MAC or IP"
            + " address, or its id from UniFi List.");
  }

  /** Words for a 404 under a site path, naming the sites that exist; for UniFi Call. */
  NodeError notFound(String path, CallFailed f) {
    String[] parts = path.split("/");
    // /v1/sites/{siteId}/...
    if (parts.length >= 4 && parts[1].equals("v1") && parts[2].equals("sites")) {
      try {
        List<Site> all = sites(true);
        boolean known = all.stream().anyMatch(s -> s.id().equalsIgnoreCase(parts[3]));
        if (!known) {
          return new NodeError(
              "There is no site '"
                  + Support.cut(parts[3], 60)
                  + "' on this console (UniFi answered 404). The sites there are: "
                  + namesOf(all)
                  + ".",
              f);
        }
        if (parts.length >= 6 && parts[4].equals("devices")) {
          Site s = all.stream().filter(x -> x.id().equalsIgnoreCase(parts[3])).findFirst().get();
          return new NodeError(noDevice(s, parts[5]).getMessage(), f);
        }
        return new NodeError(
            f.getMessage() + " The site exists; it is the thing under it that was not found.", f);
      } catch (NodeError e) {
        return f;
      }
    }
    return f;
  }

  @Override
  public synchronized void close() {
    http.close();
    if (writes != null) {
      writes.close();
    }
  }

  // ---- reading the certificate of a console that is not trusted ----

  /**
   * Reads the certificate a console shows, to say its fingerprint in an error. It connects, takes
   * the certificate and sends one empty HEAD request: no key and nothing else leaves; what comes
   * back is ignored. Used only after a connection failed for want of a trusted certificate.
   */
  static final class Probe {
    private Probe() {}

    static String fingerprint(NodeHost<?> host, String origin) {
      AtomicReference<String> seen = new AtomicReference<>();
      try {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[] {new Recording(seen)}, null);
        HttpClient c = host.httpClient().sslContext(ctx).connectTimeout(Duration.ofSeconds(5)).build();
        try {
          c.send(
              HttpRequest.newBuilder(URI.create(origin + "/"))
                  .method("HEAD", HttpRequest.BodyPublishers.noBody())
                  .timeout(Duration.ofSeconds(5))
                  .build(),
              HttpResponse.BodyHandlers.discarding());
        } finally {
          c.shutdownNow();
        }
      } catch (Exception ignored) {
        // what was seen, if anything, is all that is wanted
      }
      String hex = seen.get();
      return hex == null ? null : Pin.show(hex);
    }

    /** Takes the certificate to read it, and trusts nothing: the probe's call carries nothing. */
    private static final class Recording extends X509ExtendedTrustManager {
      private final AtomicReference<String> seen;

      Recording(AtomicReference<String> seen) {
        this.seen = seen;
      }

      private void note(X509Certificate[] chain) {
        try {
          if (chain != null && chain.length > 0) {
            seen.set(Pin.fingerprintOf(chain[0]));
          }
        } catch (java.security.cert.CertificateException ignored) {
          // not readable: nothing noted
        }
      }

      @Override
      public void checkServerTrusted(X509Certificate[] chain, String authType) {
        note(chain);
      }

      @Override
      public void checkServerTrusted(X509Certificate[] chain, String authType, java.net.Socket s) {
        note(chain);
      }

      @Override
      public void checkServerTrusted(
          X509Certificate[] chain, String authType, javax.net.ssl.SSLEngine e) {
        note(chain);
      }

      @Override
      public void checkClientTrusted(X509Certificate[] chain, String authType) {}

      @Override
      public void checkClientTrusted(X509Certificate[] chain, String authType, java.net.Socket s) {}

      @Override
      public void checkClientTrusted(
          X509Certificate[] chain, String authType, javax.net.ssl.SSLEngine e) {}

      @Override
      public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
      }
    }
  }

  /** Keeps one open connection for a node, opened again when its service changes. */
  static final class Holder implements AutoCloseable {
    private Console console;

    /** The connection for this service, opened at the first use. */
    synchronized Console get(NodeHost<?> host, String serviceName, Sleeper waits)
        throws NodeError {
      if (Support.blank(serviceName)) {
        throw new NodeError("Choose the UniFi console service this node uses.");
      }
      return get(host, host.service(serviceName, UnifiConsole.class), waits);
    }

    /** The connection for these settings; opened again when they differ from the last ones. */
    synchronized Console get(NodeHost<?> host, UnifiConsole s, Sleeper waits) throws NodeError {
      if (console != null && Objects.equals(console.service(), s)) {
        return console;
      }
      if (console != null) {
        console.close();
        console = null;
      }
      console = open(host, s, waits);
      return console;
    }

    @Override
    public synchronized void close() {
      if (console != null) {
        console.close();
        console = null;
      }
    }
  }
}
