package io.github.mzmine.util;

import com.google.common.collect.Range;
import io.github.mzmine.datamodel.MassSpectrumType;
import io.github.mzmine.datamodel.PolarityType;
import io.github.mzmine.datamodel.RawDataFile;
import io.github.mzmine.datamodel.Scan;
import io.github.mzmine.datamodel.impl.SimpleScan;
import io.github.mzmine.project.impl.RawDataFileImpl;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class RawDataFileUtilsTest {

  @Test
  void lowestMs1ScanStartIsTheLowestStartOfTheMs1Scans() {
    Assertions.assertTrue(RawDataFileUtils.lowestMs1ScanStart(null).isEmpty());
    final RawDataFile file = new RawDataFileImpl("scan-start", null, null);
    Assertions.assertTrue(RawDataFileUtils.lowestMs1ScanStart(file).isEmpty());
    file.addScan(scan(file, 1, 1, Range.closed(50d, 500d), 60d));
    // without a declared scan range a scan reports its data range
    file.addScan(scan(file, 2, 1, null, 52d));
    // fragment scans do not count
    file.addScan(scan(file, 3, 2, Range.closed(20d, 300d), 25d));
    Assertions.assertEquals(50d, RawDataFileUtils.lowestMs1ScanStart(file).orElseThrow());
    file.addScan(scan(file, 4, 1, null, 45.5d));
    Assertions.assertEquals(45.5d, RawDataFileUtils.lowestMs1ScanStart(file).orElseThrow());
  }

  private static @NotNull Scan scan(@NotNull final RawDataFile file, final int number,
      final int msLevel, @Nullable final Range<Double> scanRange, final double lowestMz) {
    return new SimpleScan(file, number, msLevel, number, null,
        new double[]{lowestMz, lowestMz + 40}, new double[]{100, 50}, MassSpectrumType.CENTROIDED,
        PolarityType.POSITIVE, "", scanRange);
  }
}
