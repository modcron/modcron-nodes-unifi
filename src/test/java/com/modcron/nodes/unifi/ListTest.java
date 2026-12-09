// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ListTest {
  StandInConsole console;

  @BeforeEach
  void start() throws Exception {
    console = StandInConsole.start();
  }

  @AfterEach
  void stop() {
    console.close();
  }

  void clients(int n) {
    for (int i = 0; i < n; i++) {
      console.clients.add(console.client(String.format("aa:bb:cc:00:%02x:%02x", i / 256, i % 256), "client-" + i, "10.0." + (i / 250) + "." + (i % 250 + 1)));
    }
  }

  @Test
  void itListsTheSitesWithTheKeyOnEveryCall() {
    try (NodeHarness h = Rig.node(UnifiList.class, console, Map.of("what", "sites")).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("what").asString()).isEqualTo("sites");
      assertThat(r.path("count").asInt()).isEqualTo(1);
      assertThat(r.path("totalCount").asInt()).isEqualTo(1);
      assertThat(r.path("truncated").asBoolean()).isFalse();
      assertThat(r.path("items").get(0).path("name").asString()).isEqualTo("Default");
      assertThat(console.seen).allMatch(s -> StandInConsole.KEY.equals(s.headers().get("x-api-key")));
      assertThat(console.seen.getFirst().path()).isEqualTo("/proxy/network/integration/v1/sites");
    }
  }

  @Test
  void itPagesThroughClientsTwoHundredAtATime() {
    clients(450);
    try (NodeHarness h = Rig.node(UnifiList.class, console, Map.of("what", "clients")).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("count").asInt()).isEqualTo(450);
      assertThat(r.path("truncated").asBoolean()).isFalse();
      assertThat(r.path("site").path("name").asString()).isEqualTo("Default");
      var pages = console.gets("/v1/sites/" + console.siteId + "/clients");
      assertThat(pages).extracting(s -> s.q("offset")).containsExactly("0", "200", "400");
      assertThat(pages).extracting(s -> s.q("limit")).containsExactly("200", "200", "200");
    }
  }

  @Test
  void aLargestCountStopsTheReadAndSaysSo() {
    clients(450);
    try (NodeHarness h =
        Rig.node(UnifiList.class, console, Map.of("what", "clients", "largestCount", 250)).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("count").asInt()).isEqualTo(250);
      assertThat(r.path("totalCount").asInt()).isEqualTo(450);
      assertThat(r.path("truncated").asBoolean()).isTrue();
      var pages = console.gets("/v1/sites/" + console.siteId + "/clients");
      assertThat(pages).extracting(s -> s.q("limit")).containsExactly("200", "50");
    }
  }

  @Test
  void aFilterGoesToTheConsoleAsItIsWritten() {
    clients(5);
    console.clients.add(console.guest("de:ad:be:ef:00:01", "visitor", "10.9.9.9", false));
    try (NodeHarness h =
        Rig.node(
                UnifiList.class,
                console,
                Map.of("what", "clients", "filter", "access.type.eq('{{payload.kind}}')"))
            .start()) {
      h.send("{\"kind\":\"GUEST\"}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("count").asInt()).isEqualTo(1);
      assertThat(r.path("items").get(0).path("name").asString()).isEqualTo("visitor");
      assertThat(console.gets("/v1/sites/" + console.siteId + "/clients").getFirst().q("filter"))
          .isEqualTo("access.type.eq('GUEST')");
    }
  }

  @Test
  void devicesComeFromTheNamedSite() {
    console.withSecondSite();
    try (NodeHarness h =
        Rig.node(UnifiList.class, console, Map.of("what", "devices", "site", "default")).start()) {
      h.send("{}");
      JsonNode r = h.next("out").payload().path("unifi");
      assertThat(r.path("count").asInt()).isEqualTo(2);
      assertThat(r.path("site").path("id").asString()).isEqualTo(console.siteId);
    }
  }

  @Test
  void aSiteThatIsNotThereIsNamedWithTheOnesThatAre() {
    console.withSecondSite();
    try (NodeHarness h =
        Rig.node(UnifiList.class, console, Map.of("what", "devices", "site", "Headquarters")).start()) {
      h.send("{}");
      Message e = h.nextError();
      assertThat(e.error().what())
          .contains("There is no site 'Headquarters'")
          .contains("Default (" + console.siteId + ")")
          .contains("Branch (" + console.siteId2 + ")");
    }
  }

  @Test
  void severalSitesAndNoneNamedIsAskedWhich() {
    console.withSecondSite();
    try (NodeHarness h = Rig.node(UnifiList.class, console, Map.of("what", "clients")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("This console has 2 sites; say which one");
    }
  }

  @Test
  void aWrongKeyIsSaidInWords() {
    console.useKey("another-key");
    try (NodeHarness h = Rig.node(UnifiList.class, console, Map.of("what", "sites")).start()) {
      h.send("{}");
      String what = h.nextError().error().what();
      assertThat(what)
          .contains("UniFi answered 401")
          .contains("refused the API key")
          .contains("Settings, Control Plane, Integrations")
          .doesNotContain(StandInConsole.KEY);
    }
  }

  @Test
  void theKeyNeverAppearsInTheNodeLog() {
    console.useKey("another-key");
    try (NodeHarness h = Rig.node(UnifiList.class, console, Map.of("what", "sites")).start()) {
      h.send("{}");
      h.nextError();
      assertThat(String.join("\n", h.log())).doesNotContain(StandInConsole.KEY);
    }
  }

  @Test
  void theConsoleItselfIsNotAUniFiApplicationIsSaid() {
    console.script("GET", "/proxy/network/integration/v1/sites", s -> StandInConsole.Answer.json("{\"hello\":1}"));
    try (NodeHarness h = Rig.node(UnifiList.class, console, Map.of("what", "sites")).start()) {
      h.send("{}");
      assertThat(h.nextError().error().what()).contains("is not a UniFi list").contains("UniFi Network application");
    }
  }

  @Test
  void aBadLargestCountIsAProblemOfTheDraft() {
    var problems =
        new UnifiList()
            .validate(
                com.modcron.node.Configs.build(
                    UnifiList.Config.class,
                    Map.of("console", "c", "what", "clients", "largestCount", 20000)),
                null);
    assertThat(problems).extracting(com.modcron.node.Problem::field).contains("largestCount");
  }
}
