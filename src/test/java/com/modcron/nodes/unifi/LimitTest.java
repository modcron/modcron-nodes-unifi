// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.unifi;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.kit.testing.SmallHeap;
import org.junit.jupiter.api.Test;

/**
 * The limit test: on the smallest server (a 128 MB heap, working memory as a server sizes it), two
 * at once, UniFi List reading the most it may (10,000 clients) and UniFi In watching 4,000 and told
 * of 1,000 joining, end in a result or a refusal in words, never an exit; and UniFi In sends every
 * event once.
 */
class LimitTest {

  @Test
  void aListOfTenThousandAndAWatchOfFourThousandAtOnceOnA128MbHeap() throws Exception {
    SmallHeap.Result r = SmallHeap.run(TwoAtTheLimit.class);
    System.out.println(r.output());
    assertThat(r.outOfMemory()).as(r.output()).isFalse();
    assertThat(r.exitCode()).as(r.output()).isZero();
  }
}
