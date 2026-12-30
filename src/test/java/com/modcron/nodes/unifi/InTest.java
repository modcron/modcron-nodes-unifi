// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.PollingTrigger;
import com.modcron.node.Context;
import com.modcron.node.Message;
import com.modcron.node.NodeType;
import com.modcron.node.TriggerHost;
import com.modcron.testing.NodeHarness;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

class InTest {
  static final Duration TICK = Duration.ofSeconds(60);
  StandInConsole console;

  @BeforeEach
  void start() throws Exception {
    console = StandInConsole.start();
  }

  @AfterEach
  void stop() {
    console.close();
  }

  NodeHarness.Builder in(Map<String, ?> config) {
    return Rig.node(Rig.TestIn.class, console, config);
  }

  void add(int n) {
    for (int i = 0; i < n; i++) {
      console.clients.add(console.client(String.format("aa:bb:cc:00:%02x:%02x", i / 256, i % 256), "client-" + i, "10.0." + (i / 250) + "." + (i % 250 + 1)));
    }
  }

  static List<Message> events(NodeHarness h) {
    h.awaitHandled(0);
    return h.received("out");
  }

  static JsonNode place(NodeHarness h) {
    return h.context(Context.Level.NODE).get(PollingTrigger.PLACE_KEY);
  }

  @Test
  void theFirstStartSendsNothingOldAndLearnsWhatIsThere() {
    add(5);
    try (NodeHarness h = Rounds.started(in(Map.of()))) {
      assertThat(events(h)).isEmpty();
      assertThat(place(h).path("s").size()).isEqualTo(5);
      assertThat(h.log()).anyMatch(l -> l.contains("UniFi In learned 5 client to watch") || l.contains("learned 5 clients"));
    }
  }

  @Test
  void aClientThatJoinsLeavesAndChangesIsToldOnceEach() {
    add(3);
    try (NodeHarness h = Rounds.started(in(Map.of()))) {
      console.clients.add(console.client("11:22:33:44:55:66", "Phone", "10.0.9.9"));
      String goneName = console.clients.removeFirst().path("name").asString(); // client-0 leaves
      ((tools.jackson.databind.node.ObjectNode) console.clients.get(0)).put("ipAddress", "10.0.7.7"); // client-1 moves
      Rounds.advance(h, TICK);
      List<Message> got = events(h);
      assertThat(got).hasSize(3);
      Map<String, JsonNode> by = new HashMap<>();
      got.forEach(m -> by.put(m.payload().path("event").asString(), m.payload()));
      JsonNode joined = by.get("joined");
      assertThat(joined.path("kind").asString()).isEqualTo("client");
      assertThat(joined.path("site").path("name").asString()).isEqualTo("Default");
      assertThat(joined.path("client").path("name").asString()).isEqualTo("Phone");
      assertThat(joined.path("client").path("macAddress").asString()).isEqualTo("11:22:33:44:55:66");
      JsonNode left = by.get("left");
      assertThat(left.path("client").path("name").asString()).isEqualTo(goneName);
      assertThat(left.path("client").has("id")).isTrue();
      assertThat(left.path("client").has("macAddress")).as("the saved list holds no address").isFalse();
      assertThat(left.path("site").path("id").asString()).isEqualTo(console.siteId);
      JsonNode changed = by.get("changed");
      assertThat(changed.path("client").path("ipAddress").asString()).isEqualTo("10.0.7.7");
      assertThat(changed.path("changedFields")).extracting(JsonNode::asString).containsExactly("ipAddress");
      // and nothing more, however long it looks again
      Rounds.advance(h, TICK);
      Rounds.advance(h, TICK);
      assertThat(events(h)).hasSize(3);
    }
  }

  @Test
  void theSavedListHoldsNoMacAddressNoIpAddressAndKeysThatAreHmacs() {
    add(4);
    try (NodeHarness h = Rounds.started(in(Map.of()))) {
      String saved = place(h).toString();
      assertThat(saved).doesNotContain("aa:bb:cc").doesNotContain("10.0.0.");
      assertThat(place(h).path("v").asInt()).isEqualTo(1);
      place(h).path("s").propertyNames().forEach(k -> assertThat(k).hasSize(22));
      assertThat(h.log().toString()).doesNotContain("aa:bb:cc");
    }
  }

  @Test
  void aRestartRepeatsNothingAndTellsWhatHappenedWhileItWasStopped() {
    add(3);
    try (NodeHarness h = Rounds.started(in(Map.of()))) {
      console.clients.add(console.client("11:22:33:44:55:66", "Phone", "10.0.9.9"));
      Rounds.advance(h, TICK);
      assertThat(events(h)).hasSize(1);
      h.restart(); // as a server restart or an upgrade does: node context stays
      Rounds.quiet();
      assertThat(events(h)).as("nothing sent again at start").hasSize(1);
      console.clients.add(console.client("11:22:33:44:55:77", "Tablet", "10.0.9.10"));
      Rounds.advance(h, TICK);
      List<Message> got = events(h);
      assertThat(got).hasSize(2);
      assertThat(got.get(1).payload().path("client").path("name").asString()).isEqualTo("Tablet");
    }
  }

  @Test
  void onlyTheChosenEventsAreSentAndTheOthersAreNotSentLater() {
    add(3);
    try (NodeHarness h = Rounds.started(in(Map.of("events", List.of("joined"))))) {
      console.clients.add(console.client("11:22:33:44:55:66", "Phone", "10.0.9.9"));
      console.clients.removeFirst();
      ((tools.jackson.databind.node.ObjectNode) console.clients.get(0)).put("name", "renamed");
      Rounds.advance(h, TICK);
      Rounds.advance(h, TICK);
      List<Message> got = events(h);
      assertThat(got).hasSize(1);
      assertThat(got.getFirst().payload().path("event").asString()).isEqualTo("joined");
    }
  }

  @Test
  void aBurstIsSentInPagesOfAHundredEachOnceAndInTheEnd() {
    add(2);
    try (NodeHarness h = Rounds.started(in(Map.of()))) {
      for (int i = 0; i < 250; i++) {
        console.clients.add(console.client(String.format("de:ad:00:00:%02x:%02x", i / 256, i % 256), "new-" + i, "10.1.0." + (i % 250 + 1)));
      }
      Rounds.advance(h, TICK);
      List<Message> got = events(h);
      assertThat(got).hasSize(250);
      assertThat(got.stream().map(m -> m.payload().path("client").path("name").asString()).distinct()).hasSize(250);
      assertThat(place(h).path("s").size()).isEqualTo(252);
      Rounds.advance(h, TICK);
      assertThat(events(h)).hasSize(250);
    }
  }

  @Test
  void moreThanTheLargestCountIsRefusedInWordsAndNothingIsCutOff() {
    add(5);
    try (NodeHarness h = Rounds.started(in(Map.of("largestCount", 3)))) {
      assertThat(events(h)).isEmpty();
      assertThat(place(h)).isNull();
      assertThat(String.join("\n", h.log())).contains("more than 3 clients to watch").contains("Raise Largest count");
    }
  }

  @Test
  void aDevicesStateChangeSaysWhatItWas() {
    try (NodeHarness h = Rounds.started(in(Map.of("watch", "devices")))) {
      assertThat(events(h)).isEmpty();
      ((tools.jackson.databind.node.ObjectNode) console.devices.get(0)).put("state", "OFFLINE");
      Rounds.advance(h, TICK);
      JsonNode p = events(h).getFirst().payload();
      assertThat(p.path("event").asString()).isEqualTo("changed");
      assertThat(p.path("kind").asString()).isEqualTo("device");
      assertThat(p.path("device").path("name").asString()).isEqualTo("Office AP");
      assertThat(p.path("device").path("state").asString()).isEqualTo("OFFLINE");
      assertThat(p.path("previous").path("state").asString()).isEqualTo("ONLINE");
      assertThat(p.path("changedFields")).extracting(JsonNode::asString).containsExactly("state");
      console.devices.removeLast();
      Rounds.advance(h, TICK);
      JsonNode left = events(h).get(1).payload();
      assertThat(left.path("event").asString()).isEqualTo("left");
      assertThat(left.path("device").path("name").asString()).isEqualTo("Rack Switch");
      assertThat(left.path("device").path("state").asString()).isEqualTo("ONLINE");
    }
  }

  @Test
  void everySiteIsWatchedWhenNoneIsNamedAndALeftEventNamesItsSite() {
    console.withSecondSite();
    console.clients.add(console.client("aa:00:00:00:00:01", "in-default", "10.0.0.1"));
    console.clients2.add(console.client("aa:00:00:00:00:01", "same-mac-in-branch", "10.8.0.1"));
    try (NodeHarness h = Rounds.started(in(Map.of()))) {
      assertThat(place(h).path("s").size()).as("the same MAC in two sites is two clients").isEqualTo(2);
      console.clients2.clear();
      Rounds.advance(h, TICK);
      JsonNode p = events(h).getFirst().payload();
      assertThat(p.path("event").asString()).isEqualTo("left");
      assertThat(p.path("site").path("name").asString()).isEqualTo("Branch");
      assertThat(p.path("client").path("name").asString()).isEqualTo("same-mac-in-branch");
    }
  }

  @Test
  void aFilterNarrowsTheWatch() {
    add(2);
    console.clients.add(console.guest("de:ad:be:ef:00:01", "visitor", "10.9.9.9", false));
    try (NodeHarness h = Rounds.started(in(Map.of("filter", "access.type.eq('GUEST')")))) {
      assertThat(place(h).path("s").size()).isEqualTo(1);
      assertThat(console.gets("/v1/sites/" + console.siteId + "/clients").getFirst().q("filter")).isEqualTo("access.type.eq('GUEST')");
    }
  }

  @Test
  void aWrongKeyRaisesTheAlarmAtOnceAndSendsNothing() {
    add(2);
    console.useKey("another");
    try (NodeHarness h = Rounds.started(in(Map.of()))) {
      assertThat(h.alarm()).isNotNull();
      assertThat(String.join("\n", h.log())).contains("UniFi answered 401");
      assertThat(events(h)).isEmpty();
      console.useKey(StandInConsole.KEY);
      Rounds.advance(h, TICK);
      Rounds.quiet();
      assertThat(h.alarm()).as("cleared by a look that works").isNull();
      assertThat(place(h).path("s").size()).isEqualTo(2);
    }
  }

  @Test
  void aConsoleThatCannotBeReachedRaisesTheAlarmAndTheEventIsSentOnceWhenItIsBack() {
    add(2);
    try (NodeHarness h = Rounds.started(in(Map.of()))) {
      console.script("GET", "*", s -> StandInConsole.Answer.status(503, "{\"message\":\"restarting\"}"));
      console.clients.add(console.client("11:22:33:44:55:66", "Phone", "10.0.9.9"));
      Rounds.advance(h, TICK);
      assertThat(h.alarm()).isNotNull();
      assertThat(events(h)).isEmpty();
      console.clearScripts();
      for (int i = 0; i < 6 && events(h).isEmpty(); i++) {
        Rounds.advance(h, Duration.ofMinutes(16));
      }
      assertThat(events(h)).hasSize(1);
      assertThat(h.alarm()).isNull();
      Rounds.advance(h, TICK);
      assertThat(events(h)).hasSize(1);
    }
  }

  /** What the alarm starts with says which kind of trouble the look was taken for. */
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "no such site,         Polling UniFi needs a change by an operator",
    "forbidden,            Polling UniFi needs a change by an operator",
    "more than the count,  Polling UniFi needs a change by an operator",
    "bad address setting,  Polling UniFi needs a change by an operator",
    "wrong certificate,    Has not reached UniFi",
    "not a UniFi list,     No usable answer from UniFi",
  })
  void troubleIsSortedByWhoCanEndItAndPollingGoesOn(String way, String alarm) {
    add(2);
    Map<String, Object> config = new HashMap<>();
    NodeHarness.Builder node;
    switch (way) {
      case "no such site" -> config.put("site", "Nowhere");
      case "forbidden" -> console.script("GET", "*", s -> StandInConsole.Answer.status(403, "{}"));
      case "more than the count" -> config.put("largestCount", 1);
      case "not a UniFi list" -> console.script("GET", "*", s -> StandInConsole.Answer.status(200, "{\"hello\":1}"));
      default -> {}
    }
    node = switch (way) {
      case "wrong certificate" -> Rig.node(Rig.TestIn.class, console, config)
          .service("console", new UnifiConsole(console.url(), StandInConsole.KEY, "ab".repeat(32)));
      // http is refused: the node must still start, and say so in its alarm
      case "bad address setting" -> Rig.node(Rig.TestIn.class, console, config)
          .service("console", new UnifiConsole("http://127.0.0.1:1", StandInConsole.KEY, ""));
      default -> in(config);
    };
    try (NodeHarness h = Rounds.started(node)) {
      assertThat(h.alarm().text()).startsWith(alarm);
      for (int i = 0; i < 8; i++) {
        Rounds.advance(h, Duration.ofMinutes(16));
      }
      assertThat(h.alarm().text()).startsWith(alarm);
      assertThat(h.report().crashes()).isZero();
    }
  }

  /**
   * UniFi In that finds this saved list at its first look: the harness gives the node context as a
   * copy, so a test cannot write one into it.
   */
  @NodeType(id = "unifi-in-saved-list", name = "UniFi In", category = "unifi")
  public static class SavedListIn extends Rig.TestIn {
    static volatile JsonNode saved;

    @Override
    protected JsonNode upgradePlace(Context node) {
      return saved;
    }
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({"of a newer version", "with an entry that cannot be read"})
  void aSavedListThatCannotBeReadNeedsAnOperator(String way) {
    add(2);
    Snapshot list = Snapshot.empty(Snapshot.shortHash("client||"), "client");
    list.entries().put("gone", "x"); // not on the console, so the look reads it to say it left
    var saved = (tools.jackson.databind.node.ObjectNode) list.toPlace();
    if (way.equals("of a newer version")) {
      saved.put("v", 2);
    }
    SavedListIn.saved = saved;
    try (NodeHarness h = Rounds.started(Rig.node(SavedListIn.class, console, Map.of()))) {
      assertThat(h.alarm().text())
          .startsWith("Polling UniFi needs a change by an operator")
          .contains(way.equals("of a newer version") ? "newer version" : "cannot be read");
    }
  }

  /**
   * UniFi In whose service record a test changes, as a person does in Settings › Services (the
   * harness's services are fixed once it has started).
   */
  @NodeType(id = "unifi-in-changed-service", name = "UniFi In", category = "unifi")
  public static class ChangedServiceIn extends Rig.TestIn {
    static volatile UnifiConsole service;

    @Override
    UnifiConsole service(TriggerHost<Config> host) {
      return service;
    }
  }

  NodeHarness startChanged(int pollSeconds) {
    ChangedServiceIn.service = withKey("a-wrong-key");
    return Rounds.started(Rig.node(ChangedServiceIn.class, console, Map.of("pollSeconds", pollSeconds)));
  }

  UnifiConsole withKey(String key) {
    return new UnifiConsole(console.url(), key, console.fingerprint);
  }

  static void ticks(NodeHarness h, int n, Duration tick) {
    for (int i = 0; i < n; i++) {
      Rounds.advance(h, tick);
    }
  }

  long callsWith(String key) {
    return console.seen.stream().filter(s -> key.equals(s.headers().get("x-api-key"))).count();
  }

  /** The released versions before kept trying this long (engine restarts); no update stops sooner. */
  @Test
  void aRefusedKeyIsTriedFiveTimesOverTheOldSpanThenNoMoreWhileItIsTheSame() {
    add(2);
    try (NodeHarness h = startChanged(60)) {
      ticks(h, 20, TICK); // 20 minutes after the first refusal: the old span, 21 min 31 s, is not over
      assertThat(callsWith("a-wrong-key")).isEqualTo(4);
      assertThat(h.alarm().text()).startsWith("UniFi refused the sign-in: check the API key in Settings › Services");
      ticks(h, 5, TICK);
      assertThat(callsWith("a-wrong-key")).isEqualTo(5);
      assertThat(h.alarm().text())
          .startsWith(
              "UniFi refused the sign-in 5 times. Correct the API key in Settings › Services; the"
                  + " trigger then goes on by itself. If it is right, reset the node.");
      ticks(h, 30, TICK);
      assertThat(callsWith("a-wrong-key")).isEqualTo(5);
      assertThat(h.report().crashes()).isZero();
    }
  }

  @Test
  void aCorrectedKeyStartsItAgainAndWhatCameMeanwhileIsSentOnce() {
    add(2);
    ChangedServiceIn.service = withKey(StandInConsole.KEY);
    try (NodeHarness h = Rounds.started(Rig.node(ChangedServiceIn.class, console, Map.of()))) {
      ChangedServiceIn.service = withKey("a-wrong-key");
      console.clients.add(console.client("11:22:33:44:55:66", "Phone", "10.0.9.9"));
      ticks(h, 30, TICK);
      assertThat(callsWith("a-wrong-key")).isEqualTo(5);
      assertThat(events(h)).isEmpty();
      ChangedServiceIn.service = withKey(StandInConsole.KEY);
      ticks(h, 1, TICK);
      assertThat(events(h)).hasSize(1);
      assertThat(h.alarm()).isNull();
      assertThat(callsWith("a-wrong-key")).as("no call with the old key after the correction").isEqualTo(5);
      ticks(h, 2, TICK);
      assertThat(events(h)).hasSize(1);
    }
  }

  @Test
  void aNewKeyThatIsWrongTooGetsFiveTriesOfItsOwn() {
    try (NodeHarness h = startChanged(60)) {
      ticks(h, 30, TICK);
      ChangedServiceIn.service = withKey("another-wrong-key");
      ticks(h, 30, TICK);
      assertThat(callsWith("a-wrong-key")).isEqualTo(5);
      assertThat(callsWith("another-wrong-key")).isEqualTo(5);
      assertThat(h.alarm().text()).startsWith("UniFi refused the sign-in 5 times.");
    }
  }

  /** From 150 s on the released versions never stopped. */
  @Test
  void atAHundredAndFiftySecondsARefusedKeyIsTriedForEver() {
    try (NodeHarness h = startChanged(150)) {
      ticks(h, 20, Duration.ofSeconds(150));
      assertThat(callsWith("a-wrong-key")).isEqualTo(21);
      assertThat(h.alarm().text()).startsWith("The sign-in at UniFi is still being refused");
    }
  }

  /** Modcron cuts an alarm at 200 characters: what to do stands within them. */
  @Test
  void whatToDoAboutAStoppedTriggerStandsWithinTheAlarmsTwoHundredCharacters() {
    try (NodeHarness h = startChanged(10)) {
      ticks(h, 60, Duration.ofSeconds(10));
      String text = h.alarm().text();
      assertThat(text.substring(0, Math.min(200, text.length()))).contains("Correct the API key").contains("reset the node.");
    }
  }

  @Test
  void aSavedListOfANewerVersionIsRefusedInWordsNotGuessedAt() {
    var place = StandInConsole.F.objectNode().put("v", 2).put("kind", "client").put("c", "x").put("k", "AAAA");
    place.putObject("s");
    assertThat(org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> Snapshot.read(place, "x", "client")).getMessage())
        .contains("newer version of this plugin")
        .contains("reset the node");
  }

  @Test
  void aSavedListOfAnotherWatchStartsAfresh() {
    Snapshot s = Snapshot.empty("watch-a", "client");
    s.entries().put(s.keyOf("site", "aa:bb"), new Snapshot.Entry("id", "site", "AAAA", "", "n").text());
    assertThat(Snapshot.read(s.toPlace(), "watch-a", "client")).isNotNull();
    assertThat(Snapshot.read(s.toPlace(), "watch-b", "client")).isNull();
    assertThat(Snapshot.read(s.toPlace(), "watch-a", "device")).isNull();
    assertThat(Snapshot.read(null, "watch-a", "client")).isNull();
  }

  @Test
  void aSavedListOfThisVersionStillReads() {
    // The format of version 1, as written by the first release: it must read for good.
    String saved =
        "{\"v\":1,\"kind\":\"client\",\"c\":\"abcd\",\"k\":\"AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8\","
            + "\"s\":{\"x1x1x1x1x1x1x1x1x1x1x1\":\"11111111-1111-1111-1111-111111111111;22222222-2222-2222-2222-222222222222;AbCdEfGhIjKlMnOpQrStUvWx;;Ada's phone\"}}";
    Snapshot s = Snapshot.read(StandInConsole.JSON.readTree(saved), "abcd", "client");
    assertThat(s).isNotNull();
    Snapshot.Entry e = Snapshot.Entry.parse(s.entries().get("x1x1x1x1x1x1x1x1x1x1x1"));
    assertThat(e.name()).isEqualTo("Ada's phone");
    assertThat(e.siteId()).isEqualTo("22222222-2222-2222-2222-222222222222");
  }

  @Test
  void theDraftChecksWhatItCan() {
    var c = com.modcron.node.Configs.build(UnifiIn.Config.class, Map.of("console", "", "pollSeconds", 2, "largestCount", 9000, "events", List.of()));
    var p = new UnifiIn().validate(c, null);
    assertThat(p).extracting(com.modcron.node.Problem::field).contains("console", "pollSeconds", "largestCount", "events");
  }
}
