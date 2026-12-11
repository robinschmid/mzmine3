package io.github.mzmine.util.scans.similarity.impl.mzatlas;

/**
 * The exact score of one library spectrum as the mzatlas engine reports it for GC-EI identity
 * search, in the engine's {@code float} precision.
 *
 * @param cosine           the weighted cosine ({@code Match.score})
 * @param matched          matched peaks
 * @param explainedQuery   matched share of the query's weights
 * @param explainedLibrary matched share of the library spectrum's weights
 * @param reverse          the reverse cosine: query peaks without a match left out
 * @param composite        the Stein & Scott composite in NIST's form (nominal mass), else the
 *                         cosine
 * @param reverseComposite the composite of the reverse match (nominal mass), else the reverse
 *                         cosine
 * @param libraryPeaks     library peaks in the score
 * @param nominal          scored at nominal mass (composite)
 */
public record GcEiScore(float cosine, int matched, float explainedQuery, float explainedLibrary,
                        float reverse, float composite, float reverseComposite, int libraryPeaks,
                        boolean nominal) {

  /**
   * Weight of the composite in the engine's ranking {@code gc-ei-linear-v6}.
   */
  static final float RANK_COMPOSITE_WEIGHT = 0.925f;
  /**
   * Weight of the explained library intensity in {@code gc-ei-linear-v6}.
   */
  static final float RANK_EXPLAINED_LIBRARY_WEIGHT = 0.075f;

  static GcEiScore unmatched(final int libraryPeaks, final boolean nominal) {
    return new GcEiScore(0f, 0, 0f, 0f, 0f, 0f, 0f, libraryPeaks, nominal);
  }

  /**
   * NIST's identity match factor on the cosine's 0-1 scale (NIST MS Search shows it times 999):
   * the composite at nominal mass, else the squared cosine ({@code Match.match_factor}).
   */
  public float matchFactor() {
    return Math.min(1f, nominal ? composite : cosine * cosine);
  }

  /**
   * The reverse match factor (0-1) ({@code Match.reverse_match_factor}).
   */
  public float reverseMatchFactor() {
    return Math.min(1f, nominal ? reverseComposite : reverse * reverse);
  }

  /**
   * The engine's rank score of GC-EI identity search ({@code gc-ei-linear-v6}): 0.925 composite and
   * 0.075 explained library intensity, floored at 0.
   */
  public float rankScore() {
    return Math.max(0f,
        RANK_COMPOSITE_WEIGHT * composite + RANK_EXPLAINED_LIBRARY_WEIGHT * explainedLibrary);
  }
}
