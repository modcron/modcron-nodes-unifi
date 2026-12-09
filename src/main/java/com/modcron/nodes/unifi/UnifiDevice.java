// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * UniFi Device: one adopted device: its details and latest statistics, a restart, or a PoE power
 * cycle of one of its ports. A restart or power cycle is sent once, never again once it may have
 * reached the console.
 */
@NodeType(
    id = "unifi-device",
    name = "UniFi Device",
    category = "unifi",
    icon = "router",
    simulateSafe = true,
    description =
        "Works with one adopted device of a UniFi site, found by its id, MAC address or name."
            + " get: its details (model, state, firmware, ports, radios, uplink) and, if asked,"
            + " its latest statistics (uptime, CPU and memory, load, uplink rates) at the result"
            + " path. restart: restarts the device. power-cycle port: turns the PoE of one switch"
            + " port off and on again, which restarts what it powers. A restart or power cycle is"
            + " sent once and never repeated: if the answer is lost, the error says it may have"
            + " been carried out, and to check the device before sending it again. A device that"
            + " does not exist goes to the error output naming those that do. When simulated,"
            + " get reads as usual, and restart and power-cycle port read the device but send"
            + " nothing: the result says what would be done."
            + Help.NOT_TRIED)
public class UnifiDevice implements ProcessNode<UnifiDevice.Config> {

  static final String GET = "get";
  static final String RESTART = "restart";
  static final String POWER_CYCLE = "power-cycle port";
  static final List<String> OPERATIONS = List.of(GET, RESTART, POWER_CYCLE);

  public record Config(
      @Field(
              label = "Console",
              kind = FieldKind.SERVICE,
              serviceType = "unifi-console",
              required = true,
              help = Help.CONSOLE)
          String console,
      @Field(
              label = "Operation",
              kind = FieldKind.SELECT,
              options = {GET, RESTART, POWER_CYCLE},
              defaultValue = "\"" + GET + "\"",
              required = true,
              help =
                  "get: the device's details, and its latest statistics if Statistics is on."
                      + " restart: restart the device. power-cycle port: switch the PoE of one"
                      + " port off and on (the port must supply PoE).")
          String operation,
      @Field(label = "Site", templates = true, help = Help.SITE) String site,
      @Field(
              label = "Device",
              templates = true,
              required = true,
              defaultValue = "\"{{payload.device}}\"",
              help =
                  "The device: its id, its MAC address (02:00:00:00:00:0a) or its name. UniFi List"
                      + " gives the ids. May use {{path}}.")
          String device,
      @Field(
              label = "Port",
              templates = true,
              showWhen = "operation=power-cycle port",
              help = "The port's number on the device, such as 5. May use {{path}}.")
          String port,
      @Field(
              label = "Statistics",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              showWhen = "operation=get",
              help =
                  "On: also read the device's latest statistics and put them in the result as"
                      + " statistics.")
          Boolean statistics,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + Support.RESULT_PATH + "\"",
              help =
                  "Where the result is written: for get {site, device, statistics}; for restart"
                      + " and power-cycle port {action, site, device, port, done}. Must be under"
                      + " payload. When simulated, what would be done.")
          String resultPath) {}

  private final Console.Holder console = new Console.Holder();

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.blank(c.console())) {
      problems.add(Problem.error("console", "Choose a UniFi console service."));
    }
    String op = Support.blank(c.operation()) ? GET : c.operation();
    if (!OPERATIONS.contains(op)) {
      problems.add(Problem.error("operation", "Choose one of " + String.join(", ", OPERATIONS)));
      return problems;
    }
    if (Support.blank(c.device())) {
      problems.add(Problem.error("device", "Give the device: an id, a MAC address, a name or a {{path}}."));
    }
    if (op.equals(POWER_CYCLE) && Support.blank(c.port())) {
      problems.add(Problem.error("port", "Give the port's number."));
    }
    Support.checkTemplate("site", c.site(), problems);
    Support.checkTemplate("device", c.device(), problems);
    Support.checkTemplate("port", c.port(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    if (!op.equals(GET)) {
      String what = op.equals(RESTART) ? "which device restarts" : "which port is power-cycled";
      Support.warnOutsideInput("device", c.device(), what, draft, problems);
      Support.warnOutsideInput("port", c.port(), what, draft, problems);
    }
    return problems;
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    String op = Support.blank(c.operation()) ? GET : c.operation();
    if (!OPERATIONS.contains(op)) {
      throw new NodeError("Choose one of " + String.join(", ", OPERATIONS));
    }
    Console con = console.get(host, c.console(), host::sleep);
    Console.Site site = con.site(Support.text(c.site(), in));
    String ref = Support.required(c.device(), in, "device");
    long port = op.equals(POWER_CYCLE) ? Support.number(c.port(), in, "port") : 0;
    JsonNode found = con.device(site, ref);
    String id = Support.str(found, "id");
    String base = "/v1/sites/" + site.id() + "/devices/" + id;
    JsonNode details = found.path("interfaces").isObject() ? found : con.get(base, null);

    ObjectNode result = Support.F.objectNode();
    result.set("site", site.json());
    switch (op) {
      case GET -> {
        result.set("device", details);
        if (!Boolean.FALSE.equals(c.statistics())) {
          result.set("statistics", con.get(base + "/statistics/latest", null));
        }
      }
      case RESTART -> {
        result.put("action", "RESTART");
        result.set("device", brief(details));
        String what = "the device " + Support.str(details, "name");
        if (host.simulating()) {
          result.put("simulated", true);
          result.put(
              "would",
              "restart " + what + " (" + Support.str(details, "macAddress") + ") in site " + site.name());
          host.log().info("Simulated: would restart " + what + " in site " + site.name() + "; nothing sent");
        } else {
          Actions.post(con, base + "/actions", Support.F.objectNode().put("action", "RESTART"), what);
          result.put("done", true);
          host.log().info("Sent a restart to " + what + " in site " + site.name());
        }
      }
      default -> {
        String what = "port " + port + " of the device " + Support.str(details, "name");
        checkPort(details, port);
        result.put("action", "POWER_CYCLE");
        result.set("device", brief(details));
        result.put("port", port);
        if (host.simulating()) {
          result.put("simulated", true);
          result.put("would", "power-cycle the PoE of " + what + " in site " + site.name());
          host.log().info("Simulated: would power-cycle " + what + " in site " + site.name() + "; nothing sent");
        } else {
          Actions.post(
              con,
              base + "/interfaces/ports/" + port + "/actions",
              Support.F.objectNode().put("action", "POWER_CYCLE"),
              what);
          result.put("done", true);
          host.log().info("Sent a PoE power cycle to " + what + " in site " + site.name());
        }
      }
    }
    return Outputs.to("out", Support.write(in, c.resultPath(), result));
  }

  /** The device's port must exist and supply PoE; otherwise the error names its ports. */
  static void checkPort(JsonNode device, long port) throws NodeError {
    JsonNode ports = device.path("interfaces").path("ports");
    if (!ports.isArray() || ports.isEmpty()) {
      throw new NodeError(
          "The device " + Support.str(device, "name") + " has no ports (it is not a switch).");
    }
    StringBuilder poe = new StringBuilder();
    for (JsonNode p : ports) {
      if (p.path("idx").asLong(-1) == port) {
        if (p.path("poe").isMissingNode()) {
          throw new NodeError(
              "Port " + port + " of " + Support.str(device, "name") + " does not supply PoE.");
        }
        if (!p.path("poe").path("enabled").asBoolean(false)) {
          throw new NodeError(
              "PoE is switched off on port "
                  + port
                  + " of "
                  + Support.str(device, "name")
                  + "; there is nothing to power-cycle.");
        }
        return;
      }
      if (!p.path("poe").isMissingNode()) {
        if (poe.length() > 0) {
          poe.append(", ");
        }
        poe.append(p.path("idx").asLong());
      }
    }
    throw new NodeError(
        "The device "
            + Support.str(device, "name")
            + " has no port "
            + port
            + (poe.length() == 0 ? " and no PoE ports." : "; its PoE ports are " + poe + "."));
  }

  /** The device in a few words: id, name, MAC address, model, state. */
  static ObjectNode brief(JsonNode d) {
    ObjectNode o = Support.F.objectNode();
    for (String f : new String[] {"id", "name", "macAddress", "model", "state"}) {
      if (!d.path(f).isMissingNode()) {
        o.set(f, d.path(f));
      }
    }
    return o;
  }

  @Override
  public void stop(NodeHost<Config> host) {
    console.close();
  }
}
