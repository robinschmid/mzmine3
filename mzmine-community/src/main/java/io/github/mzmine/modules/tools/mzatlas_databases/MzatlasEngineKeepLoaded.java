/*
 * Copyright (c) 2004-2026 The mzmine Development Team
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 */

package io.github.mzmine.modules.tools.mzatlas_databases;

import io.github.mzmine.datamodel.utils.UniqueIdSupplier;
import org.jetbrains.annotations.NotNull;

/**
 * How long the mzatlas engine keeps its databases loaded after the last search or lookup. Once it
 * closed, the next search starts it again and takes a few seconds longer. The engine reads this
 * setting when it starts.
 */
public enum MzatlasEngineKeepLoaded implements UniqueIdSupplier {
  ONE_MINUTE, TEN_MINUTES, ONE_HOUR,
  /** mzmine keeps the engine alive with a heartbeat until it closes. */
  WHILE_MZMINE_OPEN;

  /** The setting of a new configuration. */
  public static final MzatlasEngineKeepLoaded DEFAULT = TEN_MINUTES;

  /**
   * The engine's idle timeout: seconds without requests after which it closes. With
   * {@link #WHILE_MZMINE_OPEN} the heartbeat keeps it running; this is how long it stays after
   * mzmine closed.
   */
  public long idleTimeoutSeconds() {
    return switch (this) {
      case ONE_MINUTE -> 60;
      case TEN_MINUTES, WHILE_MZMINE_OPEN -> 600;
      case ONE_HOUR -> 3600;
    };
  }

  /** Whether mzmine sends the engine a heartbeat for as long as it runs. */
  public boolean heartbeat() {
    return this == WHILE_MZMINE_OPEN;
  }

  @Override
  public @NotNull String getUniqueID() {
    return switch (this) {
      case ONE_MINUTE -> "1min";
      case TEN_MINUTES -> "10min";
      case ONE_HOUR -> "1h";
      case WHILE_MZMINE_OPEN -> "while_mzmine_open";
    };
  }

  @Override
  public String toString() {
    return switch (this) {
      case ONE_MINUTE -> "1 min after use";
      case TEN_MINUTES -> "10 min after use";
      case ONE_HOUR -> "1 h after use";
      case WHILE_MZMINE_OPEN -> "While mzmine is open";
    };
  }
}
