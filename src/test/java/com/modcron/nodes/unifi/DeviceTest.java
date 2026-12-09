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

class DeviceTest {
  StandInConsole console;
  String officeAp;
  String switchId;

  @BeforeEach
  void start() throws Exception {
    console = StandInConsole.start();
    officeAp = console.devices.get(0).path("id").asString();
    switchId = console.devices.get(1).path("id").asString();
  }

  @AfterEach
  void stop() {
    console.close();
  }

  NodeHarness.Builder node(Map<String, ?> config) {
    return Rig.node(UnifiDevice.class, console, config);
  }

  @Test
  void getGivesTheDeviceAndItsLatestStatistics() {
    try (NodeHarness h = node(Map.of("device", "Office AP")).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("device").path("name").asString()).isEqualTo("Office AP");
      assertThat(r.path("device").path("interfaces").isObject()).isTrue();
      assertThat(r.path("statistics").path("uptimeSec").asLong()).isEqualTo(123456);
      assertThat(r.path("site").path("name").asString()).isEqualTo("Default");
    }
  }

  @Test
  void aDeviceIsFoundByIdByMacAddressAndByName() {
    for (String ref : List.of(officeAp, "02:00:00:00:00:0a", "02-00-00-00-00-0a", "Office AP")) {
      try (NodeHarness h = node(Map.of("device", ref, "statistics", false)).start()) {
        h.send("{}");
        JsonNode r = h.next("out").payload().path("unifi");
        assertThat(r.path("device").path("id").asString()).as(ref).isEqualTo(officeAp);
        assertThat(r.has("statistics")).isFalse();
      }
    }
  }

  @Test
  void theDeviceCanComeFromTheMessage() {
    try (NodeHarness h = node(Map.of("device", "{{payload.device}}", "statistics", false)).start()) {
      h.send("{\"device\":\"Rack Switch\"}");
      assertThat(h.next("out").payload().path("unifi").path("device").path("id").asString()).isEqualTo(switchId);
    }
  }

  @Test
  void aDeviceThatDoesNotExistIsNamedWithTheOnesThatDo() {
    for (String ref : List.of("Garage AP", "11111111-2222-3333-4444-555555555555")) {
      try (NodeHarness h = node(Map.of("device", ref)).start()) {
        h.send("{}");
        assertThat(h.nextError().error().what())
            .as(ref)
            .contains("There is no device '" + ref + "' in site Default")
            .contains("Office AP (02:00:00:00:00:0a, " + officeAp + ")")
            .contains("Rack Switch (02:00:00:00:00:0b, " + switchId + ")");
      }
    }
  }

  @Test
  void restartSendsOneRestartAndSaysDone() {
    try (NodeHarness h = node(Map.of("operation", "restart", "device", "Office AP")).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("done").asBoolean()).isTrue();
      assertThat(r.path("action").asString()).isEqualTo("RESTART");
      assertThat(console.changes()).hasSize(1);
      var sent = console.changes().getFirst();
      assertThat(sent.path()).isEqualTo("/proxy/network/integration/v1/sites/" + console.siteId + "/devices/" + officeAp + "/actions");
      assertThat(sent.json().path("action").asString()).isEqualTo("RESTART");
      assertThat(sent.headers().get("x-api-key")).isEqualTo(StandInConsole.KEY);
    }
  }

  @Test
  void aRestartWhoseAnswerIsLostIsNeverSentAgainAndSaysItMayHaveHappened() {
    console.script("POST", "/proxy/network/integration/v1/sites/" + console.siteId + "/devices/" + officeAp + "/actions", s -> StandInConsole.Answer.dropped());
    try (NodeHarness h = node(Map.of("operation", "restart", "device", "Office AP")).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what)
          .contains("may have been carried out")
          .contains("check the device Office AP before sending it again");
      assertThat(console.changes()).as("never sent twice").hasSize(1);
    }
  }

  @Test
  void aRestartAnswered503IsNeverSentAgainEither() {
    console.script("POST", "/proxy/network/integration/v1/sites/" + console.siteId + "/devices/" + officeAp + "/actions", s -> StandInConsole.Answer.status(503, "{\"message\":\"busy\"}"));
    try (NodeHarness h = node(Map.of("operation", "restart", "device", "Office AP")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("may have been carried out");
      assertThat(console.changes()).hasSize(1);
    }
  }

  @Test
  void aKeyThatMayNotRestartIsSaidInWords() {
    console.script("POST", "/proxy/network/integration/v1/sites/" + console.siteId + "/devices/" + officeAp + "/actions", s -> StandInConsole.Answer.status(403, StandInConsole.error(403, "FORBIDDEN", "Insufficient permissions").toString()));
    try (NodeHarness h = node(Map.of("operation", "restart", "device", "Office AP")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains("UniFi answered 403")
          .contains("may not do this")
          .contains("Insufficient permissions");
      assertThat(console.changes()).hasSize(1);
    }
  }

  @Test
  void simulatedItReadsTheDeviceAndSendsNothing() {
    try (NodeHarness h = node(Map.of("operation", "restart", "device", "Office AP")).simulating(true).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("simulated").asBoolean()).isTrue();
      assertThat(r.path("would").asString()).contains("restart the device Office AP").contains("02:00:00:00:00:0a");
      assertThat(r.has("done")).isFalse();
      assertThat(console.changes()).isEmpty();
      assertThat(console.seen).isNotEmpty();
    }
  }

  @Test
  void simulatedGetReadsAsUsual() {
    try (NodeHarness h = node(Map.of("device", "Office AP")).simulating(true).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("unifi").path("statistics").path("uptimeSec").asLong()).isEqualTo(123456);
    }
  }

  @Test
  void aPortIsPowerCycled() {
    try (NodeHarness h = node(Map.of("operation", "power-cycle port", "device", "Rack Switch", "port", "3")).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("done").asBoolean()).isTrue();
      assertThat(r.path("port").asInt()).isEqualTo(3);
      var sent = console.changes().getFirst();
      assertThat(sent.path()).endsWith("/devices/" + switchId + "/interfaces/ports/3/actions");
      assertThat(sent.json().path("action").asString()).isEqualTo("POWER_CYCLE");
    }
  }

  @Test
  void aPortThatIsNotThereOrHasNoPoeIsRefusedNamingThosePoeCan() {
    for (String port : List.of("99", "6")) {
      try (NodeHarness h = node(Map.of("operation", "power-cycle port", "device", "Rack Switch", "port", port)).start()) {
        h.send("{}");
        String what = h.nextError().error().what();
        assertThat(what).as(port).contains("Rack Switch");
        assertThat(what).as(port).satisfiesAnyOf(
            w -> assertThat(w).contains("has no port 99; its PoE ports are 1, 2, 3, 4"),
            w -> assertThat(w).contains("Port 6 of Rack Switch does not supply PoE"));
        assertThat(console.changes()).isEmpty();
      }
    }
  }

  @Test
  void anAccessPointHasNoPorts() {
    try (NodeHarness h = node(Map.of("operation", "power-cycle port", "device", "Office AP", "port", "1")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("has no ports (it is not a switch)");
    }
  }

  @Test
  void aPortThatIsNotANumberIsSaid() {
    try (NodeHarness h = node(Map.of("operation", "power-cycle port", "device", "Rack Switch", "port", "{{payload.p}}")).start()) {
      h.send("{\"p\":\"three\"}");
      assertThat(h.nextError().error().what()).contains("The port must be a whole number, not 'three'");
    }
  }

  @Test
  void theDraftChecksWhatItCanWithoutTheConsole() {
    var c = Configs.build(UnifiDevice.Config.class, Map.of("console", "c", "operation", "power-cycle port", "device", "", "port", ""));
    List<Problem> p = new UnifiDevice().validate(c, null);
    assertThat(p).extracting(Problem::field).contains("device", "port");
  }
}
