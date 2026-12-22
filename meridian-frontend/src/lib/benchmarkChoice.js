const STORAGE_KEY = "meridian_benchmark";

/** The ticker this person last chose to compare themselves with, or null. */
export function savedBenchmark() {
  try {
    return localStorage.getItem(STORAGE_KEY);
  } catch {
    return null;
  }
}

export function saveBenchmark(symbol) {
  try {
    localStorage.setItem(STORAGE_KEY, symbol);
  } catch {
    // storage unavailable: the choice just isn't remembered
  }
}
