// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.kit.BaseAddress;
import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitRequest;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * UniFi Call: any path of the UniFi Network application's official local API. A GET reads (and is
 * tried again as the kit's house rules say); anything else changes the console and is sent once,
 * never again once it may have reached it.
 */
@NodeType(
    id = "unifi-call",
    name = "UniFi Call",
    category = "unifi",
    icon = "api",
    simulateSafe = true,
    description =
        "Calls any path of the UniFi Network application's official local API (Ubiquiti's"
            + " Integrations API, version 1: /v1/info, /v1/sites/{siteId}/networks,"
            + " /v1/sites/{siteId}/firewall/policies, /v1/sites/{siteId}/hotspot/vouchers and the"
            + " rest of Ubiquiti's API description) for what the other UniFi nodes do not cover."
            + " An answer over 60 MB is refused."
            + " The path starts with /v1/ and may use {{path}} (values are URL-encoded); the query"
            + " and a JSON body may too. The answer is written to the result path as {method, path,"
            + " status, body}. A GET reads and is tried again after a short outage; any other method"
            + " changes the console and is sent once, never again: if the answer is lost, the error"
            + " says the call may have been carried out, and to check before sending it again. A"
            + " 401 says the API key was refused; a 404 under a site names the sites that exist. It"
            + " cannot reach anything but the official API (no old, undocumented paths, no other"
            + " address). When simulated, a GET reads as usual and any other method sends nothing:"
            + " the result says what would be sent."
            + Help.NOT_TRIED)
public class UnifiCall implements ProcessNode<UnifiCall.Config> {

  static final List<String> METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");

  static final JsonMapper JSON = JsonMapper.builder().build();

  public record Config(
      @Field(
              label = "Console",
              kind = FieldKind.SERVICE,
              serviceType = "unifi-console",
              required = true,
              help = Help.CONSOLE)
          String console,
      @Field(
              label = "Method",
              kind = FieldKind.SELECT,
              options = {"GET", "POST", "PUT", "PATCH", "DELETE"},
              defaultValue = "\"GET\"",
              required = true,
              help =
                  "GET reads. POST, PUT, PATCH and DELETE change the console and are sent once,"
                      + " never again once they may have arrived.")
          String method,
      @Field(
              label = "Path",
              templates = true,
              required = true,
              help =
                  "A path of the official API, starting with /v1/, such as /v1/info or"
                      + " /v1/sites/{{payload.siteId}}/networks. The console's address and"
                      + " /proxy/network/integration are added. May use {{path}}: a value is"
                      + " URL-encoded as one piece.")
          String path,
      @Field(
              label = "Query",
              kind = FieldKind.KEY_VALUE,
              templates = true,
              help =
                  "Query parameters, such as limit, offset and filter for a list. Values may use"
                      + " {{path}}.")
          Map<String, String> query,
      @Field(
              label = "Body",
              kind = FieldKind.MULTILINE,
              templates = true,
              help =
                  "The JSON body, for POST, PUT and PATCH. May use {{path}}: a value is put in as"
                      + " text, so quote it where JSON needs a string. Checked as JSON after the"
                      + " {{path}}s are filled in.")
          String body,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"" + Support.RESULT_PATH + "\"",
              help =
                  "Where the result is written: {method, path, status, body}; body is the console's"
                      + " JSON answer, or null when it sent none. Must be under payload. When"
                      + " simulated, a call that changes something is not sent and the result says"
                      + " what would be.")
          String resultPath) {}

  private final Console.Holder console = new Console.Holder();

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    if (Support.blank(c.console())) {
      problems.add(Problem.error("console", "Choose a UniFi console service."));
    }
    String method = method(c);
    if (!METHODS.contains(method)) {
      problems.add(Problem.error("method", "Choose one of " + String.join(", ", METHODS)));
    }
    if (Support.blank(c.path())) {
      problems.add(Problem.error("path", "Give the path of the API, such as /v1/info."));
    } else {
      List<String> bad = Path.checkUrlPathTemplate(c.path().strip());
      for (String b : bad) {
        problems.add(Problem.error("path", b));
      }
      String p = stripPrefix(c.path().strip());
      if (bad.isEmpty() && !p.startsWith("{{") && !p.startsWith("/v1/")) {
        problems.add(
            Problem.error(
                "path",
                "The path must start with /v1/ (the official API, such as /v1/info); the console's"
                    + " old, undocumented paths are not reachable from here."));
      }
    }
    if (c.query() != null) {
      c.query().forEach((k, v) -> Support.checkTemplate("query", v, problems));
    }
    Support.checkTemplate("body", c.body(), problems);
    Support.checkResultPath(c.resultPath(), problems);
    boolean hasBody = !Support.blank(c.body());
    if (hasBody && (method.equals("GET") || method.equals("DELETE"))) {
      problems.add(Problem.error("body", "A " + method + " has no body: leave it empty."));
    }
    if (hasBody && !c.body().contains("{{")) {
      try {
        JSON.readTree(c.body());
      } catch (RuntimeException e) {
        problems.add(Problem.error("body", "The body is not valid JSON."));
      }
    }
    if (!method.equals("GET")) {
      Support.warnOutsideInput(
          "path", c.path(), "which thing on the console is changed", draft, problems);
      Support.warnOutsideInput(
          "body", c.body(), "what is changed on the console", draft, problems);
    }
    return problems;
  }

  private static String method(Config c) {
    return Support.blank(c.method()) ? "GET" : c.method().strip().toUpperCase(Locale.ROOT);
  }

  /** The path without the console's own prefix, which people may paste from Ubiquiti's docs. */
  static String stripPrefix(String path) {
    return path.startsWith(Console.PREFIX + "/") ? path.substring(Console.PREFIX.length()) : path;
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    String method = method(c);
    if (!METHODS.contains(method)) {
      throw new NodeError("Choose one of " + String.join(", ", METHODS));
    }
    String path;
    try {
      path = stripPrefix(Path.renderUrlPath(c.path() == null ? "" : c.path(), in));
    } catch (IllegalArgumentException e) {
      throw new NodeError("The path is not usable: " + e.getMessage(), e);
    }
    if (!path.startsWith("/v1/")) {
      throw new NodeError(
          "The path must start with /v1/ (the official API, such as /v1/info), not '"
              + Support.cut(path, 80)
              + "'.");
    }
    if (!BaseAddress.staysUnder(path)) {
      throw new NodeError(
          "The path must stay under the API: no scheme, no '..', no '#', no encoded slash or"
              + " backslash.");
    }
    Map<String, String> query = new LinkedHashMap<>();
    if (c.query() != null) {
      for (Map.Entry<String, String> e : c.query().entrySet()) {
        if (!Support.blank(e.getKey())) {
          query.put(e.getKey().strip(), Support.text(e.getValue(), in));
        }
      }
    }
    JsonNode body = null;
    String bodyText = Support.blank(c.body()) ? "" : Support.text(c.body(), in);
    if (!bodyText.isEmpty()) {
      if (method.equals("GET") || method.equals("DELETE")) {
        throw new NodeError("A " + method + " has no body: leave the body empty.");
      }
      try {
        body = JSON.readTree(bodyText);
      } catch (RuntimeException e) {
        throw new NodeError("The body is not valid JSON after its {{path}}s were filled in.");
      }
    }

    Console con = console.get(host, c.console(), host::sleep);
    ObjectNode result = Support.F.objectNode();
    result.put("method", method);
    result.put("path", path);
    if (!method.equals("GET") && host.simulating()) {
      result.put("simulated", true);
      result.put(
          "would",
          "send "
              + method
              + " "
              + path
              + (query.isEmpty() ? "" : " with a query of " + query.size())
              + (body == null ? "" : " with a body of " + bodyText.length() + " characters")
              + " to the console; nothing sent");
      if (body != null) {
        result.set("body", body);
      }
      host.log().info("Simulated: would " + method + " " + path + "; nothing sent");
      return Outputs.to("out", Support.write(in, c.resultPath(), result));
    }

    KitRequest r = KitRequest.method(method, path);
    query.forEach(r::query);
    if (body != null) {
      r.json(body);
    }
    String what = method + " " + path;
    if (method.equals("GET")) {
      try (KitAnswer a = con.send(r)) {
        result.put("status", a.status());
        JsonNode answer = a.json();
        result.set("body", answer.isMissingNode() ? Support.F.nullNode() : answer);
      } catch (CallFailed f) {
        throw f.status() == 404 ? con.notFound(path, f) : f;
      }
    } else {
      try (KitAnswer a = con.sendOnce(r)) {
        result.put("status", a.status());
        try {
          JsonNode answer = a.json();
          result.set("body", answer.isMissingNode() ? Support.F.nullNode() : answer);
        } catch (CallFailed | RuntimeException unreadable) {
          throw new NodeError(
              "UniFi answered "
                  + a.status()
                  + " to "
                  + what
                  + " but its answer could not be read ("
                  + unreadable.getMessage()
                  + "): the call may have been carried out. Check before sending it again; it is"
                  + " never sent twice.",
              unreadable);
        }
      } catch (CallFailed f) {
        // PUT and DELETE are "safe to repeat" to the kit, which does not say so for them: any
        // answer lost, or a gateway's 5xx, leaves a change that may have arrived
        if (f.mayHaveBeenCarriedOut()
            || f.kind() == CallFailed.Kind.NO_ANSWER
            || f.kind() == CallFailed.Kind.UNAVAILABLE) {
          throw new NodeError(
              f.getMessage()
                  + ". "
                  + what
                  + " may have been carried out: check before sending it again.",
              f);
        }
        throw f.status() == 404 ? con.notFound(path, f) : f;
      }
    }
    return Outputs.to("out", Support.write(in, c.resultPath(), result));
  }

  @Override
  public void stop(NodeHost<Config> host) {
    console.close();
  }
}
