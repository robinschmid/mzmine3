package io.github.mzmine.util.scans.similarity;

import io.github.mzmine.datamodel.DataPoint;
import java.util.List;
import java.util.function.IntPredicate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A search of query spectra against one list of library entries, prepared once by
 * {@link SpectralSimilarityFunction#prepareLibrarySearch} so that it can, for example, build an
 * index of the library before the first query. Thread safe: queries may run in parallel.
 */
public interface LibrarySpectralSearch {

  /**
   * The matches of one query spectrum.
   *
   * @param query       the query's data points; not modified
   * @param scanStartMz the lowest m/z the query's instrument scanned, or null if unknown
   * @param admitted    whether the caller's other filters (retention time, polarity, ...) admit
   *                    the entry at this index of the prepared list; a search with a candidate
   *                    limit tests it before an entry takes a place among the candidates
   * @return the matches that meet the similarity function's thresholds
   */
  @NotNull
  List<LibraryMatch> search(@NotNull DataPoint[] query, @Nullable Double scanStartMz,
      @NotNull IntPredicate admitted);

  /**
   * One match.
   *
   * @param entryIndex index of the library entry in the prepared list
   * @param similarity its similarity to the query
   */
  record LibraryMatch(int entryIndex, @NotNull SpectralSimilarity similarity) {

  }
}
