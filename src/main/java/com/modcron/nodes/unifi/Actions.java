// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.kit.CallFailed;
import com.modcron.kit.KitAnswer;
import com.modcron.kit.KitRequest;
import com.modcron.node.NodeError;
import tools.jackson.databind.JsonNode;

/**
 * Sending something that changes the console: once, and never again once it may have arrived. When
 * the answer is lost, or cannot be read, the error says the action may have been carried out and to
 * look before sending it again.
 */
final class Actions {
  private Actions() {}

  /**
   * POSTs a body and reads the answer, if it has one.
   *
   * @param what the thing acted on, for the words ("the device Office AP")
   * @return the answer's JSON, or a missing node when the console sent none
   */
  static JsonNode post(Console console, String path, JsonNode body, String what)
      throws NodeError {
    try (KitAnswer a = console.send(KitRequest.post(path).json(body))) {
      try {
        return a.json();
      } catch (CallFailed | RuntimeException unreadable) {
        throw new NodeError(
            "UniFi answered "
                + a.status()
                + " but its answer could not be read ("
                + unreadable.getMessage()
                + "): the action may have been carried out on "
                + what
                + ". Check "
                + what
                + " before sending it again; it is never sent twice.",
            unreadable);
      }
    } catch (CallFailed f) {
      if (f.mayHaveBeenCarriedOut()) {
        throw new NodeError(
            f.getMessage()
                + ". The action may have been carried out on "
                + what
                + ": check "
                + what
                + " before sending it again.",
            f);
      }
      throw f;
    }
  }
}
