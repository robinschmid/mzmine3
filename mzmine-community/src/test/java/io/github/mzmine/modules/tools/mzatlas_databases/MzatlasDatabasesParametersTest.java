/*
 * Copyright (c) 2004-2026 The mzmine Development Team
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software
 * is furnished to do so, subject to the following conditions:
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.mzmine.modules.tools.mzatlas_databases.MzatlasSearchMemory.Mode;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

class MzatlasDatabasesParametersTest {

  @TempDir
  Path root;

  @Test
  void additionalFoldersAreOptionalAndSurviveTheConfiguration() throws Exception {
    final MzatlasDatabasesParameters parameters = new MzatlasDatabasesParameters();
    final List<String> errors = new ArrayList<>();
    assertArrayEquals(new File[0], parameters.getValue(MzatlasDatabasesParameters.additionalDirectories));
    assertTrue(parameters.checkParameterValues(errors, true), errors.toString());

    final File[] folders = {root.resolve("shared").toFile(), root.resolve("usb").toFile()};
    parameters.setParameter(MzatlasDatabasesParameters.additionalDirectories, folders);
    final Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .newDocument();
    final Element element = document.createElement("parameters");
    parameters.saveValuesToXML(element);
    final MzatlasDatabasesParameters loaded = new MzatlasDatabasesParameters();
    loaded.loadValuesFromXML(element);
    assertArrayEquals(folders,
        loaded.getValue(MzatlasDatabasesParameters.additionalDirectories));
    assertArrayEquals(folders, loaded.cloneParameterSet()
        .getValue(MzatlasDatabasesParameters.additionalDirectories));
    // a folder that is missing now (an unplugged drive) is kept
    assertTrue(loaded.checkParameterValues(errors, true), errors.toString());
  }

  @Test
  void searchMemoryDefaultsToAutoAndSurvivesTheConfiguration() throws Exception {
    final MzatlasDatabasesParameters parameters = new MzatlasDatabasesParameters();
    assertEquals(MzatlasSearchMemory.AUTO,
        parameters.getValue(MzatlasDatabasesParameters.searchMemory));
    assertEquals("auto", MzatlasSearchMemory.AUTO.engineArgument());

    for (final MzatlasSearchMemory memory : List.of(new MzatlasSearchMemory(Mode.ALL, 16d),
        new MzatlasSearchMemory(Mode.OFF, 16d), new MzatlasSearchMemory(Mode.CUSTOM, 24d))) {
      parameters.setParameter(MzatlasDatabasesParameters.searchMemory, memory);
      final Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
          .newDocument();
      final Element element = document.createElement("parameters");
      parameters.saveValuesToXML(element);
      final MzatlasDatabasesParameters loaded = new MzatlasDatabasesParameters();
      loaded.loadValuesFromXML(element);
      assertEquals(memory, loaded.getValue(MzatlasDatabasesParameters.searchMemory));
      assertEquals(memory,
          loaded.cloneParameterSet().getValue(MzatlasDatabasesParameters.searchMemory));
      final List<String> errors = new ArrayList<>();
      assertTrue(loaded.checkParameterValues(errors, true), errors.toString());
    }
  }

  @Test
  void keepLoadedDefaultsToTenMinutesAndSurvivesTheConfiguration() throws Exception {
    final MzatlasDatabasesParameters parameters = new MzatlasDatabasesParameters();
    assertEquals(MzatlasEngineKeepLoaded.TEN_MINUTES,
        parameters.getValue(MzatlasDatabasesParameters.keepLoaded));

    for (final MzatlasEngineKeepLoaded value : MzatlasEngineKeepLoaded.values()) {
      parameters.setParameter(MzatlasDatabasesParameters.keepLoaded, value);
      final Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
          .newDocument();
      final Element element = document.createElement("parameters");
      parameters.saveValuesToXML(element);
      final MzatlasDatabasesParameters loaded = new MzatlasDatabasesParameters();
      loaded.loadValuesFromXML(element);
      assertEquals(value, loaded.getValue(MzatlasDatabasesParameters.keepLoaded));
      assertEquals(value,
          loaded.cloneParameterSet().getValue(MzatlasDatabasesParameters.keepLoaded));
    }
  }

  @Test
  void onlyWhileMzmineIsOpenBeatsAndEveryTimeoutEnds() {
    // the engine's idle timeout; 0 would never close the engine
    assertEquals(List.of(60L, 600L, 3600L, 600L),
        Arrays.stream(MzatlasEngineKeepLoaded.values())
            .map(MzatlasEngineKeepLoaded::idleTimeoutSeconds).toList());
    assertEquals(List.of(MzatlasEngineKeepLoaded.WHILE_MZMINE_OPEN),
        Arrays.stream(MzatlasEngineKeepLoaded.values()).filter(MzatlasEngineKeepLoaded::heartbeat)
            .toList());
  }

  @Test
  void aCustomSearchMemoryNeedsAPositiveSize() {
    final MzatlasSearchMemoryParameter parameter = MzatlasDatabasesParameters.searchMemory.cloneParameter();
    final List<String> errors = new ArrayList<>();
    parameter.setValue(new MzatlasSearchMemory(Mode.CUSTOM, null));
    assertFalse(parameter.checkValue(errors));
    parameter.setValue(new MzatlasSearchMemory(Mode.CUSTOM, 0.1));
    assertFalse(parameter.checkValue(errors));
    // the size kept by another mode is not checked and not passed to the engine
    parameter.setValue(new MzatlasSearchMemory(Mode.AUTO, null));
    assertTrue(parameter.checkValue(errors));

    final MzatlasSearchMemory invalid = new MzatlasSearchMemory(Mode.CUSTOM, -1d);
    assertFalse(invalid.isValid());
    assertEquals("auto", invalid.engineArgument());
    assertTrue(MzatlasSearchMemory.AUTO.sameEngineSetting(new MzatlasSearchMemory(Mode.AUTO, 8d)));
    assertFalse(new MzatlasSearchMemory(Mode.CUSTOM, 8d).sameEngineSetting(
        new MzatlasSearchMemory(Mode.CUSTOM, 16d)));
  }

  @Test
  void aFileIsNotADatabaseFolder() throws IOException {
    final Path file = Files.writeString(root.resolve("manifest.json"), "{}");
    final MzatlasDatabaseDirectoriesParameter parameter = MzatlasDatabasesParameters.additionalDirectories.cloneParameter();
    parameter.setValue(new File[]{file.toFile()});
    final List<String> errors = new ArrayList<>();
    assertFalse(parameter.checkValue(errors));
    assertEquals(1, errors.size());
  }
}
