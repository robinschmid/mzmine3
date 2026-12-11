package io.github.mzmine.util.scans.similarity.impl.mzatlas;

import io.github.mzmine.parameters.impl.SimpleParameterSet;
import io.github.mzmine.parameters.parametertypes.ComboParameter;
import io.github.mzmine.parameters.parametertypes.IntegerParameter;

/**
 * Parameters of {@link MzatlasGcEiSpectralSimilarity}: the settings of an mzatlas GC-EI identity
 * search.
 */
public class MzatlasGcEiSpectralSimilarityParameters extends SimpleParameterSet {

  /**
   * NIST's default identity threshold.
   */
  public static final int DEFAULT_MIN_MATCH_FACTOR = 750;

  // decision: no "detect" choice; only callers that see the data (the unified spectral library
  // search) resolve GcEiMassResolution.DETECT and pass the result here
  public static final ComboParameter<GcEiMassResolution> resolution = new ComboParameter<>(
      "Mass resolution", """
      Nominal mass sums both spectra to integer m/z and scores by the composite of the cosine and \
      the agreement of neighboring signal ratios, as NIST MS Search does for nominal-mass libraries \
      such as NIST EI. High resolution matches signals within the fragment m/z tolerance and scores \
      by the cosine; use it only when the data and every library are high resolution.""",
      new GcEiMassResolution[]{GcEiMassResolution.NOMINAL, GcEiMassResolution.HIGH_RESOLUTION},
      GcEiMassResolution.NOMINAL);

  public static final IntegerParameter minMatchFactor = new IntegerParameter(
      "Minimum match factor", """
      Minimum identity match factor (0-999) of a reported match, as NIST MS Search reports it: \
      at nominal mass the composite, at high resolution the squared cosine, times 999. Default is \
      NIST's 750. The score is the match factor / 1000, as for mzatlas GC-EI matches.""",
      DEFAULT_MIN_MATCH_FACTOR, 0, 999);

  public MzatlasGcEiSpectralSimilarityParameters() {
    super(resolution, minMatchFactor);
  }
}
