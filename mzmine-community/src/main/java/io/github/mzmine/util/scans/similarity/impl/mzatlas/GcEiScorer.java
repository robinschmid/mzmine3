package io.github.mzmine.util.scans.similarity.impl.mzatlas;

import java.util.Arrays;
import org.jetbrains.annotations.NotNull;

/**
 * The exact GC-EI identity score of the mzatlas engine (profiles {@code gc-ei-lowres-v2} and
 * {@code gc-ei-highres-v2}, mzatlas doc 03 §3): greedy one-to-one alignment, best pair first, of
 * {@code m^1 × I^0.5} weighted peaks, the cosine, and for nominal mass the Stein & Scott composite
 * in NIST's form. Both sides are prepared alike: summed to integer m/z for nominal mass, then the
 * peaks below the lower m/z bound (the query's scan start) are left out of the match and the norms.
 * <p>
 * Intensities are read as {@code float}, as the engine stores them, so scores agree with the
 * engine to floating-point summation order.
 * <p>
 * One scorer holds the buffers of one thread; prepare the query once, then score each library
 * spectrum against it.
 */
final class GcEiScorer {

  /**
   * The m/z power of the identity weighting {@code m^a × I^b} (since 20 November 2026).
   */
  static final double MZ_POWER = 1d;
  /**
   * The intensity power of the identity weighting.
   */
  static final double INTENSITY_POWER = 0.5d;

  private final boolean nominal;
  private final double mzPower;
  private final double intensityPower;

  // integer sums scratch
  private long[] sortKeys = new long[0];
  private double[] sumMz = new double[0];
  private float[] sumIntensity = new float[0];

  // library side
  private final Side library = new Side();
  // pair search scratch
  private double[] pairContribution = new double[0];
  private int[] pairQuery = new int[0];
  private int[] pairLibrary = new int[0];
  private int[] pairOrder = new int[0];
  private int[] pairOrderScratch = new int[0];
  private boolean[] usedQuery = new boolean[0];
  private boolean[] usedLibrary = new boolean[0];
  // matched pairs (library m/z order for the ratio term)
  private int[] matchedQuery = new int[0];
  private int[] matchedLibrary = new int[0];

  /**
   * @param nominal sum both sides to integer m/z and compute the composite
   */
  GcEiScorer(final boolean nominal) {
    this(nominal, MZ_POWER, INTENSITY_POWER);
  }

  GcEiScorer(final boolean nominal, final double mzPower, final double intensityPower) {
    this.nominal = nominal;
    this.mzPower = mzPower;
    this.intensityPower = intensityPower;
  }

  boolean isNominal() {
    return nominal;
  }

  /**
   * One side of the score: its peaks in ascending m/z as the score sees them, their raw
   * intensities and weights, the norm and the sum of the weights.
   */
  static final class Side {

    double[] mz = new double[0];
    float[] intensity = new float[0];
    double[] weight = new double[0];
    int n;
    double norm;
    double total;

    private void ensure(final int capacity) {
      if (mz.length < capacity) {
        final int size = Math.max(capacity, mz.length * 2);
        mz = new double[size];
        intensity = new float[size];
        weight = new double[size];
      }
    }

    /**
     * @return a copy of the peaks: [0] m/z, [1] intensity
     */
    double[][] peaks() {
      final double[][] peaks = new double[2][n];
      for (int i = 0; i < n; i++) {
        peaks[0][i] = mz[i];
        peaks[1][i] = intensity[i];
      }
      return peaks;
    }
  }

  /**
   * The prepared query: its side and the tolerance window at each peak.
   */
  static final class PreparedQuery {

    final Side side = new Side();
    double[] window = new double[0];
    /**
     * Whether every window is narrower than 1 Da and both sides are integer m/z: then only equal
     * masses pair and the alignment is a merge.
     */
    boolean integerMerge;
  }

  /**
   * Prepare a query spectrum.
   *
   * @param mz        m/z values, any order
   * @param intensity intensities
   * @param n         number of peaks to read
   * @param minMz     lower m/z bound (scan start), 0 for none
   * @param tolerance window at each m/z
   * @param query     receives the prepared query
   */
  void prepareQuery(final double[] mz, final double[] intensity, final int n, final double minMz,
      @NotNull final Tolerance tolerance, @NotNull final PreparedQuery query) {
    prepare(mz, intensity, n, minMz, query.side);
    final Side side = query.side;
    if (query.window.length < side.n) {
      query.window = new double[Math.max(side.n, query.window.length * 2)];
    }
    boolean narrow = true;
    for (int i = 0; i < side.n; i++) {
      final double t = tolerance.window(side.mz[i]);
      query.window[i] = t;
      if (!(t >= 0 && t < 1d)) {
        narrow = false;
      }
    }
    query.integerMerge = nominal && narrow;
  }

  /**
   * Prepare one side: integer-m/z sums for nominal mass, then without the peaks below
   * {@code minMz}, weighted. Peaks without a positive intensity (and, under integer sums, without
   * a positive integer m/z) do not count.
   */
  void prepare(final double[] mz, final double[] intensity, final int n, final double minMz,
      @NotNull final Side side) {
    side.ensure(n);
    int count = 0;
    if (nominal) {
      count = nominalSums(mz, intensity, n);
      for (int i = 0; i < count; i++) {
        // reuse the sum buffers as input
        side.mz[i] = sumMz[i];
        side.intensity[i] = sumIntensity[i];
      }
    } else {
      // accurate mass: ascending m/z, as the engine's pair search requires no order but the
      // ratio term and matched signals read the library in m/z order
      final boolean ascending = isAscending(mz, n);
      if (ascending) {
        for (int i = 0; i < n; i++) {
          side.mz[i] = mz[i];
          side.intensity[i] = (float) intensity[i];
        }
      } else {
        ensureSortKeys(n);
        final Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
          order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Double.compare(mz[a], mz[b]));
        for (int i = 0; i < n; i++) {
          side.mz[i] = mz[order[i]];
          side.intensity[i] = (float) intensity[order[i]];
        }
      }
      count = n;
    }
    final boolean bounded = minMz > 0 || Double.isNaN(minMz);
    int kept = 0;
    double sumSquares = 0;
    double total = 0;
    for (int i = 0; i < count; i++) {
      final double peakMz = side.mz[i];
      if (bounded && !(peakMz >= minMz)) {
        continue;
      }
      // accurate mass keeps a peak without positive intensity, weighted zero, as the engine does
      final double w = weight(peakMz, side.intensity[i]);
      side.mz[kept] = peakMz;
      side.intensity[kept] = side.intensity[i];
      side.weight[kept] = w;
      sumSquares += w * w;
      total += w;
      kept++;
    }
    side.n = kept;
    side.norm = Math.sqrt(sumSquares);
    side.total = total;
  }

  private static boolean isAscending(final double[] mz, final int n) {
    for (int i = 1; i < n; i++) {
      if (!(mz[i - 1] <= mz[i])) {
        return false;
      }
    }
    return true;
  }

  private double weight(final double mz, final float intensity) {
    // a negative or NaN intensity weighs nothing
    final double i = intensity > 0f ? intensity : 0d;
    final double mp = mzPower == 0d ? 1d : (mzPower == 1d ? mz : Math.pow(mz, mzPower));
    final double ip = intensityPower == 1d ? i : Math.pow(i, intensityPower);
    return mp * ip;
  }

  private void ensureSortKeys(final int n) {
    if (sortKeys.length < n) {
      final int size = Math.max(n, sortKeys.length * 2);
      sortKeys = new long[size];
      sumMz = new double[size];
      sumIntensity = new float[size];
    }
  }

  /**
   * Integer-m/z sums (mzatlas doc 03 §3): each m/z rounded to the nearest integer, peaks without a
   * positive integer m/z or a positive intensity dropped, and the intensities of one integer summed
   * in input order. Writes ascending integers into {@link #sumMz}, {@link #sumIntensity}.
   *
   * @return the number of integers
   */
  int nominalSums(final double[] mz, final double[] intensity, final int n) {
    ensureSortKeys(n);
    // key: integer m/z in the high bits, input position in the low 24 bits (stable order)
    int count = 0;
    boolean sorted = true;
    long previous = Long.MIN_VALUE;
    for (int i = 0; i < n; i++) {
      final float value = (float) intensity[i];
      final double rounded = Math.round(mz[i]);
      if (!(rounded > 0 && value > 0f) || !Double.isFinite(mz[i])) {
        continue;
      }
      final long key = (((long) rounded) << 24) | i;
      if (key < previous) {
        sorted = false;
      }
      previous = key;
      sortKeys[count++] = key;
    }
    if (!sorted) {
      Arrays.sort(sortKeys, 0, count);
    }
    int out = -1;
    double sum = 0;
    long current = Long.MIN_VALUE;
    for (int k = 0; k < count; k++) {
      final long key = sortKeys[k];
      final long integer = key >>> 24;
      final float value = (float) intensity[(int) (key & 0xFFFFFF)];
      if (integer == current) {
        sum += value;
      } else {
        if (out >= 0) {
          sumIntensity[out] = (float) sum;
        }
        out++;
        current = integer;
        sumMz[out] = integer;
        sum = value;
      }
    }
    if (out >= 0) {
      sumIntensity[out] = (float) sum;
    }
    return out + 1;
  }

  double[] nominalSumMz() {
    return sumMz;
  }

  float[] nominalSumIntensity() {
    return sumIntensity;
  }

  /**
   * The library side of the last {@link #score} call.
   */
  Side library() {
    return library;
  }

  /**
   * Score one library spectrum against the prepared query.
   *
   * @param query     prepared by {@link #prepareQuery}
   * @param mz        library m/z values
   * @param intensity library intensities
   * @param n         number of library peaks
   * @param minMz     the query's lower m/z bound
   * @param pairs     whether to keep the matched pairs for {@link #matchedPairs()}
   */
  @NotNull
  GcEiScore score(@NotNull final PreparedQuery query, final double[] mz, final double[] intensity,
      final int n, final double minMz, final boolean pairs) {
    prepare(mz, intensity, n, minMz, library);
    return score(query, pairs);
  }

  private int nMatched;

  /**
   * @return [0] query, [1] library positions in the prepared sides of the last score, ascending by
   * library m/z
   */
  int[][] matchedPairs() {
    return new int[][]{Arrays.copyOf(matchedQuery, nMatched),
        Arrays.copyOf(matchedLibrary, nMatched)};
  }

  @NotNull
  private GcEiScore score(@NotNull final PreparedQuery prepared, final boolean keepPairs) {
    final Side query = prepared.side;
    final Side lib = library;
    nMatched = 0;
    if (query.norm == 0d || lib.norm == 0d) {
      return GcEiScore.unmatched(lib.n, nominal);
    }
    ensureMatched(Math.min(query.n, lib.n));
    double dot = 0, matchedQ = 0, matchedL = 0, matchedQSq = 0;
    int n = 0;
    if (prepared.integerMerge) {
      // integer m/z on both sides and windows below 1 Da: only equal masses pair, each peak at
      // most once, so the greedy alignment takes every pair; a merge finds them in m/z order
      int j = 0;
      for (int i = 0; i < query.n && j < lib.n; i++) {
        final double a = query.mz[i];
        while (j < lib.n && lib.mz[j] < a) {
          j++;
        }
        if (j < lib.n && lib.mz[j] == a) {
          final double wq = query.weight[i];
          final double wl = lib.weight[j];
          dot += wq * wl;
          matchedQ += wq;
          matchedL += wl;
          matchedQSq += wq * wq;
          matchedQuery[n] = i;
          matchedLibrary[n] = j;
          n++;
          j++;
        }
      }
    } else {
      final int pairCount = collectPairs(prepared);
      sortPairs(pairCount);
      ensureUsed(query.n, lib.n);
      for (int k = 0; k < pairCount; k++) {
        final int p = pairOrder[k];
        final int i = pairQuery[p];
        final int j = pairLibrary[p];
        if (usedQuery[i] || usedLibrary[j]) {
          continue;
        }
        usedQuery[i] = true;
        usedLibrary[j] = true;
        dot += pairContribution[p];
        final double wq = query.weight[i];
        matchedQ += wq;
        matchedL += lib.weight[j];
        matchedQSq += wq * wq;
        matchedQuery[n] = i;
        matchedLibrary[n] = j;
        n++;
      }
      sortMatchedByLibraryMz(n);
    }
    nMatched = n;

    final double cosine = dot / (query.norm * lib.norm);
    final float score = (float) cosine;
    final double normQMatched = Math.sqrt(matchedQSq);
    final double reverse = normQMatched > 0 ? dot / (normQMatched * lib.norm) : 0d;
    final float composite;
    final float reverseComposite;
    if (nominal) {
      final double dotTerm = cosine * cosine;
      final double reverseTerm = reverse * reverse;
      if (n < 2) {
        composite = (float) dotTerm;
        reverseComposite = (float) reverseTerm;
      } else {
        final double ratio = compositeRatio(query, lib, n);
        final double nq = query.n;
        composite = (float) ((nq * dotTerm + n * ratio) / (nq + n));
        reverseComposite = (float) ((reverseTerm + ratio) / 2d);
      }
    } else {
      composite = score;
      reverseComposite = (float) reverse;
    }
    return new GcEiScore(score, n, (float) (matchedQ / query.total),
        (float) (matchedL / lib.total), (float) reverse, composite, reverseComposite, lib.n,
        nominal);
  }

  /**
   * Stein & Scott composite ratio term: the mean, over consecutive matched peaks in library m/z
   * order, of how well the adjacent-peak weight ratios of query and library agree, each folded
   * into (0, 1]; 1 when no usable pair exists.
   */
  private double compositeRatio(final Side query, final Side lib, final int n) {
    double sum = 0;
    int pairs = 0;
    for (int k = 1; k < n; k++) {
      final double prevQ = query.weight[matchedQuery[k - 1]];
      final double curQ = query.weight[matchedQuery[k]];
      final double prevL = lib.weight[matchedLibrary[k - 1]];
      final double curL = lib.weight[matchedLibrary[k]];
      if (prevQ <= 0 || curQ <= 0 || prevL <= 0 || curL <= 0) {
        continue;
      }
      final double base = (curL / prevL) / (curQ / prevQ);
      sum += Math.min(base, 1d / base);
      pairs++;
    }
    return pairs == 0 ? 1d : sum / pairs;
  }

  /**
   * Every pair within the query peak's window, in the engine's generation order: query peaks
   * ascending, then library peaks ascending.
   */
  private int collectPairs(final PreparedQuery prepared) {
    final Side query = prepared.side;
    final Side lib = library;
    int count = 0;
    int start = 0;
    double previousLow = Double.NEGATIVE_INFINITY;
    for (int i = 0; i < query.n; i++) {
      final double a = query.mz[i];
      final double t = prepared.window[i];
      if (Double.isNaN(a) || Double.isNaN(t) || t < 0) {
        continue;
      }
      // the bounds only select which library peaks the predicate tests, with a margin far wider
      // than rounding; library ascending: resume the lower bound unless it went down
      final double margin = 1e-9 * (Math.abs(a) + t);
      final double low = a - t - margin;
      if (low < previousLow) {
        start = 0;
      }
      previousLow = low;
      while (start < lib.n && lib.mz[start] < low) {
        start++;
      }
      for (int j = start; j < lib.n; j++) {
        final double b = lib.mz[j];
        if (b > a + t + margin) {
          break;
        }
        if (Math.abs(a - b) <= t) {
          ensurePairs(count + 1);
          pairContribution[count] = query.weight[i] * lib.weight[j];
          pairQuery[count] = i;
          pairLibrary[count] = j;
          count++;
        }
      }
    }
    return count;
  }

  /**
   * Stable order of the pairs by contribution descending; NaN last.
   */
  private void sortPairs(final int count) {
    if (pairOrder.length < count) {
      pairOrder = new int[Math.max(count, pairOrder.length * 2)];
      pairOrderScratch = new int[pairOrder.length];
    }
    for (int k = 0; k < count; k++) {
      pairOrder[k] = k;
    }
    mergeSort(pairOrder, pairOrderScratch, 0, count);
  }

  private void mergeSort(final int[] a, final int[] tmp, final int from, final int to) {
    if (to - from < 16) {
      // insertion sort, stable
      for (int i = from + 1; i < to; i++) {
        final int v = a[i];
        int j = i - 1;
        while (j >= from && before(v, a[j])) {
          a[j + 1] = a[j];
          j--;
        }
        a[j + 1] = v;
      }
      return;
    }
    final int mid = (from + to) >>> 1;
    mergeSort(a, tmp, from, mid);
    mergeSort(a, tmp, mid, to);
    int i = from, j = mid, k = from;
    while (i < mid && j < to) {
      // take the right one only when strictly before: stable
      if (before(a[j], a[i])) {
        tmp[k++] = a[j++];
      } else {
        tmp[k++] = a[i++];
      }
    }
    while (i < mid) {
      tmp[k++] = a[i++];
    }
    while (j < to) {
      tmp[k++] = a[j++];
    }
    System.arraycopy(tmp, from, a, from, to - from);
  }

  /**
   * Whether pair x sorts strictly before pair y: larger contribution first, NaN last.
   */
  private boolean before(final int x, final int y) {
    final double cx = pairContribution[x];
    final double cy = pairContribution[y];
    final boolean nx = Double.isNaN(cx);
    final boolean ny = Double.isNaN(cy);
    if (nx || ny) {
      return !nx && ny;
    }
    return cx > cy;
  }

  private void sortMatchedByLibraryMz(final int n) {
    // insertion sort by library position = library m/z order (stable for equal m/z)
    for (int i = 1; i < n; i++) {
      final int q = matchedQuery[i];
      final int l = matchedLibrary[i];
      int j = i - 1;
      while (j >= 0 && library.mz[matchedLibrary[j]] > library.mz[l]) {
        matchedQuery[j + 1] = matchedQuery[j];
        matchedLibrary[j + 1] = matchedLibrary[j];
        j--;
      }
      matchedQuery[j + 1] = q;
      matchedLibrary[j + 1] = l;
    }
  }

  private void ensurePairs(final int count) {
    if (pairContribution.length < count) {
      final int size = Math.max(count, Math.max(64, pairContribution.length * 2));
      pairContribution = Arrays.copyOf(pairContribution, size);
      pairQuery = Arrays.copyOf(pairQuery, size);
      pairLibrary = Arrays.copyOf(pairLibrary, size);
    }
  }

  private void ensureUsed(final int nq, final int nl) {
    if (usedQuery.length < nq) {
      usedQuery = new boolean[Math.max(nq, usedQuery.length * 2)];
    } else {
      Arrays.fill(usedQuery, 0, nq, false);
    }
    if (usedLibrary.length < nl) {
      usedLibrary = new boolean[Math.max(nl, usedLibrary.length * 2)];
    } else {
      Arrays.fill(usedLibrary, 0, nl, false);
    }
  }

  private void ensureMatched(final int n) {
    if (matchedQuery.length < n) {
      final int size = Math.max(n, matchedQuery.length * 2);
      matchedQuery = new int[size];
      matchedLibrary = new int[size];
    }
  }

  /**
   * A fragment tolerance: the window at an m/z.
   */
  @FunctionalInterface
  interface Tolerance {

    double window(double mz);
  }
}
