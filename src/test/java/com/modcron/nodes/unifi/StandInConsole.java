// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stand-in for a UniFi console over TLS (a self-signed test certificate), serving the
 * Integrations API under /proxy/network/integration as Ubiquiti's published API description
 * (Network application 11.1.61) says: the same paths, the same paging (offset, limit up to 200,
 * totalCount), the same field names, X-API-KEY, the same error object. It keeps a small console in
 * memory that a test changes, and notes every request. No real console is ever called.
 */
final class StandInConsole implements AutoCloseable {
  static final String KEY = "test-key-0123456789abcdef-not-real";
  static final String API = "/proxy/network/integration";
  static final JsonNodeFactory F = JsonNodeFactory.instance;
  static final JsonMapper JSON = JsonMapper.builder().build();

  /** What one request was. */
  record Seen(String method, String path, Map<String, String> query, Map<String, String> headers, String body) {
    String q(String name) {
      return query.get(name);
    }

    JsonNode json() {
      return JSON.readTree(body);
    }
  }

  /** One scripted answer: a status and body, or a dropped connection, or none at all. */
  record Answer(int status, String body, boolean drop, boolean silent) {
    static Answer json(Object o) {
      return new Answer(200, o.toString(), false, false);
    }

    static Answer status(int status, String body) {
      return new Answer(status, body, false, false);
    }

    static Answer dropped() {
      return new Answer(0, "", true, false);
    }

    static Answer never() {
      return new Answer(0, "", false, true);
    }

    static Answer empty() {
      return new Answer(200, "", false, false);
    }
  }

  final String siteId = "88f7af54-98f8-306a-a1c7-c9349722b1f6";
  final String siteId2 = "5b3a2f10-1111-4b7c-9d2f-0a0a0a0a0a0a";
  final List<ObjectNode> sites = new CopyOnWriteArrayList<>();
  final List<ObjectNode> devices = new CopyOnWriteArrayList<>();
  final List<ObjectNode> clients = new CopyOnWriteArrayList<>();
  final List<ObjectNode> clients2 = new CopyOnWriteArrayList<>();
  final List<Seen> seen = new CopyOnWriteArrayList<>();
  final Map<String, Function<Seen, Answer>> overrides = new java.util.concurrent.ConcurrentHashMap<>();
  final List<String> trail = new CopyOnWriteArrayList<>();
  final String fingerprint;
  final String fingerprintHex;

  private final HttpsServer server;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final AtomicBoolean closed = new AtomicBoolean();
  private volatile String key = KEY;

  /** More than 0: the default site has this many clients, made as pages are asked for. */
  volatile int synthetic;

  /** The same for the second site. */
  volatile int synthetic2;
  private final Object gate = new Object();

  StandInConsole(Certs.Identity identity) throws IOException {
    this.fingerprint = identity.fingerprint();
    this.fingerprintHex = identity.fingerprintHex();
    server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 200);
    server.setHttpsConfigurator(new HttpsConfigurator(identity.context()));
    server.setExecutor(threads);
    server.createContext("/", this::serve);
    server.start();
    sites.add(F.objectNode().put("id", siteId).put("internalReference", "default").put("name", "Default"));
    devices.add(device("02:00:00:00:00:0a", "Office AP", "UAP6", "ONLINE", "accessPoint"));
    devices.add(switchDevice("02:00:00:00:00:0b", "Rack Switch", "USW8P", "ONLINE", 8));
  }

  static StandInConsole start() throws Exception {
    return new StandInConsole(Certs.make("console"));
  }

  String url() {
    return "https://127.0.0.1:" + server.getAddress().getPort();
  }

  void useKey(String key) {
    this.key = key;
  }

  /** A second site, as a console with several has. */
  StandInConsole withSecondSite() {
    sites.add(F.objectNode().put("id", siteId2).put("internalReference", "branch").put("name", "Branch"));
    return this;
  }

  // ---- the console's things, in the shapes of the API description ----

  static ObjectNode device(String mac, String name, String model, String state, String feature) {
    ObjectNode d = F.objectNode();
    d.put("id", UUID.nameUUIDFromBytes(mac.getBytes(StandardCharsets.UTF_8)).toString());
    d.put("macAddress", mac);
    d.put("ipAddress", "192.168.1." + (Math.abs(mac.hashCode()) % 200 + 10));
    d.put("name", name);
    d.put("model", model);
    d.put("state", state);
    d.put("supported", true);
    d.put("firmwareVersion", "6.6.55");
    d.put("firmwareUpdatable", false);
    d.putArray("features").add(feature);
    d.putArray("interfaces").add(feature.equals("switching") ? "ports" : "radios");
    return d;
  }

  static ObjectNode switchDevice(String mac, String name, String model, String state, int ports) {
    ObjectNode d = device(mac, name, model, state, "switching");
    d.put("_ports", ports);
    return d;
  }

  /** A wireless client. */
  ObjectNode client(String mac, String name, String ip) {
    ObjectNode c = F.objectNode();
    c.put("id", UUID.nameUUIDFromBytes(("c" + mac).getBytes(StandardCharsets.UTF_8)).toString());
    c.put("type", "WIRELESS");
    c.put("name", name);
    c.put("macAddress", mac);
    c.put("ipAddress", ip);
    c.put("connectedAt", "2026-12-09T08:00:00Z");
    c.put("uplinkDeviceId", devices.getFirst().path("id").asString());
    c.putObject("access").put("type", "DEFAULT");
    return c;
  }

  /** Client number i of a large console: made when asked for, never kept. */
  ObjectNode syntheticClient(int i) {
    return client(String.format("02:00:%02x:%02x:%02x:%02x", i >> 24 & 255, i >> 16 & 255, i >> 8 & 255, i & 255), "client-" + i, "10." + (i >> 16 & 255) + "." + (i >> 8 & 255) + "." + (i & 255));
  }

  ObjectNode guest(String mac, String name, String ip, boolean authorized) {
    ObjectNode c = client(mac, name, ip);
    ((ObjectNode) c.path("access")).put("type", "GUEST").put("authorized", authorized);
    return c;
  }

  /** A device's details: its overview with interfaces in full. */
  static ObjectNode details(ObjectNode overview) {
    ObjectNode d = overview.deepCopy();
    d.remove("_ports");
    ObjectNode interfaces = F.objectNode();
    if (overview.has("_ports")) {
      ArrayNode ports = interfaces.putArray("ports");
      for (int i = 1; i <= overview.path("_ports").asInt(); i++) {
        ObjectNode p = ports.addObject();
        p.put("idx", i).put("state", "UP").put("connector", "RJ45").put("speedMbps", 1000).put("maxSpeedMbps", 1000);
        if (i <= 4) {
          p.putObject("poe").put("enabled", true).put("standard", "802.3at").put("state", "UP").put("type", 2);
        }
      }
    } else {
      interfaces.putArray("radios");
    }
    d.set("interfaces", interfaces);
    d.put("configurationId", "7596498d2f367dc2");
    d.put("provisionedAt", "2026-12-01T10:00:00Z");
    return d;
  }

  void script(String method, String path, Function<Seen, Answer> script) {
    overrides.put(method + " " + path, script);
  }

  void clearScripts() {
    overrides.clear();
  }

  /** Requests that were not reads. */
  List<Seen> changes() {
    return seen.stream().filter(s -> !s.method().equals("GET")).toList();
  }

  List<Seen> gets(String path) {
    return seen.stream().filter(s -> s.method().equals("GET") && s.path().equals(API + path)).toList();
  }

  // ---- serving ----

  private void serve(HttpExchange x) throws IOException {
    byte[] raw = x.getRequestBody().readAllBytes();
    Map<String, String> headers = new LinkedHashMap<>();
    x.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(java.util.Locale.ROOT), v.getFirst()));
    Seen s =
        new Seen(
            x.getRequestMethod(),
            x.getRequestURI().getRawPath(),
            query(x.getRequestURI().getRawQuery()),
            Collections.unmodifiableMap(headers),
            new String(raw, StandardCharsets.UTF_8));
    seen.add(s);
    Answer a;
    try {
      a = answer(s);
    } catch (RuntimeException e) {
      a = Answer.status(500, error(500, "INTERNAL_SERVER_ERROR", "stand-in failed: " + e).toString());
    }
    if (a.silent()) {
      synchronized (gate) {
        while (!closed.get()) {
          try {
            gate.wait(100);
          } catch (InterruptedException e) {
            break;
          }
        }
      }
      x.close();
      return;
    }
    if (a.drop()) {
      x.close();
      return;
    }
    x.getResponseHeaders().add("Content-Type", "application/json");
    byte[] body = a.body().getBytes(StandardCharsets.UTF_8);
    try {
      x.sendResponseHeaders(a.status(), body.length == 0 || x.getRequestMethod().equals("HEAD") ? -1 : body.length);
      if (body.length > 0) {
        x.getResponseBody().write(body);
      }
    } catch (IOException e) {
      // the caller gave up
    } finally {
      x.close();
    }
  }

  static ObjectNode error(int status, String name, String message) {
    ObjectNode o = F.objectNode();
    o.put("statusCode", status).put("statusName", name).put("message", message);
    o.put("code", "api." + name.toLowerCase(java.util.Locale.ROOT));
    o.put("timestamp", "2026-12-09T08:00:00.000Z");
    return o;
  }

  private Answer answer(Seen s) {
    Function<Seen, Answer> o = overrides.get(s.method() + " " + s.path());
    if (o == null) {
      o = overrides.get(s.method() + " *");
    }
    if (o != null) {
      Answer a = o.apply(s);
      if (a != null) {
        return a;
      }
    }
    if (!s.path().startsWith(API + "/")) {
      return Answer.status(404, "{\"message\":\"not the integration API\"}");
    }
    if (!key.equals(s.headers().get("x-api-key"))) {
      return Answer.status(401, error(401, "UNAUTHORIZED", "Missing or invalid credentials").toString());
    }
    String path = s.path().substring(API.length());
    if (s.method().equals("GET") && path.equals("/v1/info")) {
      return Answer.json(F.objectNode().put("applicationVersion", "11.1.61"));
    }
    if (s.method().equals("GET") && path.equals("/v1/sites")) {
      return page(s, new ArrayList<>(sites), "name");
    }
    if (s.method().equals("GET") && path.equals("/v1/pending-devices")) {
      return page(s, new ArrayList<>(), "macAddress");
    }
    Matcher m = Pattern.compile("/v1/sites/([^/]+)/(devices|clients)(?:/([^/]+))?(?:/(.*))?").matcher(path);
    if (!m.matches()) {
      return Answer.status(404, error(404, "NOT_FOUND", "Unknown path " + path).toString());
    }
    String site = m.group(1);
    List<ObjectNode> pool;
    if (site.equals(siteId)) {
      pool = m.group(2).equals("devices") ? devices : clients;
    } else if (site.equals(siteId2)) {
      pool = m.group(2).equals("devices") ? new ArrayList<>() : clients2;
    } else {
      return Answer.status(404, error(404, "NOT_FOUND", "Site " + site + " not found").toString());
    }
    String id = m.group(3);
    String rest = m.group(4);
    if (id == null) {
      if (s.method().equals("GET")) {
        return page(s, new ArrayList<>(pool), null);
      }
      return Answer.status(405, error(405, "METHOD_NOT_ALLOWED", "no").toString());
    }
    ObjectNode found = null;
    for (ObjectNode n : pool) {
      if (n.path("id").asString().equals(id)) {
        found = n;
      }
    }
    if (found == null) {
      return Answer.status(404, error(404, "NOT_FOUND", m.group(2).equals("devices") ? "Device " + id + " not found" : "Client " + id + " not found").toString());
    }
    if (m.group(2).equals("devices")) {
      if (s.method().equals("GET") && rest == null) {
        return Answer.json(details(found));
      }
      if (s.method().equals("GET") && "statistics/latest".equals(rest)) {
        ObjectNode st = F.objectNode().put("uptimeSec", 123456).put("cpuUtilizationPct", 3.5).put("memoryUtilizationPct", 41.0);
        st.putObject("interfaces").putArray("radios");
        st.putObject("uplink").put("rxRateBps", 1000).put("txRateBps", 2000);
        return Answer.json(st);
      }
      if (s.method().equals("POST") && "actions".equals(rest)) {
        return "RESTART".equals(s.json().path("action").asString())
            ? Answer.empty()
            : Answer.status(400, error(400, "BAD_REQUEST", "Unknown action").toString());
      }
      Matcher pm = Pattern.compile("interfaces/ports/(\\d+)/actions").matcher(rest == null ? "" : rest);
      if (s.method().equals("POST") && pm.matches()) {
        return "POWER_CYCLE".equals(s.json().path("action").asString())
            ? Answer.empty()
            : Answer.status(400, error(400, "BAD_REQUEST", "Unknown action").toString());
      }
    } else {
      if (s.method().equals("GET") && rest == null) {
        return Answer.json(found);
      }
      if (s.method().equals("POST") && "actions".equals(rest)) {
        JsonNode b = s.json();
        ObjectNode r = F.objectNode().put("action", b.path("action").asString());
        ObjectNode auth = F.objectNode().put("authorizationMethod", "API").put("authorizedAt", "2026-12-09T09:00:00Z");
        auth.put("expiresAt", "2026-12-09T10:00:00Z");
        if (b.has("timeLimitMinutes")) {
          auth.put("expiresAt", "2026-12-09T09:" + String.format("%02d", Math.min(59, b.path("timeLimitMinutes").asInt())) + ":00Z");
        }
        if (b.path("action").asString().equals("AUTHORIZE_GUEST_ACCESS")) {
          r.set("grantedAuthorization", auth);
          ((ObjectNode) found.path("access")).put("authorized", true);
        } else {
          r.set("revokedAuthorization", auth);
          ((ObjectNode) found.path("access")).put("authorized", false);
        }
        return Answer.json(r);
      }
    }
    return Answer.status(404, error(404, "NOT_FOUND", "Unknown path " + path).toString());
  }

  /** A page of a list, with the filters the tests use: property.eq('x') and property.like('x*'). */
  private Answer page(Seen s, List<ObjectNode> all, String unused) {
    String filter = s.q("filter");
    List<ObjectNode> list = all;
    if (filter != null && !filter.isBlank()) {
      Matcher fm = Pattern.compile("([A-Za-z.]+)\\.(eq|like)\\('(.*)'\\)").matcher(filter);
      if (fm.matches()) {
        String prop = fm.group(1);
        String value = fm.group(3);
        boolean like = fm.group(2).equals("like");
        list = new ArrayList<>();
        for (ObjectNode n : all) {
          JsonNode v = n;
          for (String part : prop.split("\\.")) {
            v = v.path(part);
          }
          String text = v.isMissingNode() ? "" : v.asString();
          if (like ? text.startsWith(value.replace("*", "")) : text.equalsIgnoreCase(value)) {
            list.add(n);
          }
        }
      } else if (filter.contains("(")) {
        // other filters: pass everything; the test reads what was asked from the request
      } else {
        return Answer.status(400, error(400, "BAD_REQUEST", "Invalid filter: " + filter).toString());
      }
    }
    int offset = s.q("offset") == null ? 0 : Integer.parseInt(s.q("offset"));
    int limit = s.q("limit") == null ? 25 : Integer.parseInt(s.q("limit"));
    if (limit > 200 || limit < 0 || offset < 0) {
      return Answer.status(400, error(400, "BAD_REQUEST", "limit must be 0 to 200").toString());
    }
    int made = s.path().endsWith("/sites/" + siteId + "/clients") ? synthetic : s.path().endsWith("/sites/" + siteId2 + "/clients") ? synthetic2 : 0;
    if (unused == null && made > 0) {
      int total = made;
      ArrayNode data = F.arrayNode();
      for (int i = offset; i < Math.min(total, offset + limit); i++) {
        data.add(syntheticClient(i));
      }
      ObjectNode o = F.objectNode();
      o.put("offset", offset).put("limit", limit).put("count", data.size()).put("totalCount", total);
      o.set("data", data);
      return Answer.json(o);
    }
    ArrayNode data = F.arrayNode();
    for (int i = offset; i < Math.min(list.size(), offset + limit); i++) {
      ObjectNode n = list.get(i);
      data.add(n.has("interfaces") || !n.has("_ports") ? n : stripPorts(n));
    }
    ObjectNode o = F.objectNode();
    o.put("offset", offset).put("limit", limit).put("count", data.size()).put("totalCount", list.size());
    o.set("data", data);
    return Answer.json(o);
  }

  private static ObjectNode stripPorts(ObjectNode n) {
    ObjectNode c = n.deepCopy();
    c.remove("_ports");
    return c;
  }

  private static Map<String, String> query(String raw) {
    Map<String, String> q = new LinkedHashMap<>();
    if (raw == null || raw.isEmpty()) {
      return q;
    }
    for (String part : raw.split("&")) {
      int eq = part.indexOf('=');
      q.put(
          URLDecoder.decode(eq < 0 ? part : part.substring(0, eq), StandardCharsets.UTF_8),
          URLDecoder.decode(eq < 0 ? "" : part.substring(eq + 1), StandardCharsets.UTF_8));
    }
    return q;
  }

  @Override
  public void close() {
    closed.set(true);
    synchronized (gate) {
      gate.notifyAll();
    }
    server.stop(0);
    threads.shutdownNow();
  }
}
