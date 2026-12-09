// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What UniFi In saw at its last look: one short entry for each client or device, kept in node
 * context as the saved place. Entries are keyed by an HMAC of the site and the MAC address (or the
 * id when there is no MAC), with a key of the node's own, so the saved place holds no address. An
 * entry is {@code id;hashes;extra;name}: the console's id, a 4-character hash for each watched
 * property (to tell which changed), the one property worth saying aloud (a device's state) and the
 * name, so a "left" event can say who left.
 */
final class Snapshot {

  /** The format of the saved place; a newer one is refused, never guessed at. */
  static final int VERSION = 1;

  /** What one entry says when read. */
  record Entry(String id, String siteId, String hashes, String extra, String name) {
    static Entry parse(String text) {
      String[] p = text.split(";", 5);
      if (p.length < 5) {
        throw new IllegalArgumentException("a saved entry is not readable");
      }
      return new Entry(p[0], p[1], p[2], p[3], p[4]);
    }

    String text() {
      return id + ";" + siteId + ";" + hashes + ";" + extra + ";" + name;
    }
  }

  private final byte[] key;
  private final String config;
  private final String kind;
  private final Map<String, String> entries;

  Snapshot(byte[] key, String config, String kind, Map<String, String> entries) {
    this.key = key;
    this.config = config;
    this.kind = kind;
    this.entries = entries;
  }

  /** A snapshot with a new key of its own and nothing in it. */
  static Snapshot empty(String config, String kind) {
    byte[] k = new byte[32];
    new SecureRandom().nextBytes(k);
    return new Snapshot(k, config, kind, new TreeMap<>());
  }

  /**
   * Reads a saved place; null when there is none, or it is of another watch (another kind, site or
   * filter), so the caller starts afresh.
   *
   * @throws IllegalArgumentException in words when it is of a newer version or cannot be read
   */
  static Snapshot read(JsonNode place, String config, String kind) {
    if (place == null || !place.isObject()) {
      return null;
    }
    int v = place.path("v").asInt(0);
    if (v > VERSION) {
      throw new IllegalArgumentException(
          "The saved list was written by a newer version of this plugin (format "
              + v
              + "; this one reads "
              + VERSION
              + "). Install the newer version, or reset the node to start afresh.");
    }
    if (v < 1 || !place.path("k").isString() || !place.path("s").isObject()) {
      throw new IllegalArgumentException(
          "The saved list cannot be read. Reset the node to start afresh.");
    }
    if (!config.equals(place.path("c").asString()) || !kind.equals(place.path("kind").asString())) {
      return null;
    }
    byte[] k;
    try {
      k = Base64.getUrlDecoder().decode(place.path("k").asString());
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "The saved list cannot be read. Reset the node to start afresh.");
    }
    Map<String, String> m = new TreeMap<>();
    for (Map.Entry<String, JsonNode> e : place.path("s").properties()) {
      m.put(e.getKey(), e.getValue().asString());
    }
    return new Snapshot(k, config, kind, m);
  }

  JsonNode toPlace() {
    ObjectNode o = Support.F.objectNode();
    o.put("v", VERSION);
    o.put("kind", kind);
    o.put("c", config);
    o.put("k", Base64.getUrlEncoder().withoutPadding().encodeToString(key));
    ObjectNode s = o.putObject("s");
    entries.forEach(s::put);
    return o;
  }

  Map<String, String> entries() {
    return entries;
  }

  Snapshot copy() {
    return new Snapshot(key, config, kind, new TreeMap<>(entries));
  }

  int size() {
    return entries.size();
  }

  /** The entry key of one client or device: an HMAC of the site and its MAC address or id. */
  String keyOf(String siteId, String identity) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      byte[] h = mac.doFinal((siteId + "|" + identity.toLowerCase(java.util.Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(java.util.Arrays.copyOf(h, 16));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A short hash of a text: 4 characters. */
  static String shortHash(String text) {
    try {
      byte[] h = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(java.util.Arrays.copyOf(h, 3));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The 4-character hashes of the watched properties, one after the other. */
  static String hashes(JsonNode item, List<String> properties) {
    StringBuilder b = new StringBuilder();
    for (String p : properties) {
      b.append(shortHash(valueAt(item, p)));
    }
    return b.toString();
  }

  /** The watched properties whose hashes differ. */
  static List<String> changed(String before, String after, List<String> properties) {
    List<String> names = new ArrayList<>();
    for (int i = 0; i < properties.size(); i++) {
      int from = i * 4;
      if (before.length() < from + 4
          || after.length() < from + 4
          || !before.regionMatches(from, after, from, 4)) {
        names.add(properties.get(i));
      }
    }
    return names;
  }

  /** The text of a property at a dotted path ({@code access.type}); "" when there is none. */
  static String valueAt(JsonNode item, String property) {
    JsonNode n = item;
    for (String part : property.split("\\.")) {
      n = n.path(part);
    }
    return n.isMissingNode() || n.isNull() ? "" : n.isValueNode() ? n.asString() : n.toString();
  }
}
