import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import TradePanel from "./TradePanel";
import { getTickers, placeOrder } from "../lib/api";
import { showToast } from "../lib/toast";

vi.mock("../lib/api", () => ({
  getMarketStatus: vi.fn(() => Promise.resolve({ stocks: { open: true, nextClose: null }, crypto: { open: true } })),
  getTickers: vi.fn(() => Promise.resolve([{ symbol: "NVDA", name: "NVIDIA Corporation" }])),
  getPrices: vi.fn(() => Promise.resolve([{ price: 120 }])),
  getWallets: vi.fn(() =>
    Promise.resolve([
      { currency: "USD", balance: 10000, reserved: 0, available: 10000 },
      { currency: "EUR", balance: 1000, reserved: 183.6456, available: 816.3544 },
      { currency: "GBP", balance: 0, reserved: 0, available: 0 },
    ])
  ),
  getFxRates: vi.fn(() => Promise.resolve([{ baseCurrency: "EUR", quoteCurrency: "USD", rate: 1.1 }])),
  placeOrder: vi.fn(),
}));
vi.mock("../lib/toast", () => ({ showToast: vi.fn() }));

beforeEach(() => vi.clearAllMocks());

// [symbol picker, wallet picker] and [quantity, limit/stop price] once loaded
const pickers = () => screen.getAllByRole("combobox");
const numbers = () => screen.getAllByRole("spinbutton");

async function renderPanel(props = {}) {
  const onOrderPlaced = vi.fn();
  render(<TradePanel onOrderPlaced={onOrderPlaced} refreshKey={0} {...props} />);
  await screen.findByRole("option", { name: /EUR/ }); // wallets have loaded
  return onOrderPlaced;
}

describe("TradePanel: paying from a wallet", () => {
  it("offers the wallet picker for limit orders too, listing AVAILABLE balances", async () => {
    await renderPanel();
    await userEvent.click(screen.getByRole("button", { name: "Limit" }));

    const options = within(pickers()[1]).getAllByRole("option").map((o) => o.textContent);
    expect(options).toEqual([
      "USD — $10,000.00 available",
      "EUR — €816.35 available", // 1,000 minus 183.65 held by an open order
      "GBP — £0.00 available",
    ]);
    expect(screen.queryByText(/settle in USD/)).not.toBeInTheDocument();
  });

  it("says how much a EUR limit buy will reserve, and that the final amount follows the rate", async () => {
    await renderPanel();
    await userEvent.click(screen.getByRole("button", { name: "Limit" }));
    await userEvent.selectOptions(pickers()[1], "EUR");
    await userEvent.clear(numbers()[0]);
    await userEvent.type(numbers()[0], "2");
    await userEvent.type(numbers()[1], "100");

    // $200 + $1.00 commission = $201; 201 / (1.10 x 0.995) = €183.65
    expect(screen.getByText(/Reserves/)).toBeInTheDocument();
    expect(screen.getByText("€183.65")).toBeInTheDocument();
    expect(screen.getByText(/Held until the order fills or you cancel it/)).toBeInTheDocument();
    expect(screen.getByText(/follows the exchange rate when it fills/)).toBeInTheDocument();
  });

  it("wording for a market order is an estimate, not a reservation", async () => {
    await renderPanel();
    await userEvent.selectOptions(pickers()[1], "EUR");

    expect(screen.getByText(/Est\. you pay/)).toBeInTheDocument();
    expect(screen.queryByText(/Reserves/)).not.toBeInTheDocument();
    expect(screen.queryByText(/follows the exchange rate when it fills/)).not.toBeInTheDocument();
  });

  it("shows no conversion estimate when paying in USD", async () => {
    await renderPanel();
    await userEvent.click(screen.getByRole("button", { name: "Limit" }));
    await userEvent.type(numbers()[1], "100");

    expect(screen.queryByText(/Reserves/)).not.toBeInTheDocument();
    expect(screen.queryByText(/conversion spread/)).not.toBeInTheDocument();
  });

  it("places the order with the chosen wallet and confirms which wallet it is pending against", async () => {
    placeOrder.mockResolvedValue({ status: "PENDING", type: "BUY", quantity: 2, symbol: "NVDA", settlementCurrency: "EUR" });
    const onOrderPlaced = await renderPanel();
    await userEvent.click(screen.getByRole("button", { name: "Limit" }));
    await userEvent.selectOptions(pickers()[1], "EUR");
    await userEvent.clear(numbers()[0]);
    await userEvent.type(numbers()[0], "2");
    await userEvent.type(numbers()[1], "100");

    await userEvent.click(screen.getByRole("button", { name: "Buy NVDA" }));

    expect(placeOrder).toHaveBeenCalledWith("NVDA", "BUY", 2, "LIMIT", 100, null, "EUR", null);
    expect(showToast).toHaveBeenCalledWith("success", "Limit order placed: buy 2 NVDA (from your EUR wallet)");
    expect(onOrderPlaced).toHaveBeenCalled();
  });

  it("sends no currency for a plain USD order", async () => {
    placeOrder.mockResolvedValue({ status: "FILLED", type: "BUY", quantity: 1, symbol: "NVDA", price: 120 });
    await renderPanel();

    await userEvent.click(screen.getByRole("button", { name: "Buy NVDA" }));

    expect(placeOrder).toHaveBeenCalledWith("NVDA", "BUY", 1, "MARKET", null, null, null, null);
  });

  it("shows the server's refusal, for example not enough money", async () => {
    placeOrder.mockRejectedValue(new Error("Insufficient EUR balance: need 183.6456 but only 100 available"));
    await renderPanel();
    await userEvent.selectOptions(pickers()[1], "EUR");

    await userEvent.click(screen.getByRole("button", { name: "Buy NVDA" }));

    expect(showToast).toHaveBeenCalledWith("error", "Insufficient EUR balance: need 183.6456 but only 100 available");
  });
});

describe("TradePanel: opened for a particular stock", () => {
  it("keeps that stock when the list of stocks arrives after it", async () => {
    let resolveTickers;
    getTickers.mockImplementationOnce(() => new Promise((r) => (resolveTickers = r)));
    render(<TradePanel onOrderPlaced={vi.fn()} refreshKey={0} prefill={{ symbol: "BTC", type: "SELL", nonce: 1 }} />);

    resolveTickers([
      { symbol: "NVDA", name: "NVIDIA Corporation" },
      { symbol: "BTC", name: "Bitcoin" },
    ]);

    expect(await screen.findByRole("button", { name: "Sell BTC" })).toBeInTheDocument();
    expect(pickers()[0]).toHaveValue("BTC");
  });
});

describe("TradePanel: opened from a suggested trade", () => {
  it("fills in the side and the quantity as a market order", async () => {
    await renderPanel({ prefill: { symbol: "NVDA", type: "SELL", quantity: 10.015, nonce: 2 } });
    expect(await screen.findByRole("button", { name: "Sell NVDA" })).toBeInTheDocument();
    expect(numbers()[0]).toHaveValue(10.015);
  });
});

describe("TradePanel: trailing stop", () => {
  it("is sell-only, explains where the stop starts, and sends the trail", async () => {
    placeOrder.mockResolvedValue({
      id: 9, symbol: "NVDA", type: "SELL", kind: "TRAILING_STOP", status: "PENDING", quantity: 2, stopPrice: 108, trailPercent: 10,
    });
    const onOrderPlaced = await renderPanel();

    expect(screen.getByRole("button", { name: "Trailing" })).toBeDisabled(); // buying is selected
    await userEvent.click(screen.getByRole("button", { name: "Sell" }));
    await userEvent.click(screen.getByRole("button", { name: "Trailing" }));

    const trail = screen.getByLabelText("Trail (%)");
    await userEvent.clear(trail);
    await userEvent.type(trail, "10");
    expect(screen.getByText(/The stop starts at \$108\.00 and rises as the price does/)).toBeInTheDocument();

    await userEvent.clear(numbers()[0]);
    await userEvent.type(numbers()[0], "2");
    await userEvent.click(screen.getByRole("button", { name: "Sell NVDA" }));

    expect(placeOrder).toHaveBeenCalledWith("NVDA", "SELL", 2, "TRAILING_STOP", null, null, null, 10);
    expect(showToast).toHaveBeenCalledWith("success", "Trailing stop placed: sell 2 NVDA (stop now $108.00)");
    expect(onOrderPlaced).toHaveBeenCalled();
  });
});

describe("TradePanel: the amount and what it adds up to", () => {
  it("shows what the shares are worth and a total with the commission", async () => {
    await renderPanel();
    await userEvent.clear(screen.getByLabelText("Quantity"));
    await userEvent.type(screen.getByLabelText("Quantity"), "2");

    expect(screen.getByLabelText("Quantity")).toHaveAccessibleDescription("≈ $240.00");
    const summary = screen.getByText("Est. total").closest("dl");
    expect(within(summary).getByText("Last price").nextElementSibling).toHaveTextContent("$120.00");
    expect(within(summary).getByText("Est. commission").nextElementSibling).toHaveTextContent("$1.00");
    expect(within(summary).getByText("Est. total").nextElementSibling).toHaveTextContent("$241.00");

    await userEvent.click(screen.getByRole("button", { name: "Sell" }));
    expect(within(summary).getByText("Est. you get").nextElementSibling).toHaveTextContent("$239.00");
  });
});

describe("TradePanel: take-profit and stop-loss", () => {
  const filled = { status: "FILLED", type: "BUY", kind: "MARKET", symbol: "NVDA", quantity: 1, price: 120 };

  it("sends both exits with a buy, and starts clean afterwards", async () => {
    placeOrder.mockResolvedValue(filled);
    await renderPanel();
    await userEvent.click(screen.getByRole("checkbox", { name: "Set a take-profit or stop-loss" }));
    expect(screen.getByRole("button", { name: "Buy NVDA" })).toBeDisabled(); // ticked, but no price yet
    await userEvent.type(screen.getByLabelText("Take-profit at"), "140");
    await userEvent.type(screen.getByLabelText("Stop-loss at"), "110");
    await userEvent.click(screen.getByRole("button", { name: "Buy NVDA" }));

    expect(placeOrder).toHaveBeenCalledWith("NVDA", "BUY", 1, "MARKET", null, null, null, null, { takeProfitPrice: 140, stopLossPrice: 110 });
    expect(showToast).toHaveBeenCalledWith("success", "Bought 1 NVDA @ $120.00, exits in place");
    expect(screen.getByRole("checkbox")).not.toBeChecked();
  });

  it("asks a sell only for the half it doesn't have", async () => {
    placeOrder.mockResolvedValue({ ...filled, status: "PENDING", type: "SELL", kind: "LIMIT" });
    await renderPanel();
    await userEvent.click(screen.getByRole("button", { name: "Sell" }));
    expect(screen.queryByRole("checkbox")).not.toBeInTheDocument(); // a market sell is over at once
    await userEvent.click(screen.getByRole("button", { name: "Limit" }));
    await userEvent.type(screen.getByLabelText("Limit price"), "140");
    await userEvent.click(screen.getByRole("checkbox", { name: "Also sell if the price falls" }));
    expect(screen.queryByLabelText("Take-profit at")).not.toBeInTheDocument();
    await userEvent.type(screen.getByLabelText("Stop-loss at"), "110");
    await userEvent.click(screen.getByRole("button", { name: "Sell NVDA" }));

    expect(placeOrder).toHaveBeenCalledWith("NVDA", "SELL", 1, "LIMIT", 140, null, null, null, { stopLossPrice: 110 });
    expect(showToast).toHaveBeenCalledWith("success", "Limit order placed: sell 1 NVDA, with a linked stop-loss");
  });
});
