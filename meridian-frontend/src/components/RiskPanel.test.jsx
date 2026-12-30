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
  tail: {
    tailPercent: 2.5,
    daysUsed: 60,
    daysNeeded: 40,
    observed: { valueAtRisk: 2.09, expectedShortfall: 3.12 },
    normal: { valueAtRisk: 1.76, expectedShortfall: 2.05 },
    tenDayShortfall: 9.88,
    backtest: null,
    backtestDaysNeeded: 310,
  },
  checks: [
    { id: "LARGEST_HOLDING", verdict: "FAILED", value: 41.2, limit: 25, symbol: "NVDA", note: null },
    { id: "SPREAD", verdict: "FAILED", value: 2.4, limit: 5, symbol: null, note: null },
    { id: "CRYPTO", verdict: "PASSED", value: 6, limit: 20, symbol: null, note: null },
    { id: "FEES", verdict: "PASSED", value: 0.13, limit: 1, symbol: null, note: null },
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

    expect(await screen.findByText(/NVDA is at least 41.20% of your money/)).toBeInTheDocument();
    expect(screen.getAllByText("Worth a look")).toHaveLength(2);
    expect(screen.getAllByText("Fine")).toHaveLength(2);

    await userEvent.click(screen.getByRole("button", { name: "Open NVDA" }));
    expect(onSelect).toHaveBeenCalledWith({ symbol: "NVDA" });
  });

  it("says a concentration check cannot be answered rather than guessing", async () => {
    getRisk.mockResolvedValue({
      ...DATA,
      checks: [
        { id: "LARGEST_HOLDING", verdict: "UNKNOWN", value: 12.5, limit: 25, symbol: "SPY",
          note: "26.02% of the money is inside funds whose contents are not loaded, so this could be as much as 38.52%." },
        { id: "SPREAD", verdict: "UNKNOWN", value: 2.96, limit: 5, symbol: null,
          note: "Somewhere between 2.96 and 7.08 companies, because the contents of a fund held are not loaded." },
      ],
    });
    render(<RiskPanel refreshKey={0} symbol="SPY" />);

    expect(await screen.findAllByText("Can't tell yet")).toHaveLength(2);
    // The reason replaces the sentence, so the panel never states a figure it cannot stand behind.
    expect(screen.getByText(/could be as much as 38.52%/)).toBeInTheDocument();
    expect(screen.getByText(/Somewhere between 2.96 and 7.08 companies/)).toBeInTheDocument();
    expect(screen.queryByText("Fine")).toBeNull();
    expect(screen.queryByText("Worth a look")).toBeNull();
    // An unanswered check offers no "open the stock" shortcut: there is nothing to act on yet.
    expect(screen.queryByRole("button", { name: "Open SPY" })).toBeNull();
  });

  it("still reads an older reply that carried a boolean and no verdict", async () => {
    getRisk.mockResolvedValue({
      ...DATA,
      checks: [{ id: "CRYPTO", passed: false, value: 44, limit: 20, symbol: null }],
    });
    render(<RiskPanel refreshKey={0} symbol="SPY" />);

    expect(await screen.findByText("Worth a look")).toBeInTheDocument();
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

  it("says what a bad day costs, and how much kinder the bell curve is", async () => {
    getRisk.mockResolvedValue(DATA);
    const { container } = render(<RiskPanel refreshKey={0} symbol="SPY" />);

    expect(await screen.findByText("Bad day starts at")).toBeInTheDocument();
    expect(screen.getByText("Bad day starts at").nextSibling).toHaveTextContent("2.09%");
    expect(screen.getByText("Average bad day").nextSibling).toHaveTextContent("3.12%");
    expect(screen.getByText(/A bell curve fitted to the same days puts the average bad day at 2.05%/)).toHaveTextContent(
      "1.07% kinder than what happened"
    );
    expect(screen.getByText(/the average works out at 9.88%/)).toBeInTheDocument();
    // Sixty days cannot test the figure, and the panel says so rather than implying it has been tested.
    expect(screen.getByText(/needs 310 days of returns/)).toBeInTheDocument();
    expect(screen.queryByText("How often it was wrong")).not.toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
  });

  it("reports each of the three tests when there are enough days to run them", async () => {
    getRisk.mockResolvedValue({
      ...DATA,
      tail: {
        ...DATA.tail,
        daysUsed: 420,
        backtest: {
          days: 170, breaches: 14, expectedBreaches: 4.25, windowDays: 250,
          countStatistic: 12.4, countOk: false,
          clusterStatistic: 0.9, clusterOk: true,
          shortfallZ: -1.4, shortfallOk: false,
        },
      },
    });
    const { container } = render(<RiskPanel refreshKey={0} symbol="SPY" />);

    expect(await screen.findByText("How often it was wrong")).toBeInTheDocument();
    expect(screen.getByText(/14 of 170 days fell further than the figure, against 4.25 expected/)).toHaveTextContent(
      "Too far out to be luck"
    );
    expect(screen.getByText(/The days it missed were spread out/)).toBeInTheDocument();
    expect(screen.getByText(/the losses were deeper than the average above said/)).toBeInTheDocument();
    expect(screen.getAllByText("Does not hold up")).toHaveLength(2);
    expect(screen.getAllByText("Holds up")).toHaveLength(1);
    expect(await axeViolations(container)).toEqual([]);
  });

  it("says a tail needs more days rather than showing one from too few", async () => {
    getRisk.mockResolvedValue({
      ...DATA,
      tail: { ...DATA.tail, daysUsed: 12, observed: null, normal: null, tenDayShortfall: null },
    });
    render(<RiskPanel refreshKey={0} symbol="SPY" />);

    expect(await screen.findByText(/need 40 days of returns before there is a tail to average/)).toHaveTextContent(
      "this window has 12"
    );
    expect(screen.queryByText("Bad day starts at")).not.toBeInTheDocument();
  });

  it("drops the depth test when nothing ever breached", async () => {
    getRisk.mockResolvedValue({
      ...DATA,
      tail: {
        ...DATA.tail,
        daysUsed: 420,
        backtest: {
          days: 170, breaches: 0, expectedBreaches: 4.25, windowDays: 250,
          countStatistic: 8.6, countOk: false,
          clusterStatistic: 0, clusterOk: true,
          shortfallZ: null, shortfallOk: true,
        },
      },
    });
    render(<RiskPanel refreshKey={0} symbol="SPY" />);

    expect(await screen.findByText(/0 of 170 days fell further/)).toBeInTheDocument();
    // Nothing breached, so there is nothing to say about how deep the misses were.
    expect(screen.queryByText("How deep the misses were")).not.toBeInTheDocument();
  });
});
