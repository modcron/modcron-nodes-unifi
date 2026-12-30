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

class CallTest {
  StandInConsole console;

  @BeforeEach
  void start() throws Exception {
    console = StandInConsole.start();
  }

  @AfterEach
  void stop() {
    console.close();
  }

  NodeHarness.Builder node(Map<String, ?> config) {
    return Rig.node(UnifiCall.class, console, config);
  }

  @Test
  void aGetReadsAnyOfficialPath() {
    try (NodeHarness h = node(Map.of("path", "/v1/info")).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("method").asString()).isEqualTo("GET");
      assertThat(r.path("status").asInt()).isEqualTo(200);
      assertThat(r.path("body").path("applicationVersion").asString()).isEqualTo("11.1.61");
    }
  }

  @Test
  void thePathMayHoldMessageValuesAndTheQueryIsSent() {
    try (NodeHarness h =
        node(Map.of("path", "/v1/sites/{{payload.site}}/devices", "query", Map.of("limit", "1", "offset", "{{payload.offset}}"))).start()) {
      h.send("{\"site\":\"" + console.siteId + "\",\"offset\":1}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("body").path("data").get(0).path("name").asString()).isEqualTo("Rack Switch");
      assertThat(r.path("body").path("totalCount").asInt()).isEqualTo(2);
    }
  }

  /** An answer of exactly this many bytes: one JSON object holding one text. */
  private void answerOf(long bytes) {
    String body = "{\"x\":\"" + "a".repeat((int) bytes - 8) + "\"}";
    console.clearScripts();
    console.script("GET", "*", s -> StandInConsole.Answer.status(200, body));
  }

  @Test
  void anAnswerOver60MbIsRefusedInWordsAndASmallerOneIsRead() {
    answerOf((60L << 20) + 1);
    try (NodeHarness h = node(Map.of("path", "/v1/info")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("larger than");
      answerOf(11 << 20);
      h.send("{}");
      assertThat(h.next("out").payload().path("unifi").path("body").path("x").asString()).hasSize((11 << 20) - 8);
    }
  }

  @Test
  void aPathPastedWithTheConsolesPrefixWorks() {
    try (NodeHarness h = node(Map.of("path", "/proxy/network/integration/v1/info")).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("unifi").path("path").asString()).isEqualTo("/v1/info");
    }
  }

  @Test
  void anOldUndocumentedPathIsNotReachable() {
    for (String path : List.of("/api/s/default/stat/sta", "/proxy/network/api/s/default/rest/user", "/v2/api/site/default/clients", "//evil.example/v1/info", "/v1/../api/x")) {
      try (NodeHarness h = node(Map.of("path", "{{{payload.path}}}")).start()) {
        h.send(StandInConsole.F.objectNode().put("path", path).toString());
        assertThat(h.nextError().error().what()).as(path).containsAnyOf("must start with /v1/", "must stay under the API", "not usable");
        assertThat(console.seen).as(path).isEmpty();
      }
    }
  }

  @Test
  void aPostIsSentOnceWithItsBody() {
    console.script("POST", "/proxy/network/integration/v1/sites/" + console.siteId + "/anything", s -> StandInConsole.Answer.json("{\"made\":true}"));
    try (NodeHarness h =
        node(Map.of("method", "POST", "path", "/v1/sites/" + console.siteId + "/anything", "body", "{\"name\":\"{{payload.name}}\"}")).start()) {
      h.send("{\"name\":\"guests\"}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("body").path("made").asBoolean()).isTrue();
      assertThat(console.changes()).hasSize(1);
      assertThat(console.changes().getFirst().json().path("name").asString()).isEqualTo("guests");
    }
  }

  @Test
  void aPostWhoseAnswerIsLostIsNeverSentAgain() {
    console.script("POST", "/proxy/network/integration/v1/sites/" + console.siteId + "/anything", s -> StandInConsole.Answer.dropped());
    try (NodeHarness h = node(Map.of("method", "POST", "path", "/v1/sites/" + console.siteId + "/anything", "body", "{}")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("may have been carried out").contains("check before sending it again");
      assertThat(console.changes()).hasSize(1);
    }
  }

  @Test
  void aDeleteOrPutWhoseAnswerIsLostIsNeverSentAgainEither() {
    for (String method : List.of("DELETE", "PUT")) {
      console.seen.clear();
      console.script(method, "/proxy/network/integration/v1/sites/" + console.siteId + "/networks/abc", s -> StandInConsole.Answer.dropped());
      Map<String, Object> cfg = new java.util.HashMap<>(Map.of("method", method, "path", "/v1/sites/" + console.siteId + "/networks/abc"));
      if (method.equals("PUT")) {
        cfg.put("body", "{}");
      }
      try (NodeHarness h = node(cfg).start()) {
        h.send("{}");
        assertThat(h.nextError().error().what()).as(method).contains("may have been carried out");
        assertThat(console.changes()).as(method).hasSize(1);
      }
    }
  }

  @Test
  void anEmptyAnswerGivesANullBody() {
    console.script("DELETE", "/proxy/network/integration/v1/sites/" + console.siteId + "/networks/abc", s -> StandInConsole.Answer.empty());
    try (NodeHarness h = node(Map.of("method", "DELETE", "path", "/v1/sites/" + console.siteId + "/networks/abc")).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("status").asInt()).isEqualTo(200);
      assertThat(r.path("body").isNull()).isTrue();
    }
  }

  @Test
  void simulatedAGetReadsAndAPostSendsNothing() {
    try (NodeHarness h = node(Map.of("path", "/v1/info")).simulating(true).start()) {
      h.send("{}");
      assertThat(h.next("out").payload().path("unifi").path("body").path("applicationVersion").asString()).isEqualTo("11.1.61");
    }
    console.seen.clear();
    try (NodeHarness h = node(Map.of("method", "POST", "path", "/v1/sites/" + console.siteId + "/anything", "body", "{\"a\":1}")).simulating(true).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("simulated").asBoolean()).isTrue();
      assertThat(r.path("would").asString()).contains("send POST /v1/sites/").contains("nothing sent");
      assertThat(console.seen).isEmpty();
    }
  }

  @Test
  void aSiteThatIsNotThereIsNamedWithTheOnesThatAre() {
    try (NodeHarness h = node(Map.of("path", "/v1/sites/00000000-0000-0000-0000-000000000000/networks")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what())
          .contains("There is no site '00000000-0000-0000-0000-000000000000'")
          .contains("Default (" + console.siteId + ")");
    }
  }

  @Test
  void aDeviceThatIsNotThereIsNamedWithTheOnesThatAre() {
    try (NodeHarness h = node(Map.of("path", "/v1/sites/" + console.siteId + "/devices/00000000-0000-0000-0000-000000000000")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("There is no device").contains("Office AP");
    }
  }

  @Test
  void aWrongKeyIsSaidInWords() {
    console.useKey("other");
    try (NodeHarness h = node(Map.of("path", "/v1/info")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("UniFi answered 401").contains("refused the API key");
    }
  }

  @Test
  void theConsolesOwnMessageIsQuotedFor400() {
    try (NodeHarness h = node(Map.of("path", "/v1/sites", "query", Map.of("limit", "9999"))).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("UniFi answered 400").contains("limit must be 0 to 200");
    }
  }

  @Test
  void theDraftRefusesWhatCannotWork() {
    var c = Configs.build(UnifiCall.Config.class, Map.of("console", "c", "method", "GET", "path", "/api/s/default/stat/sta", "body", "{}"));
    List<Problem> p = new UnifiCall().validate(c, null);
    assertThat(p).extracting(Problem::field).contains("path", "body");
    var ok = Configs.build(UnifiCall.Config.class, Map.of("console", "c", "path", "/v1/info"));
    assertThat(new UnifiCall().validate(ok, null)).isEmpty();
  }
}
