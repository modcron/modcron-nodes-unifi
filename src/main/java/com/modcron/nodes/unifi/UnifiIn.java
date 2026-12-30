// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.kit.CallFailed;
import com.modcron.kit.Page;
import com.modcron.kit.PollingTrigger;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.MemoryEstimate;
import com.modcron.node.MemoryLease;
import com.modcron.node.NodeError;
import com.modcron.node.NodeType;
import com.modcron.node.Problem;
import com.modcron.node.TriggerHost;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * UniFi In: clients or devices coming, going and changing, one Modcron message per event. Each
 * poll reads the whole list (up to a largest count) and compares it with the saved list; the saved
 * place is that list, kept as short entries keyed by an HMAC of the MAC address. It is saved after
 * a page of events was sent, with just those events applied, so a restart or an upgrade loses and
 * repeats nothing. The first start only learns what is there.
 */
@NodeType(
    id = "unifi-in",
    name = "UniFi In",
    category = "unifi",
    icon = "radar-2",
    description =
        "Watches the clients connected to a UniFi site, or its adopted devices, and sends one"
            + " Modcron message for each that joined, left or changed since the last look:"
            + " {event, kind, site, client or device, changedFields}. It looks every Poll"
            + " interval seconds by reading the whole list (the console has no way to push"
            + " events), up to Largest count, and compares it with the list it saved. A client"
            + " changes when its name, IP address, type, uplink device, access or connection time"
            + " changes; a device when its name, IP address, model, firmware or state does (a"
            + " changed device says its previous state). A left event carries only the id and the"
            + " name the node saw last: the console no longer lists a client that left. The first"
            + " start, and a start after Site or Filter was changed, only learns what is there and"
            + " sends nothing old. The saved list is kept in the node's context, as short entries"
            + " keyed by an HMAC of the MAC address with a key of the node's own (so it holds no"
            + " address, though it does hold names), at most Largest count of them; it is saved"
            + " after each page of events was sent and survives a restart and an upgrade, so"
            + " nothing is lost or sent twice. When the console cannot be reached, or answers"
            + " \"not now\", the node raises its alarm and keeps trying. It also keeps trying, more"
            + " slowly, when something needs a change (the account may not do this, no such site,"
            + " a setting). A refused API key can end the polling, and only at a Poll interval under"
            + " 150 seconds. The node then makes no more calls after 5 refusals with the same UniFi"
            + " console service settings, spread over at least 16 intervals and 331 seconds (the"
            + " last try comes after about 22 minutes at 60 seconds), and its alarm stays. When the"
            + " service is changed, it tries again and goes on by itself. At 150 seconds or more it"
            + " keeps trying at its interval, with its alarm on: it does not end its polling at all."
            + " More clients or"
            + " devices than Largest count is refused in words, never cut off."
            + Help.NOT_TRIED)
public class UnifiIn extends PollingTrigger<UnifiIn.Config> {

  static final String CLIENTS = "clients";
  static final String DEVICES = "devices";
  static final String JOINED = "joined";
  static final String LEFT = "left";
  static final String CHANGED = "changed";

  /** The most events one page sends, and the most it holds for a round. */
  static final int PAGE = 100;

  static final int HELD_PER_ROUND = 200;

  static final int DEFAULT_LARGEST = 1000;
  static final int MAX_LARGEST = 5000;
  static final int DEFAULT_SECONDS = 60;
  static final int MIN_SECONDS = 10;

  /** The properties compared, in the order their hashes are kept. */
  static final List<String> CLIENT_PROPERTIES =
      List.of("name", "ipAddress", "type", "uplinkDeviceId", "access.type", "access.authorized", "connectedAt");

  static final List<String> DEVICE_PROPERTIES =
      List.of("name", "ipAddress", "model", "firmwareVersion", "firmwareUpdatable", "state");

  public record Config(
      @Field(
              label = "Console",
              kind = FieldKind.SERVICE,
              serviceType = "unifi-console",
              required = true,
              help = Help.CONSOLE)
          String console,
      @Field(
              label = "Watch",
              kind = FieldKind.SELECT,
              options = {CLIENTS, DEVICES},
              defaultValue = "\"" + CLIENTS + "\"",
              required = true,
              help =
                  "What to watch. clients: the clients connected now (wired, wireless, VPN and"
                      + " guests); a client joins when it connects and leaves when it"
                      + " disconnects. devices: the adopted devices; one joins when it is adopted"
                      + " and leaves when it is removed, and a state change (ONLINE, OFFLINE,"
                      + " UPDATING …) is a change.")
          String watch,
      @Field(
              label = "Site",
              help =
                  "Optional. The site to watch: its name, id or internal reference (default)."
                      + " Empty watches every site of the console, all together within Largest"
                      + " count. Changing it starts the list afresh without sending anything.")
          String site,
      @Field(
              label = "Filter",
              help =
                  "Optional. The console's own filter, such as access.type.eq('GUEST') for guest"
                      + " clients or type.eq('WIRELESS'). Changing it starts the list afresh"
                      + " without sending anything.")
          String filter,
      @Field(
              label = "Events",
              kind = FieldKind.MULTISELECT,
              options = {JOINED, LEFT, CHANGED},
              defaultValue = "[\"joined\",\"left\",\"changed\"]",
              required = true,
              help =
                  "Which events to send. joined: new on the list. left: gone from it. changed: still"
                      + " there, but something it is compared on is different. An event not chosen"
                      + " is not sent, and not sent later either.")
          List<String> events,
      @Field(
              label = "Poll interval (seconds)",
              kind = FieldKind.NUMBER,
              defaultValue = "60",
              help =
                  "How often to look: 10 to 86400 seconds (60 unless set). Each look reads the whole"
                      + " list, 200 items to a request. A client that comes and goes between two"
                      + " looks is not seen.")
          Integer pollSeconds,
      @Field(
              label = "Largest count",
              kind = FieldKind.NUMBER,
              defaultValue = "1000",
              help =
                  "The most clients or devices watched (all sites together): 1 to 5000 (1000 unless"
                      + " set). The saved list takes about 150 bytes of the server's node context"
                      + " for each. When the console has more, the node says so in words and sends"
                      + " nothing until the count is raised or a Filter narrows the list.")
          Integer largestCount) {}

  private final Console.Holder console = new Console.Holder();

  @Override
  protected Duration interval(Config c) {
    int s = c.pollSeconds() == null ? DEFAULT_SECONDS : c.pollSeconds();
    return Duration.ofSeconds(Math.max(MIN_SECONDS, s));
  }

  @Override
  protected String serviceName(Config c) {
    return "UniFi";
  }

  @Override
  protected Trouble trouble(Throwable e) {
    if (e instanceof ConsoleError ce) {
      return ce.trouble();
    }
    // The nodes' own refusals (no such site, a service that cannot be used): the kit would take an
    // error it does not know for "not now". Only the class itself: its subclasses are the kit's.
    if (e.getClass() == NodeError.class) {
      return Trouble.OPERATOR_MUST_CHANGE;
    }
    return super.trouble(e);
  }

  /** The console service as it is now: what the next look signs in with. */
  UnifiConsole service(TriggerHost<Config> host) throws NodeError {
    String name = host.config().console();
    if (Support.blank(name)) {
      throw new NodeError("Choose the UniFi console service this node uses.");
    }
    return host.service(name, UnifiConsole.class);
  }

  /**
   * The whole service record: a changed API key, address or certificate is a reason to try again.
   * The kit keeps only a salted fingerprint of it.
   */
  @Override
  protected Record signsInWith(TriggerHost<Config> host) throws NodeError {
    return service(host);
  }

  @Override
  protected String credentialName(Config c) {
    return "API key";
  }

  /** The saved list holds names: the node log says only how much of it there is. */
  @Override
  protected String describe(JsonNode place) {
    if (place == null) {
      return "no saved list yet";
    }
    return "the saved list of " + place.path("s").size() + " entries";
  }

  @Override
  protected void stopping(TriggerHost<Config> host) {
    console.close();
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.blank(c.console())) {
      problems.add(Problem.error("console", "Choose a UniFi console service."));
    }
    String watch = Support.blank(c.watch()) ? CLIENTS : c.watch();
    if (!watch.equals(CLIENTS) && !watch.equals(DEVICES)) {
      problems.add(Problem.error("watch", "Choose clients or devices."));
    }
    if (c.events() == null || c.events().isEmpty()) {
      problems.add(Problem.error("events", "Choose at least one event."));
    } else {
      for (String e : c.events()) {
        if (!Set.of(JOINED, LEFT, CHANGED).contains(e)) {
          problems.add(Problem.error("events", "Unknown event '" + e + "': joined, left or changed."));
        }
      }
    }
    if (c.pollSeconds() != null && (c.pollSeconds() < MIN_SECONDS || c.pollSeconds() > 86_400)) {
      problems.add(Problem.error("pollSeconds", "Poll interval is " + MIN_SECONDS + " to 86400 seconds."));
    }
    if (c.largestCount() != null && (c.largestCount() < 1 || c.largestCount() > MAX_LARGEST)) {
      problems.add(Problem.error("largestCount", "Largest count is 1 to " + MAX_LARGEST + "."));
    }
    return problems;
  }

  /** One client or device as read now; {@code raw} only when it may become an event this round. */
  private record Seen(
      String key, String siteId, JsonNode raw, String hashes, String extra, String name, String id) {
    Snapshot.Entry entry() {
      return new Snapshot.Entry(id, siteId, hashes, extra, name);
    }
  }

  /** What a read found, and the sites it read. */
  private record Current(Map<String, Seen> byKey, Map<String, Console.Site> sites) {}

  @Override
  protected Page poll(Poll<Config> poll) throws Exception {
    Config c = poll.config();
    TriggerHost<Config> host = poll.host();
    boolean clients = !DEVICES.equals(c.watch());
    String kind = clients ? "client" : "device";
    List<String> props = clients ? CLIENT_PROPERTIES : DEVICE_PROPERTIES;
    int largest =
        c.largestCount() == null
            ? DEFAULT_LARGEST
            : Math.min(MAX_LARGEST, Math.max(1, c.largestCount()));
    Set<String> wanted = c.events() == null ? Set.of(JOINED, LEFT, CHANGED) : Set.copyOf(c.events());
    String config =
        Snapshot.shortHash(
            String.join(
                "|",
                kind,
                Support.blank(c.site()) ? "" : c.site().strip(),
                Support.blank(c.filter()) ? "" : c.filter().strip()));

    Console con = console.get(host, service(host), poll.waits());
    Snapshot old;
    try {
      old = Snapshot.read(poll.place(), config, kind);
    } catch (IllegalArgumentException e) {
      throw new ConsoleError(e.getMessage(), Trouble.OPERATOR_MUST_CHANGE, e);
    }

    try (MemoryLease lease =
        host.memory().reserve(MemoryEstimate.bytes(64L * 1024 + largest * 400L))) {
      Snapshot base = old == null ? Snapshot.empty(config, kind) : old;
      Current now = read(con, poll, c, clients, props, largest, base, old, wanted);
      if (old == null) {
        // The first look: learn what is there, send nothing old.
        Snapshot first = base.copy();
        for (Seen s : now.byKey().values()) {
          first.entries().put(s.key(), s.entry().text());
        }
        host.log()
            .info(
                "UniFi In learned "
                    + Support.count(first.size(), kind)
                    + " to watch; it sends only what happens from now on.");
        return Page.last(List.of(), first.toPlace());
      }

      Snapshot next = old.copy();
      List<Page.Item> items = new ArrayList<>();
      int deferred = 0;

      // Left: in the saved list, not in this look. Order: by key, so a repeat is the same.
      for (Map.Entry<String, String> e : old.entries().entrySet()) {
        if (now.byKey().containsKey(e.getKey())) {
          continue;
        }
        if (!wanted.contains(LEFT)) {
          next.entries().remove(e.getKey());
          continue;
        }
        if (items.size() >= PAGE) {
          deferred++;
          continue;
        }
        Snapshot.Entry was = readEntry(e.getValue());
        ObjectNode p = Support.F.objectNode();
        p.put("event", LEFT);
        p.put("kind", kind);
        Console.Site site = now.sites().get(was.siteId());
        p.set("site", site != null ? site.json() : Support.F.objectNode().put("id", was.siteId()));
        ObjectNode who = p.putObject(kind);
        who.put("id", was.id());
        who.put("name", was.name());
        if (!clients) {
          who.put("state", was.extra());
        }
        items.add(Page.Item.of(LEFT + ":" + e.getKey() + ":" + was.hashes(), p));
        next.entries().remove(e.getKey());
      }

      // Joined and changed, in the order the console listed them.
      for (Seen s : now.byKey().values()) {
        String saved = old.entries().get(s.key());
        boolean isNew = saved == null;
        Snapshot.Entry was = isNew ? null : readEntry(saved);
        if (!isNew && was.hashes().equals(s.hashes()) && was.name().equals(s.name())) {
          continue; // the same as before
        }
        String event = isNew ? JOINED : CHANGED;
        if (!wanted.contains(event)) {
          next.entries().put(s.key(), s.entry().text());
          continue;
        }
        if (s.raw() == null || items.size() >= PAGE) {
          deferred++;
          continue;
        }
        ObjectNode p = Support.F.objectNode();
        p.put("event", event);
        p.put("kind", kind);
        Console.Site site = now.sites().get(s.siteId());
        if (site != null) {
          p.set("site", site.json());
        }
        p.set(kind, s.raw());
        if (!isNew) {
          var fields = p.putArray("changedFields");
          Snapshot.changed(was.hashes(), s.hashes(), props).forEach(fields::add);
          if (!clients) {
            p.putObject("previous").put("state", was.extra());
          }
        }
        items.add(Page.Item.of(event + ":" + s.key() + ":" + s.hashes(), p));
        next.entries().put(s.key(), s.entry().text());
      }

      if (!items.isEmpty() || deferred > 0) {
        host.log()
            .info(
                "UniFi In: "
                    + Support.count(items.size(), "event")
                    + " to send"
                    + (deferred > 0 ? ", " + deferred + " more after them" : "")
                    + ".");
      }
      JsonNode place = next.toPlace();
      return deferred > 0 ? Page.more(items, place) : Page.last(items, place);
    }
  }

  private static Snapshot.Entry readEntry(String text) throws NodeError {
    try {
      return Snapshot.Entry.parse(text);
    } catch (IllegalArgumentException e) {
      throw new ConsoleError(
          "The saved list cannot be read. Reset the node to start afresh.", Trouble.OPERATOR_MUST_CHANGE, e);
    }
  }

  /**
   * Reads the whole watched list, refusing more than the largest count. The item itself is kept
   * only for the first PAGE that can become an event this round; the rest is reduced to its hashes.
   */
  private Current read(
      Console con,
      Poll<Config> poll,
      Config c,
      boolean clients,
      List<String> props,
      int largest,
      Snapshot snap,
      Snapshot old,
      Set<String> wanted)
      throws NodeError {
    List<Console.Site> sites;
    if (Support.blank(c.site())) {
      sites = con.sites(true);
    } else {
      sites = List.of(con.site(c.site()));
    }
    String filter = Support.blank(c.filter()) ? "" : c.filter().strip();
    Map<String, Console.Site> bySite = new LinkedHashMap<>();
    Map<String, Seen> byKey = new LinkedHashMap<>();
    int[] total = {0};
    int[] raws = {0};
    String what = clients ? "clients" : "devices";
    for (Console.Site site : sites) {
      poll.checkNotStopped();
      bySite.put(site.id(), site);
      int room = largest - total[0];
      if (room <= 0) {
        throw tooMany(what, largest);
      }
      Console.Read r =
          con.readAll(
              "/v1/sites/" + site.id() + "/" + what,
              filter,
              room,
              item -> {
                String identity = Support.str(item, "macAddress");
                if (identity.isEmpty()) {
                  identity = Support.str(item, "id");
                }
                String key = snap.keyOf(site.id(), identity);
                String hashes = Snapshot.hashes(item, props);
                String name = Support.str(item, "name");
                String saved = old == null ? null : old.entries().get(key);
                boolean event = false;
                if (old != null) {
                  if (saved == null) {
                    event = wanted.contains(JOINED);
                  } else {
                    try {
                      Snapshot.Entry was = Snapshot.Entry.parse(saved);
                      event =
                          wanted.contains(CHANGED)
                              && !(was.hashes().equals(hashes) && was.name().equals(name));
                    } catch (IllegalArgumentException unreadable) {
                      event = wanted.contains(CHANGED); // poll() says it in words
                    }
                  }
                }
                JsonNode raw = null;
                if (event && raws[0] < PAGE) {
                  raw = item;
                  raws[0]++;
                }
                byKey.put(
                    key,
                    new Seen(
                        key,
                        site.id(),
                        raw,
                        hashes,
                        clients ? "" : Support.str(item, "state"),
                        name,
                        Support.str(item, "id")));
                total[0]++;
              },
              true);
      if (r.truncated()) {
        throw tooMany(what, largest);
      }
    }
    return new Current(byKey, bySite);
  }

  private static ConsoleError tooMany(String what, int largest) {
    return new ConsoleError(
        "The console has more than "
            + largest
            + " "
            + what
            + " to watch. Nothing was sent, and the saved list is as it was. Raise Largest count (at most "
            + MAX_LARGEST
            + ") or narrow the list with a Filter or a Site.",
        Trouble.OPERATOR_MUST_CHANGE,
        null);
  }

  /** A call failure of the kind that needs a person is the kit's to tell apart. */
  static boolean outage(Throwable e) {
    return e instanceof CallFailed f && f.kind().outage();
  }
}
