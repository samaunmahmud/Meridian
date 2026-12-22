import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import RiskPanel from "./RiskPanel";
import { getRisk } from "../lib/api";
import { axeViolations } from "../test/axe";

vi.mock("../lib/api", () => ({ getRisk: vi.fn() }));

const DATA = {
  dailyReturns: 60,
  daysNeeded: 20,
  volatility: 24.37,
  sharpe: 1.2,
  sortino: -0.35,
  riskFreeRate: 0,
  drawdown: {
    max: -12.5,
    peakAt: "2026-10-01T15:00:00Z",
    troughAt: "2026-10-20T15:00:00Z",
    recoveredAt: null,
    current: -4,
    points: [
      { at: "2026-10-01T15:00:00Z", value: 0 },
      { at: "2026-10-20T15:00:00Z", value: -12.5 },
      { at: "2026-11-02T15:00:00Z", value: -4 },
    ],
  },
  benchmark: { symbol: "SPY", name: "SPDR S&P 500", beta: 1.3, volatility: 15.1 },
  checks: [
    { id: "LARGEST_HOLDING", passed: false, value: 41.2, limit: 25, symbol: "NVDA" },
    { id: "SPREAD", passed: false, value: 2.4, limit: 5, symbol: null },
    { id: "CRYPTO", passed: true, value: 6, limit: 20, symbol: null },
    { id: "FEES", passed: true, value: 0.13, limit: 1, symbol: null },
  ],
};

beforeEach(() => vi.clearAllMocks());
// For the whole file, not per test: a chart can finish rendering just after a test ends.
beforeAll(() => vi.stubGlobal("ResizeObserver", class { observe() {} unobserve() {} disconnect() {} }));
afterAll(() => vi.unstubAllGlobals());

describe("RiskPanel", () => {
  it("shows the figures, and says in words what the fall and beta mean", async () => {
    getRisk.mockResolvedValue(DATA);
    const { container } = render(<RiskPanel refreshKey={0} symbol="SPY" />);

    expect(await screen.findByText("24.37%")).toBeInTheDocument();
    expect(getRisk).toHaveBeenCalledWith("ALL", "SPY");
    expect(screen.getByText("Deepest fall").nextSibling).toHaveTextContent("−12.50%");
    expect(screen.getByText("Sharpe ratio").nextSibling).toHaveTextContent("1.20");
    expect(screen.getByText("Sortino ratio").nextSibling).toHaveTextContent("−0.35");
    expect(screen.getByRole("img")).toHaveAccessibleName(
      "Distance below the highest value so far. Fell 12.50% between 1 Oct 2026 and 20 Oct 2026. It is now 4.00% below its highest point."
    );
    expect(screen.getByText("When SPY moved 1%, your portfolio tended to move 1.30%.")).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });

  it("marks what is worth a look in words, and opens the stock behind it", async () => {
    getRisk.mockResolvedValue(DATA);
    const onSelect = vi.fn();
    render(<RiskPanel refreshKey={0} symbol="SPY" onSelect={onSelect} />);

    expect(await screen.findByText(/NVDA is 41.20% of your portfolio/)).toBeInTheDocument();
    expect(screen.getAllByText("Worth a look")).toHaveLength(2);
    expect(screen.getAllByText("Fine")).toHaveLength(2);

    await userEvent.click(screen.getByRole("button", { name: "Open NVDA" }));
    expect(onSelect).toHaveBeenCalledWith({ symbol: "NVDA" });
  });

  it("says how many days are missing instead of showing figures from too few", async () => {
    getRisk.mockResolvedValue({
      ...DATA, dailyReturns: 5, volatility: null, sharpe: null, sortino: null, checks: [],
      drawdown: { max: 0, peakAt: null, troughAt: null, recoveredAt: null, current: 0, points: [] },
      benchmark: { symbol: "SPY", name: "SPDR S&P 500", beta: null, volatility: null },
    });
    render(<RiskPanel refreshKey={0} symbol="SPY" />);

    expect(await screen.findByText(/need 20 days of returns; this window has 5\./)).toBeInTheDocument();
    expect(screen.getAllByText("—")).toHaveLength(3);
    expect(screen.getByText(/has not been below an earlier high/)).toBeInTheDocument();
    expect(screen.queryByRole("img")).not.toBeInTheDocument();
    expect(screen.queryByText(/tended to move/)).not.toBeInTheDocument();
    expect(screen.queryByText("How your money is spread now")).not.toBeInTheDocument();
  });

  it("copes with a brand-new account that has no history or benchmark", async () => {
    getRisk.mockResolvedValue({ ...DATA, dailyReturns: 0, volatility: null, sharpe: null, sortino: null, drawdown: null, benchmark: null, checks: [] });
    render(<RiskPanel refreshKey={0} symbol={null} />);
    expect(await screen.findByText(/this window has 0\./)).toBeInTheDocument();
    expect(screen.getAllByText("—")).toHaveLength(4);
  });

  it("asks again for another window or benchmark", async () => {
    getRisk.mockResolvedValue({ ...DATA, drawdown: { ...DATA.drawdown, recoveredAt: "2026-11-10T15:00:00Z" } });
    const { rerender } = render(<RiskPanel refreshKey={0} symbol="SPY" />);
    expect(await screen.findByText(/was back at its high by 10 Nov 2026\./)).toBeInTheDocument();

    await userEvent.click(screen.getByRole("button", { name: "3M" }));
    await waitFor(() => expect(getRisk).toHaveBeenLastCalledWith("3M", "SPY"));
    rerender(<RiskPanel refreshKey={0} symbol="QQQ" />);
    await waitFor(() => expect(getRisk).toHaveBeenLastCalledWith("3M", "QQQ"));
  });

  it("stays out of the way when the first request fails", async () => {
    getRisk.mockRejectedValue(new Error("down"));
    const { container } = render(<RiskPanel refreshKey={0} symbol="SPY" />);
    await waitFor(() => expect(container).toBeEmptyDOMElement());
  });
});
