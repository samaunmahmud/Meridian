import { render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import ConcentrationPanel from "./ConcentrationPanel";
import { getConcentration } from "../lib/api";
import { axeViolations } from "../test/axe";

vi.mock("../lib/api", () => ({ getConcentration: vi.fn() }));

const LIMITATION = "What this rules out is holding one by accident.";

const report = (overrides = {}) => ({
  invested: 6279.21,
  seenThrough: 73.98,
  unattributed: 26.02,
  positions: 5,
  holdsAtLeast: 2.96,
  holdsAtMost: 7.08,
  certain: false,
  exposures: [
    { symbol: "NVDA", name: "NVIDIA", share: 24.84, value: 1559.67, direct: 1394.1, inside: 165.57, twice: true },
    { symbol: "BTC", name: "Bitcoin", share: 8.34, value: 523.77, direct: 523.77, inside: 0, twice: false },
    { symbol: "MSFT", name: "Microsoft", share: 2.18, value: 136.87, direct: 0, inside: 136.87, twice: false },
  ],
  overlaps: [],
  funds: [{ symbol: "SPY", name: "S&P 500 ETF", covered: 26, asOf: "2026-11-28", source: "A list", companies: 5 }],
  finding: "At least 24.84% of your money is NVIDIA, which you hold directly and again inside a fund.",
  headline:
    "Your money behaves like somewhere between 3.0 and 7.1 separate companies across 5 positions. "
    + "At least 24.84% of your money is NVIDIA, which you hold directly and again inside a fund.",
  limitation: LIMITATION,
  ...overrides,
});

afterEach(() => vi.resetAllMocks());

describe("ConcentrationPanel", () => {
  it("shows the effective holdings as a range, never as one number", async () => {
    getConcentration.mockResolvedValue(report());

    render(<ConcentrationPanel refreshKey={1} />);

    const spread = await screen.findByText(/^3\.0 to 7\.1/);
    expect(spread).toHaveTextContent("3.0 to 7.1 separate companies");
  });

  it("collapses to a single figure once every fund is fully known", async () => {
    getConcentration.mockResolvedValue(
      report({ certain: true, holdsAtLeast: 2.63, holdsAtMost: 2.63, unattributed: 0 }),
    );

    render(<ConcentrationPanel refreshKey={1} />);

    const spread = await screen.findByText(/^2\.6/);
    // The "to" must go when the two ends meet, or a certain answer still reads as a range.
    expect(spread).toHaveTextContent("2.6 separate companies");
    expect(spread).not.toHaveTextContent(/\bto\b/);
  });

  it("says every share is a floor rather than a measurement", async () => {
    getConcentration.mockResolvedValue(report());

    render(<ConcentrationPanel refreshKey={1} />);

    await screen.findByText("NVIDIA");
    // Three exposures, three "at least" labels: the qualifier is per row, not a footnote.
    expect(screen.getAllByText(/at least/i).length).toBeGreaterThanOrEqual(3);
  });

  it("names the money it cannot see into instead of leaving it out", async () => {
    getConcentration.mockResolvedValue(report());

    render(<ConcentrationPanel refreshKey={1} />);

    await screen.findByText(/^3\.0 to 7\.1/);
    expect(screen.getByText(/26\.0% of it is in parts of funds nobody has loaded/i)).toBeTruthy();
  });

  it("marks a share that is held directly and again inside a fund", async () => {
    getConcentration.mockResolvedValue(report());

    render(<ConcentrationPanel refreshKey={1} />);

    await screen.findByText("NVIDIA");
    expect(screen.getByText("held twice")).toBeTruthy();
    expect(screen.getByText(/\$1,394\.10 bought on its own/)).toBeTruthy();
    expect(screen.getByText(/\$165\.57 again inside a fund/)).toBeTruthy();
  });

  it("reports a fund with nothing loaded rather than hiding it", async () => {
    getConcentration.mockResolvedValue(
      report({ funds: [{ symbol: "SPY", name: "S&P 500 ETF", covered: 0, asOf: null, source: null, companies: 0 }] }),
    );

    render(<ConcentrationPanel refreshKey={1} />);

    await screen.findByText(/nothing loaded, so all of it counts as unseen/i);
  });

  it("lists funds that hold the same things", async () => {
    getConcentration.mockResolvedValue(
      report({ overlaps: [{ one: "SPY", other: "QQQ", atLeastShared: 20.5 }] }),
    );

    render(<ConcentrationPanel refreshKey={1} />);

    await screen.findByText(/SPY and QQQ share at least 20\.5% by weight/i);
  });

  it("does not print the range twice", async () => {
    getConcentration.mockResolvedValue(report());

    render(<ConcentrationPanel refreshKey={1} />);

    await screen.findByText(/^3\.0 to 7\.1/);
    // The headline repeats the range the block states in large type. Only one of them belongs here.
    expect(screen.queryByText(/behaves like somewhere between/i)).toBeNull();
    expect(screen.getAllByText(/3\.0 to 7\.1/)).toHaveLength(1);
  });

  it("keeps the caveat on screen", async () => {
    getConcentration.mockResolvedValue(report());

    render(<ConcentrationPanel refreshKey={1} />);

    await screen.findByText(LIMITATION, { exact: false });
  });

  it("renders nothing when the account holds nothing", async () => {
    getConcentration.mockResolvedValue(report({ positions: 0, exposures: [], funds: [] }));

    const { container } = render(<ConcentrationPanel refreshKey={1} />);

    await waitFor(() => expect(container.querySelector("section")).toBeNull());
  });

  it("renders nothing when the request fails", async () => {
    getConcentration.mockRejectedValue(new Error("nope"));

    const { container } = render(<ConcentrationPanel refreshKey={1} />);

    await waitFor(() => expect(container.querySelector("section")).toBeNull());
  });

  it("has no accessibility violations", async () => {
    getConcentration.mockResolvedValue(report());

    const { container } = render(<ConcentrationPanel refreshKey={1} />);
    await screen.findByText("NVIDIA");

    expect(await axeViolations(container)).toEqual([]);
  });
});
