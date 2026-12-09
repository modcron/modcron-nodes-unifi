// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.node.DraftView;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** Small helpers the UniFi nodes share. */
final class Support {
  private Support() {}

  static final JsonNodeFactory F = JsonNodeFactory.instance;

  /** Where a node's result goes when no result path is set. */
  static final String RESULT_PATH = "payload.unifi";

  static final Pattern UUID =
      Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
  static final Pattern MAC = Pattern.compile("([0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}");
  static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

  static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  /** Renders {{path}} in a field and trims it; null and blank give "". */
  static String text(String template, Message in) throws NodeError {
    if (blank(template)) {
      return "";
    }
    try {
      return Path.render(template, in).strip();
    } catch (IllegalArgumentException e) {
      throw new NodeError("Bad path in a field: " + e.getMessage(), e);
    }
  }

  /** Renders a field that must not be empty; {@code what} names it in the error. */
  static String required(String template, Message in, String what) throws NodeError {
    String t = text(template, in);
    if (t.isEmpty()) {
      throw new NodeError(
          "There is no " + what + (blank(template) ? "" : " (" + template.strip() + " is empty)"));
    }
    return t;
  }

  /** A whole number from a field; {@code what} names it. */
  static long number(String template, Message in, String what) throws NodeError {
    String t = required(template, in, what);
    try {
      return Long.parseLong(t);
    } catch (NumberFormatException e) {
      throw new NodeError("The " + what + " must be a whole number, not '" + cut(t, 40) + "'");
    }
  }

  /** Writes a result at the result path ({@code payload.unifi} when none is set). */
  static Message write(Message in, String resultPath, JsonNode result) throws NodeError {
    try {
      return Path.parse(blank(resultPath) ? RESULT_PATH : resultPath.strip()).write(in, result);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Cannot write the result: " + e.getMessage(), e);
    }
  }

  /** Checks a result path field: a valid path under payload. */
  static void checkResultPath(String resultPath, List<Problem> problems) {
    if (blank(resultPath)) {
      return;
    }
    if (!Path.isValid(resultPath.strip())) {
      problems.add(Problem.error("resultPath", "Not a valid path."));
    } else if (!Path.parse(resultPath.strip()).root().equals("payload")) {
      problems.add(Problem.error("resultPath", "The result can only be written under payload."));
    }
  }

  /** Checks the {{path}}s in a field. */
  static void checkTemplate(String field, String value, List<Problem> problems) {
    if (blank(value)) {
      return;
    }
    try {
      for (String p : Path.templatePaths(value)) {
        if (!Path.isValid(p)) {
          problems.add(Problem.error(field, "Not a valid path: {{" + p + "}}"));
        }
      }
    } catch (IllegalArgumentException e) {
      problems.add(Problem.error(field, e.getMessage()));
    }
  }

  /**
   * Warns when a field that decides what an action is done to comes from a message that someone
   * outside the server wrote.
   */
  static void warnOutsideInput(
      String field, String value, String what, DraftView draft, List<Problem> problems) {
    if (blank(value) || !value.contains("{{")) {
      return;
    }
    List<String> triggers = draft.outsideInputTriggersUpstream();
    if (triggers != null && !triggers.isEmpty()) {
      problems.add(
          Problem.warning(
              field,
              "A message from "
                  + String.join(", ", triggers)
                  + " decides "
                  + what
                  + ", and someone outside the server wrote that message."));
    }
  }

  /** A text cut to at most {@code chars} characters, for quoting a value in an error. */
  static String cut(String text, int chars) {
    if (text.length() <= chars) {
      return text;
    }
    int end = chars;
    if (Character.isHighSurrogate(text.charAt(end - 1))) {
      end--;
    }
    return text.substring(0, end) + "…";
  }

  /** "1 client", "2 clients". */
  static String count(long n, String one) {
    return n + " " + one + (n == 1 ? "" : "s");
  }

  /** The text of a JSON node, or "" when it is missing or null. */
  static String str(JsonNode n, String field) {
    JsonNode v = n.path(field);
    return v.isMissingNode() || v.isNull() ? "" : v.asString();
  }

  /** A quoted value for a UniFi filter, or null when it holds a character the filter cannot take. */
  static String filterText(String value) {
    if (value.indexOf('\'') >= 0 || value.indexOf('\\') >= 0 || value.indexOf('\n') >= 0) {
      return null;
    }
    return "'" + value + "'";
  }

  /** A MAC address as the console writes it: lower case, colons. */
  static String normaliseMac(String mac) {
    return mac.strip().toLowerCase(java.util.Locale.ROOT).replace('-', ':');
  }
}
