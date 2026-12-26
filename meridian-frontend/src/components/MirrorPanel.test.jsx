import { render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import MirrorPanel from "./MirrorPanel";
import { getMirror } from "../lib/api";
import { axeViolations } from "../test/axe";

vi.mock("../lib/api", () => ({ getMirror: vi.fn() }));

/** A trader with the bias, clearly enough to be past the significance line. */
const BIASED = {
  closedPositions: 63,
  headline:
    "Across 63 closed positions, you take gains more readily than losses. That is one half of the" +
    " disposition effect, the most reliably documented mistake in retail trading.",
  disposition: {
    gainsRealised: 38, gainsAvailable: 56, lossesRealised: 10, lossesAvailable: 58,
    pgr: 0.6785714286, plr: 0.1724137931, ratio: 3.9357142857, saleDays: 48,
    pValue: 0.00000004, significant: true, reference: 1.51,
    summary: "Over 48 selling days, you took 68% of the gains available to you and 17% of the losses.",
  },
  holdTimes: {
    winners: 44, losers: 19, medianWinnerHours: 144, medianLoserHours: 240, ratio: 1.6666666667,
    pValue: 0.3754423, significant: false,
    summary: "Across 63 closed positions, you held winners 6 days and losers 10 days, at the middle of each.",
  },
  whatHappenedNext: {
    soldWinners: 12, keptLosers: 5, soldWinnersReturn: 0.081, keptLosersReturn: -0.02, cost: 0.101, days: 63,
    summary: "The gap is +10.1%: that is what this habit was worth, on these positions, over this stretch.",
  },
  activity: {
    fills: 119, daysActive: 397, tradesPerMonth: 9.1, turnover: 1.77, firstBasketHeld: 0.3595,
    summary: "You have made 119 trades, about 9 trades a month, turning the account over 1.8 times a year.",
  },
  limitation:
    "A paper account cannot make a loss hurt, and the habits below are the ones that get worse when it" +
    " does. Read these as the floor of what you would do with real money, not the ceiling.",
};

const quiet = (over) => ({
  ...BIASED,
  ...over,
  disposition: { ...BIASED.disposition, ...(over.disposition ?? {}) },
  holdTimes: { ...BIASED.holdTimes, ...(over.holdTimes ?? {}) },
  whatHappenedNext: { ...BIASED.whatHappenedNext, ...(over.whatHappenedNext ?? {}) },
  activity: { ...BIASED.activity, ...(over.activity ?? {}) },
});

describe("what your own record says about how you trade", () => {
  afterEach(() => vi.mocked(getMirror).mockReset());

  it("leads with the habit it found and shows the evidence under it", async () => {
    vi.mocked(getMirror).mockResolvedValue(BIASED);
    render(<MirrorPanel refreshKey={0} />);

    expect(await screen.findByText(/you take gains more readily than losses/)).toBeInTheDocument();
    expect(screen.getByText("3.94×")).toBeInTheDocument();
    expect(screen.getByText(/38 of 56 gains taken/)).toBeInTheDocument();
    expect(screen.getByText(/10 of 58 losses taken/)).toBeInTheDocument();
  });

  it("says a difference could be chance when the test did not clear the line", async () => {
    // The hold-time gap here is 1.67x and still not significant. Printing the ratio without
    // saying so would be the single most misleading thing this panel could do.
    vi.mocked(getMirror).mockResolvedValue(BIASED);
    render(<MirrorPanel refreshKey={0} />);

    expect(await screen.findByText(/Could be chance \(p = 0\.375\)/)).toBeInTheDocument();
    expect(screen.getByText(/Unlikely to be chance \(p = <0\.001\)/)).toBeInTheDocument();
  });

  it("always says what a paper account cannot measure", async () => {
    vi.mocked(getMirror).mockResolvedValue(BIASED);
    render(<MirrorPanel refreshKey={0} />);

    expect(await screen.findByText(/cannot make a loss hurt/)).toBeInTheDocument();
  });

  it("tells a trader with no bias that he has none, rather than finding one", async () => {
    vi.mocked(getMirror).mockResolvedValue(
      quiet({
        headline:
          "Across 31 closed positions, nothing in your record stands out as the disposition effect." +
          " That is worth knowing: most people's record does.",
        disposition: { ratio: 1.02, significant: false, pValue: 0.74 },
      })
    );
    render(<MirrorPanel refreshKey={0} />);

    expect(await screen.findByText(/nothing in your record stands out/)).toBeInTheDocument();
  });

  it("shows no ratio at all when there is not enough trading to form one", async () => {
    vi.mocked(getMirror).mockResolvedValue(
      quiet({
        closedPositions: 2,
        headline: "You have closed 2 positions. It takes about 10 before a pattern can be told from a run of luck.",
        disposition: { ratio: null, gainsAvailable: 0, lossesAvailable: 0, significant: false },
        holdTimes: { ratio: null, winners: 1, losers: 1 },
        whatHappenedNext: { cost: null },
      })
    );
    render(<MirrorPanel refreshKey={0} />);

    expect(await screen.findByText(/a pattern can be told from a run of luck/)).toBeInTheDocument();
    expect(screen.queryByText(/gains taken/)).not.toBeInTheDocument();
    expect(screen.queryByText(/p = /)).not.toBeInTheDocument();
  });

  it("shows nothing rather than an error when the report cannot be loaded", async () => {
    vi.mocked(getMirror).mockRejectedValue(new Error("down"));
    const { container } = render(<MirrorPanel refreshKey={0} />);

    await waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it("has no accessibility violations", async () => {
    vi.mocked(getMirror).mockResolvedValue(BIASED);
    const { container } = render(<MirrorPanel refreshKey={0} />);
    await screen.findByText(/you take gains more readily/);

    expect(await axeViolations(container)).toEqual([]);
  });

  it("prints no holding-time ratio when it has just said there are too few to compare", async () => {
  // A figure beside "too few to compare" is a contradiction, and the number is the part people
  // read. Seen on the demo account, which has two closed positions.
  vi.mocked(getMirror).mockResolvedValue(
    quiet({
      holdTimes: {
        winners: 1,
        losers: 1,
        ratio: 0.34,
        summary: "Too few closed positions on one side to compare holding times.",
      },
    })
  );
  render(<MirrorPanel refreshKey={0} />);

  expect(await screen.findByText(/Too few closed positions on one side/)).toBeInTheDocument();
  expect(screen.queryByText("0.3×")).not.toBeInTheDocument();
});
});
