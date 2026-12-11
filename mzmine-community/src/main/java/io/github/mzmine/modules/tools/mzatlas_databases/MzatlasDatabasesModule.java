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

import io.github.mzmine.datamodel.MZmineProject;
import io.github.mzmine.modules.MZmineModuleCategory;
import io.github.mzmine.modules.MZmineRunnableModule;
import io.github.mzmine.parameters.ParameterSet;
import io.github.mzmine.taskcontrol.Task;
import io.github.mzmine.util.ExitCode;
import java.time.Instant;
import java.util.Collection;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The mzatlas database manager. Its parameters, the database folders and engine settings
 * ({@link MzatlasDatabasesParameters}), are kept with mzmine's configuration, so mzmine community
 * reads and extends them, for example when a dropped {@code .mzatlas} archive is installed
 * ({@link MzatlasArchiveInstallDialog}). The manager itself, a tab of mzmine pro, and the engine
 * actions are supplied by {@link MzatlasDatabasesHooks}.
 */
public class MzatlasDatabasesModule implements MZmineRunnableModule {

  public static final String NAME = "mzatlas databases";
  private static final String DESCRIPTION = """
      List, install, update, and remove the spectral databases searched by the mzatlas search \
      module, and choose additional folders the engine scans for databases.""";

  private static volatile @NotNull MzatlasDatabasesHooks hooks = new MzatlasDatabasesHooks() {
  };

  /**
   * Register the database manager and the engine actions; mzmine pro calls this at startup.
   *
   * @param databasesHooks the hooks used from now on
   */
  public static void setHooks(final @NotNull MzatlasDatabasesHooks databasesHooks) {
    hooks = databasesHooks;
  }

  /**
   * @return the registered hooks; without registration they do nothing
   */
  public static @NotNull MzatlasDatabasesHooks getHooks() {
    return hooks;
  }

  @Override
  public @NotNull ExitCode runModule(@NotNull final MZmineProject project,
      @NotNull final ParameterSet parameters, @NotNull final Collection<Task> tasks,
      @NotNull final Instant moduleCallDate) {
    hooks.showDatabaseManager();
    return ExitCode.OK;
  }

  @Override
  public @NotNull String getDescription() {
    return DESCRIPTION;
  }

  @Override
  public @NotNull MZmineModuleCategory getModuleCategory() {
    return MZmineModuleCategory.TOOLS;
  }

  @Override
  public @NotNull String getName() {
    return NAME;
  }

  @Override
  public @Nullable Class<? extends ParameterSet> getParameterSetClass() {
    return MzatlasDatabasesParameters.class;
  }
}
