// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Configs;
import com.modcron.node.Problem;
import com.modcron.testing.NodeHarness;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ClientTest {
  StandInConsole console;
  String laptop;
  String visitor;

  @BeforeEach
  void start() throws Exception {
    console = StandInConsole.start();
    console.clients.add(console.client("aa:bb:cc:00:00:01", "Ada's laptop", "10.0.0.11"));
    console.clients.add(console.guest("de:ad:be:ef:00:01", "visitor", "10.9.9.9", false));
    laptop = console.clients.get(0).path("id").asString();
    visitor = console.clients.get(1).path("id").asString();
  }

  @AfterEach
  void stop() {
    console.close();
  }

  NodeHarness.Builder node(Map<String, ?> config) {
    return Rig.node(UnifiClient.class, console, config);
  }

  String actionsPath() {
    return "/proxy/network/integration/v1/sites/" + console.siteId + "/clients/" + visitor + "/actions";
  }

  @Test
  void aClientIsFoundByIdMacAndIpAndItsDetailsGiven() {
    for (String ref : List.of(laptop, "AA:BB:CC:00:00:01", "10.0.0.11")) {
      try (NodeHarness h = node(Map.of("client", ref)).start()) {
        h.send("{}");
        JsonNode c = h.next("out").payload().path("unifi").path("client");
        assertThat(c.path("id").asString()).as(ref).isEqualTo(laptop);
        assertThat(c.path("name").asString()).isEqualTo("Ada's laptop");
      }
    }
  }

  @Test
  void aClientThatIsNotConnectedIsSaidToBeNotListed() {
    for (String ref : List.of("aa:bb:cc:99:99:99", "10.1.1.1", "11111111-2222-3333-4444-555555555555")) {
      try (NodeHarness h = node(Map.of("client", ref)).start()) {
        h.send("{}");
        assertThat(h.nextError().error().what())
            .as(ref)
            .contains("There is no connected client '" + ref + "'")
            .contains("only while it is connected");
      }
    }
  }

  @Test
  void aTextThatIsNoAddressIsSaid() {
    try (NodeHarness h = node(Map.of("client", "Ada's laptop")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("Give the client's id, MAC address or IP address");
    }
  }

  @Test
  void aGuestIsAuthorizedWithItsLimits() {
    try (NodeHarness h =
        node(
                Map.of(
                    "operation", "authorize guest", "client", "de:ad:be:ef:00:01",
                    "timeLimitMinutes", "30", "dataLimitMb", "500",
                    "downloadLimitKbps", "5000", "uploadLimitKbps", "{{payload.up}}"))
            .start()) {
      h.send("{\"up\":1000}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("done").asBoolean()).isTrue();
      assertThat(r.path("grantedAuthorization").path("authorizationMethod").asString()).isEqualTo("API");
      assertThat(console.changes()).hasSize(1);
      JsonNode b = console.changes().getFirst().json();
      assertThat(console.changes().getFirst().path()).isEqualTo(actionsPath());
      assertThat(b.path("action").asString()).isEqualTo("AUTHORIZE_GUEST_ACCESS");
      assertThat(b.path("timeLimitMinutes").asLong()).isEqualTo(30);
      assertThat(b.path("dataUsageLimitMBytes").asLong()).isEqualTo(500);
      assertThat(b.path("rxRateLimitKbps").asLong()).isEqualTo(5000);
      assertThat(b.path("txRateLimitKbps").asLong()).isEqualTo(1000);
    }
  }

  @Test
  void aGuestWithNoLimitsGetsTheSitesDefaults() {
    try (NodeHarness h = node(Map.of("operation", "authorize guest", "client", visitor)).start()) {
      h.send("{}");
      h.next("out");
      JsonNode b = console.changes().getFirst().json();
      assertThat(b.size()).as("only the action").isEqualTo(1);
    }
  }

  @Test
  void aGuestIsUnauthorized() {
    try (NodeHarness h = node(Map.of("operation", "unauthorize guest", "client", visitor)).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("done").asBoolean()).isTrue();
      assertThat(r.path("revokedAuthorization").path("authorizationMethod").asString()).isEqualTo("API");
      assertThat(console.changes().getFirst().json().path("action").asString()).isEqualTo("UNAUTHORIZE_GUEST_ACCESS");
    }
  }

  @Test
  void anOrdinaryClientCannotBeAuthorizedAndTheApiHasNoWayToBlockIt() {
    try (NodeHarness h = node(Map.of("operation", "unauthorize guest", "client", laptop)).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains("is not a guest")
          .contains("official UniFi API has no way to block or disconnect other clients");
      assertThat(console.changes()).isEmpty();
    }
  }

  @Test
  void anAuthorizationWhoseAnswerIsLostIsNeverSentAgain() {
    console.script("POST", actionsPath(), s -> StandInConsole.Answer.dropped());
    try (NodeHarness h = node(Map.of("operation", "authorize guest", "client", visitor)).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains("may have been carried out")
          .contains("check the client visitor before sending it again");
      assertThat(console.changes()).hasSize(1);
    }
  }

  @Test
  void anAnswerThatCannotBeReadAfterTheSendSaysItMayHaveHappened() {
    console.script("POST", actionsPath(), s -> StandInConsole.Answer.json("this is not json"));
    try (NodeHarness h = node(Map.of("operation", "authorize guest", "client", visitor)).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains("answer could not be read")
          .contains("may have been carried out")
          .contains("never sent twice");
      assertThat(console.changes()).hasSize(1);
    }
  }

  @Test
  void simulatedItReadsTheClientAndSendsNothing() {
    try (NodeHarness h =
        node(Map.of("operation", "authorize guest", "client", visitor, "timeLimitMinutes", "45"))
            .simulating(true)
            .start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("simulated").asBoolean()).isTrue();
      assertThat(r.path("would").asString()).contains("authorize the client visitor").contains("45 minutes");
      assertThat(console.changes()).isEmpty();
    }
  }

  @Test
  void aLimitOutOfRangeIsRefusedBeforeAnythingIsSent() {
    try (NodeHarness h = node(Map.of("operation", "authorize guest", "client", visitor, "downloadLimitKbps", "{{payload.rate}}")).start()) {
      h.send("{\"rate\":1}");
      assertThat(h.nextError().error().what()).contains("The download limit is 2 to 100000, not 1");
      assertThat(console.changes()).isEmpty();
    }
  }

  @Test
  void theDraftChecksLimitsAndWarnsWhenOutsideInputPicksTheClient() {
    var c = Configs.build(UnifiClient.Config.class, Map.of("console", "c", "operation", "authorize guest", "client", "x", "timeLimitMinutes", "0", "dataLimitMb", "many"));
    List<Problem> p = new UnifiClient().validate(c, null);
    assertThat(p).extracting(Problem::field).contains("timeLimitMinutes", "dataLimitMb");
  }
}
