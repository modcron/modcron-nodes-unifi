// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import com.modcron.kit.PollingTrigger;
import com.modcron.node.NodeError;

/**
 * A failure in words that is not a plain call failure (a certificate that is not the trusted one, a
 * site that does not exist), carrying what kind of trouble a trigger should take it for.
 */
final class ConsoleError extends NodeError {
  private static final long serialVersionUID = 1L;

  private final PollingTrigger.Trouble trouble;

  ConsoleError(String what, PollingTrigger.Trouble trouble, Throwable cause) {
    super(what, cause);
    this.trouble = trouble;
  }

  PollingTrigger.Trouble trouble() {
    return trouble;
  }
}
