// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.kit.testing.SmallServer;
import com.modcron.node.Field;
import com.modcron.node.Message;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.ProcessNode;
import com.modcron.node.TriggerHost;
import com.modcron.node.TriggerNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * The limit test's work, run by {@link LimitTest} in a JVM of its own at 128 MB, the smallest
 * server: in a real engine with working memory sized as a server sizes it ({@link SmallServer}),
 * two at once, against a stand-in console with thousands of clients: UniFi List reading all 10,000
 * of them in one result (its largest), and UniFi In watching 4,000 and then told of 1,000 more
 * (its saved list, a burst of events). The list must end in a result or a refusal in words, never
 * an exit; UniFi In must send each of its 1,000 events once. Exits 0 when so, 1 otherwise.
 */
public final class TwoAtTheLimit {
  static final int LIST_CLIENTS = 10_000;
  static final int WATCHED = 4_000;
  static final int JOINING = 1_000;

  private TwoAtTheLimit() {}

  /** Sends one Modcron message at start, asking for the list. */
  @NodeType(id = "unifi-limit-once", name = "Once", category = "triggers")
  public static class Once implements TriggerNode<Once.Config> {
    public record Config(@Field String note) {}

    @Override
    public void start(TriggerHost<Config> host) {
      Thread.ofVirtual().start(() -> host.emit("out", host.newMessage(host.json().objectNode())));
    }
  }

  /** Puts an error's words in the payload, for the sink, which keeps payloads only. */
  @NodeType(id = "unifi-limit-words", name = "Words", category = "general")
  public static class Words implements ProcessNode<Words.Config> {
    public record Config(@Field String note) {}

    @Override
    public Outputs onMessage(Message in, NodeHost<Config> host) {
      String what = in.error() == null ? "(no error)" : in.error().what();
      return Outputs.to("out", in.withPayload(host.json().objectNode().put("refused", what)));
    }
  }

  public static void main(String[] args) throws Exception {
    System.out.println("Heap: " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
    boolean ok;
    try (StandInConsole console = StandInConsole.start()) {
      console.withSecondSite();
      console.synthetic = WATCHED;
      console.synthetic2 = LIST_CLIENTS;
      try (SmallServer server =
          SmallServer.start(UnifiList.class, UnifiIn.class, UnifiConsole.class, Words.class, Once.class)) {
        System.out.println("Working memory: " + (server.workBytes() >> 20) + " MiB");
        server.service("console", new UnifiConsole(console.url(), StandInConsole.KEY, console.fingerprint));
        server.node("in", "unifi-in", Map.of("console", "console", "pollSeconds", 10, "largestCount", 5000, "site", "Default")).toSink("in", "out");
        server.node("list", "unifi-list", Map.of("console", "console", "what", "clients", "site", "Branch", "largestCount", 10_000));
        server.node("words", "unifi-limit-words", Map.of());
        server.node("once", "unifi-limit-once", Map.of());
        server.wire("once", "out", "list").toSink("list", "out"); // a list that fits goes by `out`
        server.wire("list", "error", "words").toSink("words", "out");
        // The burst: once UniFi In has learned its 4,000, 1,000 more clients join.
        Thread burst =
            Thread.ofVirtual()
                .start(
                    () -> {
                      try {
                        while (console.gets("/v1/sites/" + console.siteId + "/clients").size() < WATCHED / 200) {
                          Thread.sleep(100);
                        }
                        console.synthetic = WATCHED + JOINING;
                      } catch (InterruptedException e) {
                        // the test ended
                      }
                    });
        server.deploy(); // both start at once
        // The list's one message (a result or its refusal) and UniFi In's 1,000 events.
        server.awaitArrived(JOINING + 1, Duration.ofSeconds(180));
        burst.interrupt();
        List<SmallServer.Arrived> arrived = server.arrived();
        long events = 0;
        String list = "nothing";
        boolean listOk = false;
        for (SmallServer.Arrived a : arrived) {
          if (a.payload().has("event")) {
            events++;
          } else if (a.payload().has("refused")) {
            list = "refused in words: " + a.payload().path("refused").asString();
            listOk = a.payload().path("refused").asString().contains("Largest count");
          } else if (a.payload().has("unifi")) {
            int count = a.payload().path("unifi").path("count").asInt();
            list = "a result of " + count + " clients";
            listOk = count > 0;
          }
        }
        System.out.println("UniFi In sent " + events + " of " + JOINING + " events");
        System.out.println("UniFi List gave " + list);
        ok = events == JOINING && listOk;
      }
    }
    System.exit(ok ? 0 : 1);
  }
}
