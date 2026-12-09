// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;

/**
 * The plugin jar as built (after package, so on {@code mvn verify}): it carries this plugin's own
 * LICENSE and NOTICE, its descriptor and the Node API version, and holds the kit only under this
 * plugin's own package.
 */
class JarContentsIT {
  @Test
  void theJarCarriesItsLicencesDescriptorAndOnlyTheRelocatedKit() throws Exception {
    Path jar = Path.of(System.getProperty("plugin.jar"));
    assertThat(jar).exists();
    try (JarFile j = new JarFile(jar.toFile())) {
      List<String> names = j.stream().map(e -> e.getName()).toList();
      assertThat(names).contains("META-INF/LICENSE", "META-INF/NOTICE");
      String notice = new String(j.getInputStream(j.getEntry("META-INF/NOTICE")).readAllBytes(), StandardCharsets.UTF_8);
      assertThat(notice).isEqualTo(Files.readString(Path.of("NOTICE")));
      String licence = new String(j.getInputStream(j.getEntry("META-INF/LICENSE")).readAllBytes(), StandardCharsets.UTF_8);
      assertThat(licence).isEqualTo(Files.readString(Path.of("LICENSE")));
      var m = j.getManifest().getMainAttributes();
      assertThat(m.getValue("Modcron-Plugin-Id")).isEqualTo("modcron-nodes-unifi");
      assertThat(m.getValue("Modcron-Plugin-Repository")).isEqualTo("modcron/modcron-nodes-unifi");
      assertThat(m.getValue("Modcron-Node-API-Version")).as("the processor records it, not the manifest").isNull();
      assertThat(names).contains("META-INF/modcron/node-types", "META-INF/modcron/node-api-version");
      String types = new String(j.getInputStream(j.getEntry("META-INF/modcron/node-types")).readAllBytes(), StandardCharsets.UTF_8);
      assertThat(types).contains("UnifiList", "UnifiDevice", "UnifiClient", "UnifiIn", "UnifiCall", "UnifiConsole");
      assertThat(names)
          .filteredOn(n -> n.endsWith(".class"))
          .allMatch(n -> n.startsWith("com/modcron/nodes/unifi/"));
      assertThat(names).anyMatch(n -> n.startsWith("com/modcron/nodes/unifi/kit/KitHttp"));
      assertThat(names).noneMatch(n -> n.startsWith("com/modcron/kit/"));
    }
  }
}
