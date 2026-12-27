import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import StrategyLab from "./StrategyLab";
import { getTickers, searchLab } from "../lib/api";
import { labAnswer, patternlessMarket } from "../demo/strategyLab";
import { axeViolations } from "../test/axe";

vi.mock("../lib/api", () => ({ getTickers: vi.fn(), searchLab: vi.fn() }));

// A real answer, not a hand-written one, so these tests also notice if the two sides stop fitting together.
const real = labAnswer({ dates: null, closes: patternlessMarket(1, 700), families: ["MOMENTUM"] });
const answer = (changes = {}) => ({ ...real, ...changes });
const luck = { ...real, verdict: "LUCK", luck: { ...real.luck, pValue: 0.34 } };
const pattern = { ...real, verdict: "PATTERN", luck: { ...real.luck, pValue: 0.002 } };
const tooFew = { ...real, verdict: "NOT_ENOUGH", days: 120, from: null, to: null, best: null, hold: null, luck: null, overfit: null, holdOut: null };

const TICKERS = [
  { symbol: "NVDA", name: "NVIDIA", assetType: "STOCK" },
  { symbol: "SPY", name: "S&P 500 ETF", assetType: "STOCK" },
  { symbol: "BTC", name: "Bitcoin", assetType: "CRYPTO" },
];

beforeEach(() => {
  getTickers.mockResolvedValue(TICKERS);
  searchLab.mockResolvedValue(luck);
});
afterEach(() => vi.resetAllMocks());

const lastSearch = () => searchLab.mock.calls.at(-1)[0];
const heading = (name) => screen.findByRole("heading", { name });

describe("the strategy lab", () => {
  it("opens on a market with nothing in it, and says the winner was luck", async () => {
    render(<StrategyLab />);

    expect(await heading("Luck would do this")).toBeInTheDocument();
    expect(lastSearch()).toEqual({ seed: 19, families: ["TREND", "MOMENTUM", "REVERSION", "BREAKOUT"], costBps: 25, searches: 1 });
    expect(screen.getByText(/at least as well 34 times in 100/)).toBeInTheDocument();
    expect(screen.getByText(/luck is all there was to find/)).toBeInTheDocument();
  });

  it("calls a pass on a patternless market a false alarm, not a discovery", async () => {
    searchLab.mockResolvedValue(pattern);
    render(<StrategyLab />);

    expect(await heading("A false alarm")).toBeInTheDocument();
    expect(screen.getByText(/1 made-up market in 20/)).toBeInTheDocument();
  });

  it("searches a share, and leaves out crypto, which has no recorded days", async () => {
    const user = userEvent.setup();
    render(<StrategyLab />);
    await heading("Luck would do this");
    searchLab.mockResolvedValue(pattern);

    await user.click(screen.getByRole("button", { name: "A share" }));
    const share = screen.getByRole("combobox", { name: "Share" });
    expect(share).toHaveValue("SPY");
    expect(screen.queryByRole("option", { name: /Bitcoin/ })).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Run the search" }));

    expect(await heading("More than luck, on these prices")).toBeInTheDocument();
    expect(lastSearch()).toMatchObject({ symbol: "SPY", searches: 1 });
    expect(screen.getByText(/not a promise about what comes next/)).toBeInTheDocument();
  });

  it("counts different searches of the same prices, and not the same one asked twice", async () => {
    const user = userEvent.setup();
    render(<StrategyLab />);
    await heading("Luck would do this");
    const search = () => user.click(screen.getByRole("button", { name: "Run the search" }));

    await search();
    await waitFor(() => expect(searchLab).toHaveBeenCalledTimes(2));
    expect(lastSearch().searches).toBe(1);

    await waitFor(() => expect(screen.getByRole("button", { name: "Run the search" })).toBeEnabled());
    await user.click(screen.getByRole("checkbox", { name: "Breakout" }));
    await search();
    await waitFor(() => expect(searchLab).toHaveBeenCalledTimes(3));
    expect(lastSearch().searches).toBe(2);

    // Fresh prices are a fresh question.
    await waitFor(() => expect(screen.getByRole("button", { name: "Make a new market" })).toBeEnabled());
    await user.click(screen.getByRole("button", { name: "Make a new market" }));
    await waitFor(() => expect(searchLab).toHaveBeenCalledTimes(4));
    expect(lastSearch()).toMatchObject({ seed: 20, searches: 1 });
  });

  it("says when the bar has been raised, and to what", async () => {
    searchLab.mockResolvedValue(answer({ verdict: "LUCK", luck: { ...real.luck, searches: 4, bar: 0.0125 } }));
    render(<StrategyLab />);

    expect(await screen.findByText(/This is search 4 of the same prices/)).toHaveTextContent("the bar is now 1.3 in 100 instead of 5");
  });

  it("reads a price file and searches it", async () => {
    const user = userEvent.setup();
    render(<StrategyLab />);
    await heading("Luck would do this");

    await user.click(screen.getByRole("button", { name: "My file" }));
    expect(screen.getByRole("button", { name: "Run the search" })).toBeDisabled();
    await user.upload(screen.getByLabelText("Choose a CSV file"), new File(["Date,Adj Close\n2025-01-02,10\n2025-01-03,11\n2025-01-06,null"], "spy.csv", { type: "text/csv" }));

    expect(await screen.findByText(/spy.csv: 2 days from the “Adj Close” column, 1 rows/)).toBeInTheDocument();
    searchLab.mockResolvedValue(tooFew);
    await user.click(screen.getByRole("button", { name: "Run the search" }));

    expect(await heading("Not enough days to judge")).toBeInTheDocument();
    expect(screen.getByText(/leave 120 days to test on/)).toBeInTheDocument();
    expect(lastSearch().prices).toEqual([{ date: "2025-01-02", close: 10 }, { date: "2025-01-03", close: 11 }]);
  });

  it("says what is wrong with a file it cannot read", async () => {
    const user = userEvent.setup();
    render(<StrategyLab />);
    await user.click(screen.getByRole("button", { name: "My file" }));
    await user.upload(screen.getByLabelText("Choose a CSV file"), new File(["rent,900"], "bills.csv", { type: "text/csv" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("needs a column called Date");
  });

  it("warns about a split and a gap before showing figures they would spoil", async () => {
    searchLab.mockResolvedValue({ ...luck, warnings: { jumps: [{ date: "2024-06-10", changePercent: -90 }], gaps: 2 } });
    render(<StrategyLab />);

    expect(await screen.findByText(/moved −90% on 10 Jun 2024/)).toBeInTheDocument();
    expect(screen.getByText(/2 stretches of more than a week/)).toBeInTheDocument();
  });

  it("shows the reason and a way to try again when a search fails", async () => {
    const user = userEvent.setup();
    searchLab.mockRejectedValueOnce(new Error("The lab is busy with other searches."));
    render(<StrategyLab />);

    expect(await screen.findByRole("alert")).toHaveTextContent("The lab is busy");
    await user.click(screen.getByRole("button", { name: "Try again" }));
    expect(await heading("Luck would do this")).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("will not search with no ideas chosen", async () => {
    const user = userEvent.setup();
    render(<StrategyLab />);
    await heading("Luck would do this");
    for (const box of screen.getAllByRole("checkbox")) await user.click(box);

    expect(screen.getByRole("button", { name: "Run the search" })).toBeDisabled();
    expect(screen.getByText("Choose at least one idea.")).toBeInTheDocument();
  });

  it.each([["luck", luck], ["a pattern", pattern], ["too few days", tooFew]])("has no accessibility violations showing %s", async (_, result) => {
    searchLab.mockResolvedValue(result);
    const { container } = render(<StrategyLab />);
    await waitFor(() => expect(screen.getByRole("button", { name: "Run the search" })).toBeEnabled());

    expect(await axeViolations(container)).toEqual([]);
  });
});
