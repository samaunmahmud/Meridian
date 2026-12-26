import { render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import RealReturnPanel from "./RealReturnPanel";
import { getRealReturn } from "../lib/api";
import { axeViolations } from "../test/axe";

vi.mock("../lib/api", () => ({ getRealReturn: vi.fn() }));

/** Somebody who paid in over time and is behind the index on identical cash flows. */
const BEHIND = {
  from: "2023-01-10",
  to: "2026-12-24",
  moneyWeighted: 4.21,
  unique: true,
  timeWeighted: 6.88,
  matched: {
    symbol: "SPY",
    name: "S&P 500 ETF",
    moneyWeighted: 11.47,
    wouldBeWorth: 38210.5,
    difference: -7.26,
    missed: 0,
  },
  paidIn: 30000,
  takenOut: 2000,
  nowWorth: 32400,
  profit: 4400,
  headline:
    "Your money compounded at 4.21% a year. The same money, on the same days, in SPY would have" +
    " compounded at 11.47% — you are behind by 7.26 points a year.",
  notes: [
    "The gap between your return and the investments' own return is not a score for your timing.",
    "This is a paper-trading account.",
  ],
};

afterEach(() => vi.resetAllMocks());

describe("what your money earned", () => {
  it("shows the three numbers apart, each labelled with the question it answers", async () => {
    getRealReturn.mockResolvedValue(BEHIND);
    render(<RealReturnPanel />);

    expect(await screen.findByText("+4.21%")).toBeInTheDocument();
    expect(screen.getByText("+6.88%")).toBeInTheDocument();
    expect(screen.getByText("+11.47%")).toBeInTheDocument();

    // Reading two of these as the same quantity is the whole mistake, so each says what it answers.
    expect(screen.getByText(/counting every payment in on the day you made it/)).toBeInTheDocument();
    expect(screen.getByText(/This is the number a fund would report/)).toBeInTheDocument();
    expect(screen.getByText(/The only like-for-like comparison on this panel/)).toBeInTheDocument();
  });

  it("asks for the benchmark comparison, because the figures are meaningless without it", async () => {
    getRealReturn.mockResolvedValue(BEHIND);
    render(<RealReturnPanel />);

    await waitFor(() => expect(getRealReturn).toHaveBeenCalledWith("SPY"));
  });

  it("carries the notes, including the one saying the gap is not a verdict on your timing", async () => {
    getRealReturn.mockResolvedValue(BEHIND);
    render(<RealReturnPanel />);

    expect(await screen.findByText(/not a score for your timing/)).toBeInTheDocument();
    expect(screen.getByText(/paper-trading account/)).toBeInTheDocument();
  });

  it("shows what was made even when no rate could be worked out", async () => {
    getRealReturn.mockResolvedValue({
      ...BEHIND,
      moneyWeighted: null,
      timeWeighted: null,
      matched: { ...BEHIND.matched, moneyWeighted: null, wouldBeWorth: null, difference: null },
      profit: -505.19,
      headline: "There is no rate that fits these cash flows, so only the money is shown.",
    });
    render(<RealReturnPanel />);

    expect(await screen.findByText(/no rate that fits these cash flows/)).toBeInTheDocument();
    // Three dashes where three rates would be, and the money still exact.
    expect(screen.getAllByText("—")).toHaveLength(3);
    expect(screen.getByText("-$505")).toBeInTheDocument();
  });

  it("puts the verdict on the difference, which is the only like-for-like comparison", async () => {
    getRealReturn.mockResolvedValue(BEHIND);
    const { unmount } = render(<RealReturnPanel />);

    expect(await screen.findByText("-7.26 points a year")).toHaveClass("text-loss");
    expect(screen.getByText(/holds your payments and their dates identical on both sides/)).toBeInTheDocument();
    unmount();

    getRealReturn.mockResolvedValue({
      ...BEHIND,
      moneyWeighted: 14.2,
      matched: { ...BEHIND.matched, difference: 2.73 },
    });
    render(<RealReturnPanel />);
    expect(await screen.findByText("+2.73 points a year")).toHaveClass("text-gain");
  });

  it("colours every figure by its own sign, not by whether it beat the index", async () => {
    // A rate that is positive is green whoever it belongs to. Colouring the benchmark red because
    // the investor lost to it would say the index had a bad year, which it did not.
    getRealReturn.mockResolvedValue(BEHIND);
    render(<RealReturnPanel />);

    expect(await screen.findByText("+11.47%")).toHaveClass("text-gain");
    expect(screen.getByText("+4.21%")).toHaveClass("text-gain");
  });

  it("says nothing at all rather than something wrong when the figures cannot be fetched", async () => {
    getRealReturn.mockRejectedValue(new Error("offline"));
    const { container } = render(<RealReturnPanel />);

    await waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it("has no accessibility violations", async () => {
    getRealReturn.mockResolvedValue(BEHIND);
    const { container } = render(<RealReturnPanel />);
    await screen.findByText("+4.21%");

    expect(await axeViolations(container)).toEqual([]);
  });
});
