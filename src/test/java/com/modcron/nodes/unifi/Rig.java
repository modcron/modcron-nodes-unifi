// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.kit.Sleeper;
import com.modcron.node.NodeType;
import com.modcron.testing.NodeHarness;
import java.util.HashMap;
import java.util.Map;

/** Harnesses for the UniFi nodes against the stand-in console. */
final class Rig {
  private Rig() {}

  /** UniFi In for tests: its calls do not wait in real time. */
  @NodeType(id = "unifi-in-test", name = "UniFi In", category = "unifi")
  public static class TestIn extends UnifiIn {
    @Override
    public Sleeper waits() {
      return d -> {};
    }
  }

  static UnifiConsole service(StandInConsole c) {
    return new UnifiConsole(c.url(), StandInConsole.KEY, c.fingerprint);
  }

  static <T> NodeHarness.Builder node(Class<T> type, StandInConsole c, Map<String, ?> config) {
    return node(type, c, service(c), config);
  }

  static <T> NodeHarness.Builder node(
      Class<T> type, StandInConsole c, UnifiConsole service, Map<String, ?> config) {
    Map<String, Object> m = new HashMap<>(config);
    m.putIfAbsent("console", "console");
    return NodeHarness.of(type).config(m).service("console", service);
  }
}
