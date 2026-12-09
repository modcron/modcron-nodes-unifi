// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

/** Help texts the UniFi node types share. */
final class Help {
  private Help() {}

  static final String CONSOLE =
      "The UniFi console to use. Create a UniFi console service under Services: it holds the"
          + " console's address and an API key. Nodes hold no key.";

  static final String SITE =
      "The site: its name, its id, or its internal reference (default). Empty is the console's only"
          + " site; with several sites the error names them. May use {{path}}.";

  static final String NOT_TRIED =
      " Not yet tried against a real console: its tests run against a stand-in made from"
          + " Ubiquiti's published API description.";

  static final String SIMULATED_READS = " When simulated it reads from the console as usual.";
}
