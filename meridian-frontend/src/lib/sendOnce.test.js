import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { convertCurrency, createRecurringOrder, depositToWallet, placeOrder, replaceOrder, withdrawFromWallet } from "./api";
import { NOT_CONFIRMED } from "./sendOnce";

let answers;
let sent;

const ok = (body = {}) => () => Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));
const status = (code, body) => () => Promise.resolve(new Response(body ? JSON.stringify(body) : "<html>", { status: code }));
const dropped = () => Promise.reject(new TypeError("Failed to fetch"));

beforeEach(() => {
  vi.useFakeTimers();
  answers = [];
  sent = [];
  vi.stubGlobal("fetch", vi.fn((url, options) => {
    sent.push({ url, method: options.method, body: options.body, key: options.headers["Idempotency-Key"] });
    return answers.shift()();
  }));
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

/** Lets every wait pass and gives the answer, or the error. */
async function settle(promise) {
  const result = promise.catch((e) => e);
  await vi.runAllTimersAsync();
  return result;
}

const keys = () => new Set(sent.map((s) => s.key));

describe("an order whose answer got lost", () => {
  it("is sent again with the same key, and the buyer sees the first answer", async () => {
    answers = [dropped, ok({ id: 7 })];
    expect(await settle(placeOrder("AAA", "BUY", 1))).toEqual({ id: 7 });
    expect(sent).toHaveLength(2);
    expect(keys().size).toBe(1);
    expect(sent[0].key).toBeTruthy();
    expect(sent[1].body).toBe(sent[0].body);
  });

  it("is also sent again when the connection drops half-way through the answer", async () => {
    answers = [() => Promise.resolve({ ok: true, status: 200, text: () => Promise.reject(new TypeError("network error")) }), ok({ id: 8 })];
    expect(await settle(placeOrder("BBB", "BUY", 1))).toEqual({ id: 8 });
    expect(keys().size).toBe(1);
  });

  it("is also sent again when a proxy answers for a server that is restarting", async () => {
    answers = [status(502), status(503), ok({ id: 9 })];
    expect(await settle(placeOrder("CCC", "BUY", 1))).toEqual({ id: 9 });
    expect(keys().size).toBe(1);
  });

  it("gives up after three tries, says trying again is safe, and pressing Buy again uses the same key", async () => {
    answers = [dropped, dropped, dropped, ok({ id: 10 })];
    const err = await settle(placeOrder("DDD", "BUY", 1));
    expect(err.message).toBe(NOT_CONFIRMED);
    expect(sent).toHaveLength(3);

    await settle(placeOrder("DDD", "BUY", 1));
    expect(sent).toHaveLength(4);
    expect(keys().size).toBe(1);
  });

  it("is a new order if the button is pressed much later, or if it was changed", async () => {
    answers = [dropped, dropped, dropped, ok(), ok()];
    await settle(placeOrder("EEE", "BUY", 1));
    await settle(placeOrder("EEE", "BUY", 2));
    expect(keys().size).toBe(2);
    vi.setSystemTime(Date.now() + 11 * 60 * 1000);
    await settle(placeOrder("EEE", "BUY", 1));
    expect(keys().size).toBe(3);
  });
});

describe("an order that got an answer", () => {
  it("can be placed again on purpose", async () => {
    answers = [ok(), ok()];
    await settle(placeOrder("FFF", "BUY", 1));
    await settle(placeOrder("FFF", "BUY", 1));
    expect(keys().size).toBe(2);
  });

  it("isn't retried when it was refused, and the reason is shown", async () => {
    answers = [status(400, { message: "Insufficient funds" })];
    expect((await settle(placeOrder("GGG", "BUY", 1))).message).toBe("Insufficient funds");
    expect(sent).toHaveLength(1);
  });

  it("isn't retried when Meridian itself says the price is too old (503 with a reason)", async () => {
    answers = [status(503, { message: "The last price is too old to trade on" }), ok()];
    expect((await settle(placeOrder("HHH", "BUY", 1))).message).toBe("The last price is too old to trade on");
    expect(sent).toHaveLength(1);
    await settle(placeOrder("HHH", "BUY", 1));
    expect(keys().size).toBe(2);
  });

  it("isn't retried by itself after a server error, but pressing the button again uses the same key", async () => {
    answers = [status(500, { message: "Something went wrong. Please try again." }), ok()];
    await settle(placeOrder("III", "BUY", 1));
    expect(sent).toHaveLength(1);
    await settle(placeOrder("III", "BUY", 1));
    expect(keys().size).toBe(1);
  });
});

it("every request that moves money carries a key", async () => {
  answers = Array.from({ length: 6 }, () => ok());
  await settle(placeOrder("JJJ", "BUY", 1));
  await settle(replaceOrder(5, { quantity: 2 }));
  await settle(convertCurrency("USD", "EUR", 10));
  await settle(depositToWallet("USD", 10));
  await settle(withdrawFromWallet("USD", 10));
  await settle(createRecurringOrder("JJJ", 10, "WEEKLY", null));
  expect(sent.map((s) => s.method)).toEqual(["POST", "PUT", "POST", "POST", "POST", "POST"]);
  expect(sent.every((s) => s.key)).toBe(true);
  expect(keys().size).toBe(6);
});
