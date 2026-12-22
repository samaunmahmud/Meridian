// Sends a request that moves money so that it is done once, even when the answer gets lost.
//
// "No answer" doesn't mean "not done": the order may have been placed just before the connection dropped. Every try of
// one request carries the same key, and the server gives a key it has already seen its first answer back.

const WAITS_MS = [500, 1500];

// How long pressing the button again counts as the same try. Later than this it is a new order at a new price, not a
// retry. (The server remembers keys for a day.)
const SAME_TRY_MS = 10 * 60 * 1000;

export const NOT_CONFIRMED = "No answer from Meridian, so we can't tell if that went through. Check your connection and try again: it won't be done twice.";

// request -> { key, until }: what was sent but never answered.
const unanswered = new Map();

function newKey() {
  // randomUUID only exists on https and localhost.
  return crypto.randomUUID?.() ?? Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, "0")).join("");
}

// Some of each wait is random, so everyone cut off by one outage doesn't come back at the same instant.
const pause = (ms) => new Promise((done) => setTimeout(done, ms / 2 + Math.random() * (ms / 2)));

/** Nothing came back, or a proxy answered for a server that is down. A reason from Meridian itself is an answer. */
const wasLost = (err) => err.status === 0 || (err.status >= 502 && err.status <= 504 && !err.explained);

/**
 * @param request text that is the same only for the same request
 * @param send    sends it with the given key; rejects with an error that has a `status` (0 = no answer)
 */
export async function sendOnce(request, send) {
  const earlier = unanswered.get(request);
  const key = earlier && earlier.until > Date.now() ? earlier.key : newKey();
  for (let tries = 0; ; tries++) {
    try {
      const answer = await send(key);
      unanswered.delete(request);
      return answer;
    } catch (err) {
      const lost = wasLost(err);
      // After a 500 the work was most likely undone, but keep the key: if it wasn't, trying again is still safe.
      if (lost || err.status === 500) unanswered.set(request, { key, until: Date.now() + SAME_TRY_MS });
      else unanswered.delete(request);
      if (!lost) throw err;
      if (tries === WAITS_MS.length) {
        err.message = NOT_CONFIRMED;
        throw err;
      }
      await pause(WAITS_MS[tries]);
    }
  }
}
