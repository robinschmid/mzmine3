package io.github.mzmine.util.scans.similarity.impl.mzatlas;

import java.util.Arrays;
import java.util.function.IntPredicate;
import org.jetbrains.annotations.NotNull;

/**
 * Candidate generation of the mzatlas engine for nominal-mass GC-EI identity search (mzatlas doc
 * 03 §2c, nominal index format v6), built in memory from library spectra.
 * <p>
 * Each library spectrum is summed to integer m/z and stored, per integer mass, as one byte: its
 * {@code I^0.5} relative to the spectrum's largest, quantized to 1-255. A query adds, per mass,
 * the bytes of every spectrum times an integer coefficient (its {@code m^1 × I^0.5} weight times
 * the mass, scaled so a sum fits 32 bits) and counts the masses each spectrum shares. A spectrum's
 * approximate score is the cosine of the stored bytes; the spectra sharing at least
 * {@code minShared} masses are ranked by it (then by position) and the best {@code cap} are the
 * candidates of the exact rescore. The caller's filter is tested only for a spectrum that would
 * enter the candidates, so filtered spectra never take a place under the cap.
 * <p>
 * Integer arithmetic makes the candidates independent of the block size and the thread, as in
 * the engine. Common masses are dense byte columns, the rest sorted lists of row and byte.
 */
final class NominalGcEiIndex {

  /**
   * Rows accumulated together; their sums stay in the cache.
   */
  static final int BLOCK_ROWS = 16_384;
  /**
   * A mass present in at least 1/8 of the rows is a dense byte column.
   */
  private static final int DENSE_DIVISOR = 8;
  /**
   * Largest integer mass indexed; higher masses only count in the exact rescore.
   */
  static final int MAX_MASS = 65_535;
  /**
   * Largest sum of a query's coefficients, so a row's sum stays at or below 2^32 - 1.
   */
  private static final long COEFFICIENT_BUDGET = 0xFFFF_FFFFL / 255;
  /**
   * The engine's GC-EI index build tolerance; the window is the looser of it and the search
   * tolerance.
   */
  static final double BUILD_TOLERANCE_DA = 0.01;

  private final int rows;
  /**
   * Inverse norm of each row for the {@code m^1} weighting.
   */
  private final float[] inverseNorms;
  /**
   * Per mass: index of its dense column, or -1.
   */
  private final int[] denseIndex;
  /**
   * Per mass: start of its sparse postings ({@code mass + 1} is the end).
   */
  private final int[] sparseOffsets;
  private final byte[] dense;
  private final int[] sparseRows;
  private final byte[] sparseBytes;
  private final int masses;

  private NominalGcEiIndex(final int rows, final float[] inverseNorms, final int[] denseIndex,
      final int[] sparseOffsets, final byte[] dense, final int[] sparseRows,
      final byte[] sparseBytes, final int masses) {
    this.rows = rows;
    this.inverseNorms = inverseNorms;
    this.denseIndex = denseIndex;
    this.sparseOffsets = sparseOffsets;
    this.dense = dense;
    this.sparseRows = sparseRows;
    this.sparseBytes = sparseBytes;
    this.masses = masses;
  }

  int rows() {
    return rows;
  }

  /**
   * Memory held by the index.
   */
  long bytes() {
    return 4L * inverseNorms.length + 4L * denseIndex.length + 4L * sparseOffsets.length
        + dense.length + 4L * sparseRows.length + sparseBytes.length;
  }

  /**
   * The source of the library spectra: row {@code row}'s raw peaks.
   */
  interface Spectra {

    int size();

    /**
     * @return the number of peaks written into {@code buffers}, which grow as needed
     */
    int peaks(int row, @NotNull PeakBuffers buffers);
  }

  /**
   * Reusable peak buffers.
   */
  static final class PeakBuffers {

    double[] mz = new double[256];
    double[] intensity = new double[256];

    void ensure(final int n) {
      if (mz.length < n) {
        mz = new double[Math.max(n, mz.length * 2)];
        intensity = new double[mz.length];
      }
    }
  }

  /**
   * Build the index of all library spectra.
   */
  @NotNull
  static NominalGcEiIndex build(@NotNull final Spectra spectra) {
    final int rows = spectra.size();
    final GcEiScorer sums = new GcEiScorer(true);
    final PeakBuffers buffers = new PeakBuffers();
    // first pass: each row's masses and bytes, flat
    final int[] rowStart = new int[rows + 1];
    char[] flatMass = new char[Math.max(16, rows * 64)];
    byte[] flatByte = new byte[flatMass.length];
    final float[] inverseNorms = new float[rows];
    final int[] df = new int[MAX_MASS + 1];
    int total = 0;
    int maxMass = 0;
    double[] weights = new double[256];
    for (int row = 0; row < rows; row++) {
      rowStart[row] = total;
      final int n = spectra.peaks(row, buffers);
      final int count = sums.nominalSums(buffers.mz, buffers.intensity, n);
      final double[] mz = sums.nominalSumMz();
      final float[] intensity = sums.nominalSumIntensity();
      if (weights.length < count) {
        weights = new double[Math.max(count, weights.length * 2)];
      }
      double largest = 0;
      int kept = 0;
      for (int i = 0; i < count; i++) {
        if (mz[i] > MAX_MASS) {
          continue;
        }
        final double w = Math.sqrt(intensity[i]);
        weights[i] = w;
        largest = Math.max(largest, w);
        kept++;
      }
      if (kept == 0 || !(largest > 0) || !Double.isFinite(largest)) {
        continue;
      }
      if (flatMass.length < total + kept) {
        final int size = Math.max(total + kept, flatMass.length + (flatMass.length >> 1));
        flatMass = Arrays.copyOf(flatMass, size);
        flatByte = Arrays.copyOf(flatByte, size);
      }
      long sumOfSquares = 0;
      for (int i = 0; i < count; i++) {
        if (mz[i] > MAX_MASS) {
          continue;
        }
        final int mass = (int) mz[i];
        final int b = (int) Math.max(1d, Math.min(255d, Math.round(255d * weights[i] / largest)));
        flatMass[total] = (char) mass;
        flatByte[total] = (byte) b;
        total++;
        df[mass]++;
        maxMass = Math.max(maxMass, mass);
        final long first = (long) mass * b;
        sumOfSquares += first * first;
      }
      inverseNorms[row] = sumOfSquares == 0 ? 0f : (float) (1d / Math.sqrt((double) sumOfSquares));
    }
    rowStart[rows] = total;

    // dense columns for common masses, sorted lists for the rest
    final int masses = maxMass + 1;
    final int[] denseIndex = new int[masses];
    final int[] sparseOffsets = new int[masses + 1];
    int denseCount = 0;
    int sparseCount = 0;
    for (int mass = 0; mass < masses; mass++) {
      final boolean isDense = df[mass] > 0 && (long) df[mass] * DENSE_DIVISOR >= rows;
      if (isDense) {
        denseIndex[mass] = denseCount++;
      } else {
        denseIndex[mass] = -1;
      }
      sparseOffsets[mass] = sparseCount;
      if (!isDense) {
        sparseCount += df[mass];
      }
    }
    sparseOffsets[masses] = sparseCount;
    final byte[] dense = new byte[Math.multiplyExact(denseCount, rows)];
    final int[] sparseRows = new int[sparseCount];
    final byte[] sparseBytes = new byte[sparseCount];
    final int[] fill = Arrays.copyOf(sparseOffsets, masses);
    for (int row = 0; row < rows; row++) {
      for (int k = rowStart[row]; k < rowStart[row + 1]; k++) {
        final int mass = flatMass[k];
        final int column = denseIndex[mass];
        if (column >= 0) {
          dense[column * rows + row] = flatByte[k];
        } else {
          final int at = fill[mass]++;
          sparseRows[at] = row;
          sparseBytes[at] = flatByte[k];
        }
      }
    }
    return new NominalGcEiIndex(rows, inverseNorms, denseIndex, sparseOffsets, dense, sparseRows,
        sparseBytes, masses);
  }

  private boolean present(final int mass) {
    return mass >= 0 && mass < masses && (denseIndex[mass] >= 0
        || sparseOffsets[mass + 1] > sparseOffsets[mass]);
  }

  /**
   * Per-thread scratch of candidate selection.
   */
  static final class Scratch {

    final int[] sums = new int[BLOCK_ROWS];
    final int[] shared = new int[BLOCK_ROWS];
    final byte[] hit = new byte[BLOCK_ROWS];
    // query plan
    int[] termMass = new int[64];
    int[] termCoefficient = new int[64];
    boolean[] termCounts = new boolean[64];
    int[] termCursor = new int[64];
    // windows that count their shared rows in a presence pass: columns per window, flat
    int[] presenceStart = new int[64];
    int[] presenceMass = new int[64];
    int[] presenceCursor = new int[64];
    // entries (mass, window, value)
    long[] entryKey = new long[64];
    double[] entryValue = new double[64];
    int[] windowSize = new int[64];
    boolean[] exclusive = new boolean[64];
    // heap of candidates
    int[] heapRow = new int[0];
    float[] heapScore = new float[0];

    void ensureEntries(final int n) {
      if (entryKey.length < n) {
        final int size = Math.max(n, entryKey.length * 2);
        entryKey = Arrays.copyOf(entryKey, size);
        entryValue = Arrays.copyOf(entryValue, size);
      }
    }

    void ensureTerms(final int n) {
      if (termMass.length < n) {
        final int size = Math.max(n, termMass.length * 2);
        termMass = new int[size];
        termCoefficient = new int[size];
        termCounts = new boolean[size];
        termCursor = new int[size];
      }
    }

    void ensureWindows(final int n) {
      if (windowSize.length < n) {
        final int size = Math.max(n, windowSize.length * 2);
        windowSize = new int[size];
        exclusive = new boolean[size];
        presenceStart = new int[size + 1];
      }
    }

    void ensurePresence(final int n) {
      if (presenceMass.length < n) {
        final int size = Math.max(n, presenceMass.length * 2);
        presenceMass = Arrays.copyOf(presenceMass, size);
        presenceCursor = Arrays.copyOf(presenceCursor, size);
      }
    }

    void ensureHeap(final int cap) {
      if (heapRow.length < cap) {
        heapRow = new int[cap];
        heapScore = new float[cap];
      }
    }
  }

  /**
   * The candidates of a query.
   *
   * @param query     the query's integer masses ascending (after its lower m/z bound) and their
   *                  intensities
   * @param n         number of query masses
   * @param tolerance search tolerance
   * @param minShared shared masses a candidate needs
   * @param cap       most candidates, 0 for all
   * @param admitted  the caller's filter, tested before a row enters the candidates
   * @param scratch   per-thread scratch
   * @return candidate rows, best approximate score first (then ascending row)
   */
  int[] candidates(final double[] query, final float[] intensity, final int n,
      @NotNull final GcEiScorer.Tolerance tolerance, final int minShared, final int cap,
      @NotNull final IntPredicate admitted, @NotNull final Scratch scratch) {
    // the query's m^1 × I^0.5 weights and norm
    double sumSquares = 0;
    scratch.ensureWindows(n);
    final double[] weight = new double[n];
    for (int i = 0; i < n; i++) {
      final double w = query[i] * Math.sqrt(intensity[i]);
      weight[i] = w;
      sumSquares += w * w;
    }
    final double norm = Math.sqrt(sumSquares);
    if (!(Double.isFinite(norm) && norm > 0)) {
      return new int[0];
    }
    // (column mass, window, value) for every column a window reaches
    int entries = 0;
    boolean ordered = true;
    long previous = Long.MIN_VALUE;
    for (int window = 0; window < n; window++) {
      final double mass = query[window];
      final double t = Math.max(BUILD_TOLERANCE_DA, tolerance.window(mass));
      final int before = entries;
      if (!Double.isNaN(t) && t >= 0 && masses > 1) {
        final double low = Math.max(1d, Math.ceil(mass - t));
        final double high = Math.min(masses - 1, Math.floor(mass + t));
        for (int column = (int) low; column <= high; column++) {
          if (!present(column)) {
            continue;
          }
          scratch.ensureEntries(entries + 1);
          final long key = ((long) column << 32) | window;
          if (key < previous) {
            ordered = false;
          }
          previous = key;
          scratch.entryKey[entries] = key;
          scratch.entryValue[entries] = weight[window] * column;
          entries++;
        }
      }
      scratch.windowSize[window] = entries - before;
      scratch.exclusive[window] = false;
    }
    if (entries == 0) {
      return new int[0];
    }
    if (!ordered) {
      sortEntries(scratch, entries);
    }
    // merge entries per column: value, windows, first window
    int terms = 0;
    scratch.ensureTerms(entries);
    final double[] termValue = new double[entries];
    final int[] termWindows = new int[entries];
    final int[] termFirst = new int[entries];
    for (int e = 0; e < entries; e++) {
      final int column = (int) (scratch.entryKey[e] >>> 32);
      final int window = (int) scratch.entryKey[e];
      if (terms > 0 && scratch.termMass[terms - 1] == column) {
        termValue[terms - 1] += scratch.entryValue[e];
        termWindows[terms - 1]++;
      } else {
        scratch.termMass[terms] = column;
        termValue[terms] = scratch.entryValue[e];
        termWindows[terms] = 1;
        termFirst[terms] = window;
        terms++;
      }
    }
    double totalValue = 0;
    for (int t = 0; t < terms; t++) {
      totalValue += termValue[t];
    }
    final long budget = COEFFICIENT_BUDGET - terms;
    final double lambda = budget / totalValue;
    if (!(Double.isFinite(lambda) && lambda > 0)) {
      return new int[0];
    }
    for (int t = 0; t < terms; t++) {
      final boolean counts = termWindows[t] == 1 && scratch.windowSize[termFirst[t]] == 1;
      if (counts) {
        scratch.exclusive[termFirst[t]] = true;
      }
      scratch.termCounts[t] = counts;
      scratch.termCoefficient[t] = (int) Math.max(1L, (long) Math.floor(termValue[t] * lambda));
    }
    // every other window counts its shared rows in a presence pass
    int presence = 0;
    int presenceWindows = 0;
    for (int window = 0; window < n; window++) {
      if (scratch.exclusive[window] || scratch.windowSize[window] == 0) {
        continue;
      }
      scratch.presenceStart[presenceWindows++] = presence;
      for (int e = 0; e < entries; e++) {
        if ((int) scratch.entryKey[e] == window) {
          scratch.ensurePresence(presence + 1);
          scratch.presenceMass[presence++] = (int) (scratch.entryKey[e] >>> 32);
        }
      }
    }
    scratch.presenceStart[presenceWindows] = presence;
    final double scale = 1d / (lambda * norm);

    // sparse cursors
    for (int t = 0; t < terms; t++) {
      scratch.termCursor[t] = sparseOffsets[scratch.termMass[t]];
    }
    for (int p = 0; p < presence; p++) {
      scratch.presenceCursor[p] = sparseOffsets[scratch.presenceMass[p]];
    }

    final int threshold = Math.min(minShared, 255);
    final int limit = cap <= 0 ? rows : Math.min(cap, rows);
    scratch.ensureHeap(limit);
    int heapSize = 0;
    final int[] sums = scratch.sums;
    final int[] shared = scratch.shared;
    for (int blockStart = 0; blockStart < rows; blockStart += BLOCK_ROWS) {
      final int len = Math.min(BLOCK_ROWS, rows - blockStart);
      final int blockEnd = blockStart + len;
      Arrays.fill(sums, 0, len, 0);
      Arrays.fill(shared, 0, len, 0);
      for (int t = 0; t < terms; t++) {
        final int mass = scratch.termMass[t];
        final int coefficient = scratch.termCoefficient[t];
        final int column = denseIndex[mass];
        if (column >= 0) {
          final int offset = column * rows + blockStart;
          if (scratch.termCounts[t]) {
            for (int r = 0; r < len; r++) {
              final int b = dense[offset + r] & 0xFF;
              sums[r] += coefficient * b;
              shared[r] += b != 0 ? 1 : 0;
            }
          } else {
            for (int r = 0; r < len; r++) {
              sums[r] += coefficient * (dense[offset + r] & 0xFF);
            }
          }
        } else {
          int cursor = scratch.termCursor[t];
          final int end = sparseOffsets[mass + 1];
          final boolean counts = scratch.termCounts[t];
          while (cursor < end && sparseRows[cursor] < blockEnd) {
            final int r = sparseRows[cursor] - blockStart;
            sums[r] += coefficient * (sparseBytes[cursor] & 0xFF);
            if (counts) {
              shared[r]++;
            }
            cursor++;
          }
          scratch.termCursor[t] = cursor;
        }
      }
      for (int w = 0; w < presenceWindows; w++) {
        final byte[] hit = scratch.hit;
        Arrays.fill(hit, 0, len, (byte) 0);
        for (int p = scratch.presenceStart[w]; p < scratch.presenceStart[w + 1]; p++) {
          final int mass = scratch.presenceMass[p];
          final int column = denseIndex[mass];
          if (column >= 0) {
            final int offset = column * rows + blockStart;
            for (int r = 0; r < len; r++) {
              if (dense[offset + r] != 0) {
                hit[r] = 1;
              }
            }
          } else {
            int cursor = scratch.presenceCursor[p];
            final int end = sparseOffsets[mass + 1];
            while (cursor < end && sparseRows[cursor] < blockEnd) {
              hit[sparseRows[cursor] - blockStart] = 1;
              cursor++;
            }
            scratch.presenceCursor[p] = cursor;
          }
        }
        for (int r = 0; r < len; r++) {
          shared[r] += hit[r];
        }
      }
      // selection: (score desc, row asc), the caller's filter only for rows entering
      for (int r = 0; r < len; r++) {
        final int sum = sums[r];
        if (sum == 0 || shared[r] < threshold) {
          continue;
        }
        final int row = blockStart + r;
        final float score = (float) (Integer.toUnsignedLong(sum) * (double) inverseNorms[row]
            * scale);
        if (Float.isNaN(score) || score <= 0f) {
          continue;
        }
        final boolean full = heapSize >= limit;
        if (full && !better(score, row, scratch.heapScore[0], scratch.heapRow[0])) {
          continue;
        }
        if (!admitted.test(row)) {
          continue;
        }
        if (!full) {
          heapPush(scratch, heapSize++, row, score);
        } else {
          heapReplaceTop(scratch, heapSize, row, score);
        }
      }
    }
    // best first
    final int[] order = new int[heapSize];
    final long[] keys = new long[heapSize];
    for (int i = 0; i < heapSize; i++) {
      // larger score first, then smaller row: sort ascending by (-score bits, row)
      final int bits = Float.floatToIntBits(scratch.heapScore[i]);
      // positive floats order like their bits; invert for descending
      keys[i] = ((long) (Integer.MAX_VALUE - bits) << 32) | scratch.heapRow[i];
    }
    Arrays.sort(keys);
    for (int i = 0; i < heapSize; i++) {
      order[i] = (int) keys[i];
    }
    return order;
  }

  private static void sortEntries(final Scratch scratch, final int entries) {
    final Integer[] order = new Integer[entries];
    for (int i = 0; i < entries; i++) {
      order[i] = i;
    }
    final long[] keys = Arrays.copyOf(scratch.entryKey, entries);
    final double[] values = Arrays.copyOf(scratch.entryValue, entries);
    Arrays.sort(order, (a, b) -> Long.compare(keys[a], keys[b]));
    for (int i = 0; i < entries; i++) {
      scratch.entryKey[i] = keys[order[i]];
      scratch.entryValue[i] = values[order[i]];
    }
  }

  /**
   * Whether (score, row) ranks before (otherScore, otherRow): larger score, then smaller row.
   */
  private static boolean better(final float score, final int row, final float otherScore,
      final int otherRow) {
    return score > otherScore || (score == otherScore && row < otherRow);
  }

  // max-heap of the worst candidate at the top

  private static void heapPush(final Scratch s, final int size, final int row, final float score) {
    int i = size;
    s.heapRow[i] = row;
    s.heapScore[i] = score;
    while (i > 0) {
      final int parent = (i - 1) >>> 1;
      // move up while worse than the parent
      if (better(s.heapScore[parent], s.heapRow[parent], s.heapScore[i], s.heapRow[i])) {
        swap(s, i, parent);
        i = parent;
      } else {
        break;
      }
    }
  }

  private static void heapReplaceTop(final Scratch s, final int size, final int row,
      final float score) {
    s.heapRow[0] = row;
    s.heapScore[0] = score;
    int i = 0;
    while (true) {
      final int left = 2 * i + 1;
      if (left >= size) {
        break;
      }
      final int right = left + 1;
      int worst = left;
      if (right < size && better(s.heapScore[left], s.heapRow[left], s.heapScore[right],
          s.heapRow[right])) {
        worst = right;
      }
      if (better(s.heapScore[i], s.heapRow[i], s.heapScore[worst], s.heapRow[worst])) {
        swap(s, i, worst);
        i = worst;
      } else {
        break;
      }
    }
  }

  private static void swap(final Scratch s, final int a, final int b) {
    final int row = s.heapRow[a];
    s.heapRow[a] = s.heapRow[b];
    s.heapRow[b] = row;
    final float score = s.heapScore[a];
    s.heapScore[a] = s.heapScore[b];
    s.heapScore[b] = score;
  }
}
