package io.github.mzmine.util.scans.similarity.impl.mzatlas;

import io.github.mzmine.datamodel.DataPoint;
import io.github.mzmine.datamodel.utils.UniqueIdSupplier;
import java.util.Collection;
import org.jetbrains.annotations.NotNull;

/**
 * The mass resolution GC-EI spectra are matched at, as the mzatlas engine decides per library:
 * nominal-mass libraries (NIST EI, most open GC-EI libraries) at integer m/z with the composite,
 * high-resolution libraries at their masses with the cosine. {@link #DETECT} is a setting for
 * callers that see the data; they resolve it with {@link #isHighResolution(Collection)}.
 */
public enum GcEiMassResolution implements UniqueIdSupplier {

  DETECT, NOMINAL, HIGH_RESOLUTION;

  /**
   * A peak m/z with digits below 0.01 (beyond rounding noise) marks high-resolution data.
   */
  private static final double HUNDREDTHS_NOISE = 0.01;

  /**
   * Whether spectra are matched at high resolution under this setting. {@link #DETECT} pools the
   * peaks of all spectra, which come from the same data.
   *
   * @param spectra the GC-EI spectra of the data, only read for {@link #DETECT}
   * @return true for high resolution, false for nominal mass
   */
  public boolean isHighResolution(@NotNull final Collection<DataPoint[]> spectra) {
    return switch (this) {
      case NOMINAL -> false;
      case HIGH_RESOLUTION -> true;
      case DETECT -> looksHighResolution(spectra);
    };
  }

  /**
   * True if at least half of all peaks carry m/z digits below 0.01: unit-resolution instruments
   * report integer or 0.1-step masses, high-resolution ones exact masses such as 91.0542.
   * <p>
   * TODO replace this guess with the resolution in the raw data files' metadata (mass analyzer or
   *  resolving power, e.g. the mzML instrument configuration), per raw data file. Digits show the
   *  precision of the written m/z, not its accuracy: a unit-resolution quadrupole whose software
   *  writes centroids with four decimals reads as high resolution here. It only matters once a
   *  high-resolution GC-EI library ships (mzatlas doc 03 §3); the current ones are nominal.
   *
   * @param spectra the spectra whose peaks are pooled
   * @return true if the peaks look high resolution, false without peaks
   */
  public static boolean looksHighResolution(@NotNull final Collection<DataPoint[]> spectra) {
    long peaks = 0;
    long precise = 0;
    for (final DataPoint[] spectrum : spectra) {
      for (final DataPoint peak : spectrum) {
        final double hundredths = peak.getMZ() * 100;
        if (Math.abs(hundredths - Math.rint(hundredths)) > HUNDREDTHS_NOISE) {
          precise++;
        }
        peaks++;
      }
    }
    return peaks > 0 && precise * 2 >= peaks;
  }

  @Override
  public @NotNull String toString() {
    return switch (this) {
      case DETECT -> "Detect from data";
      case NOMINAL -> "Nominal mass";
      case HIGH_RESOLUTION -> "High resolution";
    };
  }

  @Override
  public @NotNull String getUniqueID() {
    return switch (this) {
      case DETECT -> "detect";
      case NOMINAL -> "nominal";
      case HIGH_RESOLUTION -> "high_resolution";
    };
  }
}
