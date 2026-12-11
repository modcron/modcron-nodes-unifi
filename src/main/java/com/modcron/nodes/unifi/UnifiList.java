// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.MemoryEstimate;
import com.modcron.node.MemoryLease;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Overloaded;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * UniFi List: the sites, devices, clients or devices waiting to be adopted that a console knows,
 * read page by page up to a largest count. It only reads.
 */
@NodeType(
    id = "unifi-list",
    name = "UniFi List",
    category = "unifi",
    icon = "list-details",
    simulateSafe = true,
    description =
        "Lists what a UniFi console knows: its sites, the devices adopted in a site, the clients"
            + " connected to a site, or the devices waiting to be adopted. It reads the list page"
            + " by page (the console gives 200 at a time) until it has Largest count items, and"
            + " writes {what, site, count, totalCount, truncated, items} to the result path;"
            + " truncated is true when the console has more than it read. Filter takes the"
            + " console's own filter syntax, such as type.eq('WIRELESS') or"
            + " access.type.eq('GUEST') for clients, state.eq('OFFLINE') for devices. It only"
            + " reads: nothing on the console changes. A wrong or refused API key, a site that does"
            + " not exist (the error names those that do) and a console that cannot be reached"
            + " each go to the error output in words."
            + Help.SIMULATED_READS
            + Help.NOT_TRIED)
public class UnifiList implements ProcessNode<UnifiList.Config> {

  static final String SITES = "sites";
  static final String DEVICES = "devices";
  static final String CLIENTS = "clients";
  static final String PENDING = "pending devices";
  static final List<String> WHAT = List.of(SITES, DEVICES, CLIENTS, PENDING);

  /** The default and the most items one list reads. */
  static final int DEFAULT_LARGEST = 1000;

  static final int MAX_LARGEST = 10_000;

  public record Config(
      @Field(
              label = "Console",
              kind = FieldKind.SERVICE,
              serviceType = "unifi-console",
              required = true,
              help = Help.CONSOLE)
          String console,
      @Field(
              label = "List",
              kind = FieldKind.SELECT,
              options = {SITES, DEVICES, CLIENTS, PENDING},
              defaultValue = "\"" + DEVICES + "\"",
              required = true,
              help =
                  "What to list. sites: the console's sites. devices: the adopted devices of a"
                      + " site. clients: the clients connected to a site now (wired, wireless, VPN"
                      + " and guests). pending devices: devices that wait to be adopted, on any"
                      + " site.")
          String what,
      @Field(
              label = "Site",
              templates = true,
              showWhen = "what=devices|clients",
              help = Help.SITE)
          String site,
      @Field(
              label = "Filter",
              templates = true,
              help =
                  "Optional. The console's own filter, such as type.eq('WIRELESS'),"
                      + " access.authorized.eq(false), state.eq('OFFLINE') or"
                      + " and(type.eq('WIRED'), ipAddress.like('10.0.*')). Which properties can be"
                      + " filtered, and how, is in Ubiquiti's API description for each list; a"
                      + " filter the console does not understand comes back as its own message."
                      + " May use {{path}}.")
          String filter,
      @Field(
              label = "Largest count",
              kind = FieldKind.NUMBER,
              defaultValue = "1000",
              help =
                  "The most items to read: 1 to 10000 (1000 unless set). The list is held in the"
                      + " server's working memory while the Modcron message is sent, so a smaller"
                      + " server may refuse a large count in words; then lower it or use a filter."
                      + " When the console has more, truncated is true.")
          Integer largestCount,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + Support.RESULT_PATH + "\"",
              help =
                  "Where the result is written: {what, site, count, totalCount, truncated, items}."
                      + " Must be under payload.")
          String resultPath) {}

  private final Console.Holder console = new Console.Holder();

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.blank(c.console())) {
      problems.add(Problem.error("console", "Choose a UniFi console service."));
    }
    String what = Support.blank(c.what()) ? DEVICES : c.what();
    if (!WHAT.contains(what)) {
      problems.add(Problem.error("what", "Choose one of " + String.join(", ", WHAT)));
    }
    Support.checkTemplate("site", c.site(), problems);
    Support.checkTemplate("filter", c.filter(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    if (c.largestCount() != null && (c.largestCount() < 1 || c.largestCount() > MAX_LARGEST)) {
      problems.add(
          Problem.error("largestCount", "Largest count is 1 to " + MAX_LARGEST + " (" + DEFAULT_LARGEST + " unless set)."));
    }
    return problems;
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    String what = Support.blank(c.what()) ? DEVICES : c.what();
    int largest = c.largestCount() == null ? DEFAULT_LARGEST : c.largestCount();
    if (largest < 1 || largest > MAX_LARGEST) {
      throw new NodeError("Largest count is 1 to " + MAX_LARGEST + ", not " + largest + ".");
    }
    Console con = console.get(host, c.console(), host::sleep);
    Console.Site site = null;
    String path;
    switch (what) {
      case SITES -> path = "/v1/sites";
      case PENDING -> path = "/v1/pending-devices";
      case DEVICES, CLIENTS -> {
        site = con.site(Support.text(c.site(), in));
        path = "/v1/sites/" + site.id() + "/" + what;
      }
      default -> throw new NodeError("Choose one of " + String.join(", ", WHAT));
    }
    String filter = Support.text(c.filter(), in);

    ArrayNode items = Support.F.arrayNode();
    MemoryLease lease = host.memory().reserve(MemoryEstimate.bytes(64 * 1024));
    boolean ok = false;
    try {
      Console.Read read;
      try {
        read =
            con.readAll(
                path,
                filter,
                largest,
                item -> {
                  lease.grow(MemoryEstimate.jsonText(item.toString().length()));
                  items.add(item);
                },
                true);
      } catch (Overloaded e) {
        throw new NodeError(
            "This server has no room to hold more than "
                + Support.count(items.size(), "item")
                + " of this list at once ("
                + e.getMessage()
                + "). Lower Largest count or add a Filter.");
      }
      ObjectNode result = Support.F.objectNode();
      result.put("what", what);
      if (site != null) {
        result.set("site", site.json());
      }
      result.put("count", read.count());
      result.put("totalCount", read.totalCount());
      result.put("truncated", read.truncated());
      result.set("items", items);
      Message out = Support.write(in, c.resultPath(), result);
      ok = true;
      return Outputs.to("out", out); // the lease is given back once the result is sent
    } finally {
      if (!ok) {
        lease.close();
      }
    }
  }

  @Override
  public void stop(NodeHost<Config> host) {
    console.close();
  }
}
