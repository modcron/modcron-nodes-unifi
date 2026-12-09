// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.engine.Engine;
import com.modcron.engine.NodeTypeInfo;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** What the configuration window and bots see of this plugin's types. */
class CatalogueTest {

  static List<NodeTypeInfo> load() {
    Engine engine =
        Engine.builder()
            .classPathNodeTypes(false)
            .nodeTypes(UnifiList.class, UnifiDevice.class, UnifiClient.class, UnifiIn.class, UnifiCall.class, UnifiConsole.class)
            .build();
    engine.start();
    try {
      return engine.monitor().nodeTypes();
    } finally {
      engine.shutdown(java.time.Duration.ZERO);
    }
  }

  @Test
  void everyTypeIsDescribedAndEveryFieldHasHelp() {
    List<NodeTypeInfo> types = load();
    assertThat(types)
        .extracting(NodeTypeInfo::id)
        .containsExactlyInAnyOrder("unifi-list", "unifi-device", "unifi-client", "unifi-in", "unifi-call");
    for (NodeTypeInfo t : types) {
      assertThat(t.category()).as(t.id()).isEqualTo("unifi");
      assertThat(t.icon()).as(t.id()).isNotBlank();
      assertThat(t.description()).as(t.id()).contains("Not yet tried against a real console");
      var console = t.fields().stream().filter(f -> f.name().equals("console")).findFirst().orElseThrow();
      assertThat(console.kind()).isEqualTo("service");
      assertThat(console.serviceType()).isEqualTo("unifi-console");
      assertThat(console.required()).isTrue();
      for (var f : t.fields()) {
        assertThat(f.label()).as(t.id() + "." + f.name()).isNotBlank();
        assertThat(f.help()).as(t.id() + "." + f.name()).isNotBlank();
        if (f.templates()) {
          assertThat(f.help()).as(t.id() + "." + f.name() + " says {{path}}").contains("{{path}}");
        }
      }
    }
  }

  @Test
  void onlyTheNodesThatCanChangeAnythingAreHonestAboutSimulate() {
    for (NodeTypeInfo t : load()) {
      if (t.id().equals("unifi-in")) {
        continue; // a trigger
      }
      assertThat(t.simulateSafe()).as(t.id()).isTrue();
      assertThat(t.description()).as(t.id()).contains("When simulated");
    }
  }

  @Test
  void theTriggerTakesNoOutsideInputAndTheOthersDoNotActOnNodes() {
    for (Class<?> c : List.of(UnifiList.class, UnifiDevice.class, UnifiClient.class, UnifiIn.class, UnifiCall.class)) {
      var t = c.getAnnotation(com.modcron.node.NodeType.class);
      assertThat(t.takesOutsideInput()).as(t.id()).isFalse();
      assertThat(t.actsOnNodes()).as(t.id()).isFalse();
    }
  }

  /** Wording rules: "simulate", never "test run" or "preview"; no word for the old API. */
  @Test
  void theWordsAreTheAgreedOnes() {
    Pattern avoid = Pattern.compile("(?i)test run|dry run|\\bpreview\\b|accept any|trust all|cookie|undocumented API|username/password");
    for (NodeTypeInfo t : load()) {
      assertThat(avoid.matcher(t.description()).find()).as(t.id() + " description: " + t.description()).isFalse();
      for (var f : t.fields()) {
        assertThat(avoid.matcher(f.help()).find()).as(t.id() + "." + f.name() + ": " + f.help()).isFalse();
      }
    }
  }

  @Test
  void theServiceTypeIsDescribedAndKeepsTheKeySecret() {
    var type = com.modcron.node.ServiceType.class;
    assertThat(UnifiConsole.class.getAnnotation(type).id()).isEqualTo("unifi-console");
    Set<String> secret = new java.util.HashSet<>();
    for (var c : UnifiConsole.class.getRecordComponents()) {
      var f = c.getAnnotation(com.modcron.node.Field.class);
      assertThat(f.help()).as(c.getName()).isNotBlank();
      if (f.kind() == com.modcron.node.FieldKind.SECRET) {
        secret.add(c.getName());
      }
    }
    assertThat(secret).containsExactly("apiKey");
    assertThat(new UnifiConsole("https://x", "the-key-value", null).toString()).doesNotContain("the-key-value");
  }
}
