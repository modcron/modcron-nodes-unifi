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
 * UniFi Client: one connected client: its details, or letting a guest onto the network (with
 * limits) and sending it off again. Authorising and unauthorising are sent once, never again once
 * they may have reached the console.
 */
@NodeType(
    id = "unifi-client",
    name = "UniFi Client",
    category = "unifi",
    icon = "device-laptop",
    simulateSafe = true,
    description =
        "Works with one client connected to a UniFi site, found by its id, MAC address or IP"
            + " address. get: its details (type, address, uplink device, access) at the result"
            + " path. authorize guest: lets a guest client onto the network, for a time limit and"
            + " optional data and speed limits (it replaces any authorization the guest already"
            + " has and resets its traffic counters). unauthorize guest: ends the guest's access and"
            + " disconnects it. Only guest clients (those held by the guest portal) can be"
            + " authorized or unauthorized; the official API has no way to block, kick or forget"
            + " an ordinary client. An authorize or unauthorize is sent once and never repeated: if"
            + " the answer is lost, the error says it may have been carried out, and to check the"
            + " client before sending it again. The console lists a client only while it is"
            + " connected; one that is not goes to the error output in words. When simulated, get"
            + " reads as usual, and the others read the client but send nothing: the result says"
            + " what would be done."
            + Help.NOT_TRIED)
public class UnifiClient implements ProcessNode<UnifiClient.Config> {

  static final String GET = "get";
  static final String AUTHORIZE = "authorize guest";
  static final String UNAUTHORIZE = "unauthorize guest";
  static final List<String> OPERATIONS = List.of(GET, AUTHORIZE, UNAUTHORIZE);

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
              options = {GET, AUTHORIZE, UNAUTHORIZE},
              defaultValue = "\"" + GET + "\"",
              required = true,
              help =
                  "get: the client's details. authorize guest: let a guest client onto the"
                      + " network. unauthorize guest: end its access and disconnect it.")
          String operation,
      @Field(label = "Site", templates = true, help = Help.SITE) String site,
      @Field(
              label = "Client",
              templates = true,
              required = true,
              defaultValue = "\"{{payload.client}}\"",
              help =
                  "The client: its id, its MAC address (02:00:00:00:00:0a) or its IP address."
                      + " UniFi List gives the ids. May use {{path}}.")
          String client,
      @Field(
              label = "Time limit (minutes)",
              templates = true,
              showWhen = "operation=authorize guest",
              help =
                  "Optional. How long the guest is authorized, 1 to 1000000 minutes. Empty: the"
                      + " default of the site's guest settings. May use {{path}}.")
          String timeLimitMinutes,
      @Field(
              label = "Data limit (MB)",
              templates = true,
              showWhen = "operation=authorize guest",
              help = "Optional. How much traffic the guest may use, 1 to 1048576 MB. May use {{path}}.")
          String dataLimitMb,
      @Field(
              label = "Download limit (kbit/s)",
              templates = true,
              showWhen = "operation=authorize guest",
              help = "Optional. The guest's download speed, 2 to 100000 kbit/s. May use {{path}}.")
          String downloadLimitKbps,
      @Field(
              label = "Upload limit (kbit/s)",
              templates = true,
              showWhen = "operation=authorize guest",
              help = "Optional. The guest's upload speed, 2 to 100000 kbit/s. May use {{path}}.")
          String uploadLimitKbps,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + Support.RESULT_PATH + "\"",
              help =
                  "Where the result is written: for get {site, client}; for authorize guest and"
                      + " unauthorize guest {action, site, client, done, and the console's answer:"
                      + " grantedAuthorization, revokedAuthorization}. Must be under payload."
                      + " When simulated, what would be done.")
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
    if (Support.blank(c.client())) {
      problems.add(Problem.error("client", "Give the client: an id, a MAC or IP address, or a {{path}}."));
    }
    Support.checkTemplate("site", c.site(), problems);
    Support.checkTemplate("client", c.client(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    if (op.equals(AUTHORIZE)) {
      limit("timeLimitMinutes", c.timeLimitMinutes(), 1, 1_000_000, "Time limit", problems);
      limit("dataLimitMb", c.dataLimitMb(), 1, 1_048_576, "Data limit", problems);
      limit("downloadLimitKbps", c.downloadLimitKbps(), 2, 100_000, "Download limit", problems);
      limit("uploadLimitKbps", c.uploadLimitKbps(), 2, 100_000, "Upload limit", problems);
    }
    if (!op.equals(GET)) {
      Support.warnOutsideInput(
          "client", c.client(), "which client is let on or sent off", draft, problems);
    }
    return problems;
  }

  private static void limit(
      String field, String value, long min, long max, String label, List<Problem> problems) {
    Support.checkTemplate(field, value, problems);
    if (Support.blank(value) || value.contains("{{")) {
      return;
    }
    try {
      long n = Long.parseLong(value.strip());
      if (n < min || n > max) {
        problems.add(Problem.error(field, label + " is " + min + " to " + max + "."));
      }
    } catch (NumberFormatException e) {
      problems.add(Problem.error(field, label + " must be a whole number."));
    }
  }

  /** An optional limit from a field: absent when empty, else a whole number in its range. */
  private static Long limit(String template, Message in, long min, long max, String label)
      throws NodeError {
    String t = Support.text(template, in);
    if (t.isEmpty()) {
      return null;
    }
    long n;
    try {
      n = Long.parseLong(t);
    } catch (NumberFormatException e) {
      throw new NodeError(label + " must be a whole number, not '" + Support.cut(t, 40) + "'.");
    }
    if (n < min || n > max) {
      throw new NodeError(label + " is " + min + " to " + max + ", not " + n + ".");
    }
    return n;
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
    String ref = Support.required(c.client(), in, "client");
    ObjectNode body = Support.F.objectNode();
    if (op.equals(AUTHORIZE)) {
      body.put("action", "AUTHORIZE_GUEST_ACCESS");
      Long t = limit(c.timeLimitMinutes(), in, 1, 1_000_000, "The time limit");
      Long d = limit(c.dataLimitMb(), in, 1, 1_048_576, "The data limit");
      Long rx = limit(c.downloadLimitKbps(), in, 2, 100_000, "The download limit");
      Long tx = limit(c.uploadLimitKbps(), in, 2, 100_000, "The upload limit");
      if (t != null) body.put("timeLimitMinutes", t);
      if (d != null) body.put("dataUsageLimitMBytes", d);
      if (rx != null) body.put("rxRateLimitKbps", rx);
      if (tx != null) body.put("txRateLimitKbps", tx);
    } else if (op.equals(UNAUTHORIZE)) {
      body.put("action", "UNAUTHORIZE_GUEST_ACCESS");
    }

    JsonNode found = con.client(site, ref);
    String id = Support.str(found, "id");
    String base = "/v1/sites/" + site.id() + "/clients/" + id;
    JsonNode details = con.get(base, null);

    ObjectNode result = Support.F.objectNode();
    result.set("site", site.json());
    if (op.equals(GET)) {
      result.set("client", details);
    } else {
      String name = Support.str(details, "name");
      String what = "the client " + (name.isEmpty() ? id : name);
      String access = details.path("access").path("type").asString("");
      if (!access.equals("GUEST")) {
        throw new NodeError(
            what
                + " is not a guest (its access is "
                + (access.isEmpty() ? "unknown" : access)
                + "): only guests held by the guest portal can be authorized or unauthorized. The"
                + " official UniFi API has no way to block or disconnect other clients.");
      }
      result.put("action", body.path("action").asString());
      result.set("client", brief(details));
      if (host.simulating()) {
        result.put("simulated", true);
        result.put(
            "would",
            (op.equals(AUTHORIZE) ? "authorize " : "unauthorize ")
                + what
                + " in site "
                + site.name()
                + (op.equals(AUTHORIZE) && body.size() > 1 ? " with " + limitsOf(body) : ""));
        host.log().info("Simulated: would " + op + " for " + what + " in site " + site.name() + "; nothing sent");
      } else {
        JsonNode answer = Actions.post(con, base + "/actions", body, what);
        result.put("done", true);
        for (String f : new String[] {"grantedAuthorization", "revokedAuthorization"}) {
          if (!answer.path(f).isMissingNode()) {
            result.set(f, answer.path(f));
          }
        }
        host.log().info("Sent " + op + " for " + what + " in site " + site.name());
      }
    }
    return Outputs.to("out", Support.write(in, c.resultPath(), result));
  }

  private static String limitsOf(ObjectNode body) {
    List<String> parts = new ArrayList<>();
    if (body.has("timeLimitMinutes")) parts.add(body.path("timeLimitMinutes").asLong() + " minutes");
    if (body.has("dataUsageLimitMBytes")) parts.add(body.path("dataUsageLimitMBytes").asLong() + " MB");
    if (body.has("rxRateLimitKbps")) parts.add(body.path("rxRateLimitKbps").asLong() + " kbit/s down");
    if (body.has("txRateLimitKbps")) parts.add(body.path("txRateLimitKbps").asLong() + " kbit/s up");
    return String.join(", ", parts);
  }

  /** The client in a few words. */
  static ObjectNode brief(JsonNode d) {
    ObjectNode o = Support.F.objectNode();
    for (String f : new String[] {"id", "name", "type", "macAddress", "ipAddress"}) {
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
