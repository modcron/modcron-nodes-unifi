// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.modcron.node.NodeHost;
import com.modcron.node.NodeMemory;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.http.HttpClient;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** A node's kept connection when its console service is changed. */
class ChangedServiceTest {

  @SuppressWarnings("unchecked")
  private static NodeHost<Record> host() {
    InvocationHandler h =
        (proxy, m, args) ->
            switch (m.getName()) {
              case "memory" -> NodeMemory.UNCOUNTED;
              case "httpClient" -> HttpClient.newBuilder();
              case "simulating" -> false;
              case "now" -> Instant.now();
              case "log" -> null;
              case "hashCode" -> System.identityHashCode(proxy);
              case "equals" -> proxy == args[0];
              case "toString" -> "test host";
              default -> m.isDefault() ? InvocationHandler.invokeDefault(proxy, m, args) : (Object) null;
            };
    return (NodeHost<Record>)
        Proxy.newProxyInstance(ChangedServiceTest.class.getClassLoader(), new Class<?>[] {NodeHost.class}, h);
  }

  @Test
  void theConnectionMadeWithTheOldSettingsIsClosed() throws Exception {
    try (StandInConsole console = StandInConsole.start();
        Console.Holder holder = new Console.Holder()) {
      NodeHost<Record> host = host();
      UnifiConsole first = new UnifiConsole(console.url(), "an-old-key", console.fingerprint);
      Console old = holder.get(host, first, d -> {});
      assertThat(holder.get(host, first, d -> {})).as("kept while the settings are the same").isSameAs(old);
      Console now = holder.get(host, Rig.service(console), d -> {});
      assertThat(now).isNotSameAs(old);
      assertThatThrownBy(() -> old.get("/v1/sites", null))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("closed");
      assertThat(now.get("/v1/sites", null).path("data").size()).isEqualTo(1);
    }
  }
}
