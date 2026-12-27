import { render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import StopCheckPanel from "./StopCheckPanel";
import { getStopCheck } from "../lib/api";
import { axeViolations } from "../test/axe";

vi.mock("../lib/api", () => ({ getStopCheck: vi.fn() }));

const stop = (overrides = {}) => ({
  orderId: 1,
  symbol: "NVDA",
  name: "NVIDIA",
  price: 155.71,
  stopPrice: 137.02,
  awayPercent: 12,
  atrMultiple: 6.73,
  dailyMovePercent: 1.92,
  modelChance: 13.58,
  historicalChance: 16.08,
  windows: 255,
  insideTheNoise: false,
  tailsMatter: false,
  verdict: "On this share's own record, a fall that far happened in 16 of every 100 stretches of 20 days.",
  ...overrides,
});

const LIMITATION = "What they rule out is a stop that is touched by a quiet week.";

const report = (stops, overrides = {}) => ({
  stops,
  insideTheNoise: stops.filter((s) => s.insideTheNoise).length,
  days: 20,
  headline: "Every stop is outside its share's ordinary movement over 20 days.",
  limitation: LIMITATION,
  ...overrides,
});

afterEach(() => vi.resetAllMocks());

describe("are your stops inside the noise", () => {
  it("shows both answers side by side, because where they disagree is the point", async () => {
    getStopCheck.mockResolvedValue(report([stop()]));
    render(<StopCheckPanel />);

    expect(await screen.findByText("16%")).toBeInTheDocument();
    expect(screen.getByText("14%")).toBeInTheDocument();
    expect(screen.getByText("On its own record")).toBeInTheDocument();
    expect(screen.getByText("On a random walk")).toBeInTheDocument();
    expect(screen.getByText(/of 255 stretches/)).toBeInTheDocument();
  });

  it("marks a stop inside the noise so it stands out from one that is not", async () => {
    getStopCheck.mockResolvedValue(
      report([
        stop({ orderId: 1, symbol: "TIGHT", insideTheNoise: true, historicalChance: 71 }),
        stop({ orderId: 2, symbol: "WIDE", insideTheNoise: false }),
      ]),
    );
    render(<StopCheckPanel />);

    const tight = (await screen.findByText("TIGHT")).closest("div.rounded-2xl");
    const wide = screen.getByText("WIDE").closest("div.rounded-2xl");

    expect(tight.className).toContain("bg-loss-dim");
    expect(wide.className).not.toContain("bg-loss-dim");
  });

  it("says when the share's falls arrive in bigger pieces than the model allows for", async () => {
    getStopCheck.mockResolvedValue(report([stop({ tailsMatter: true, modelChance: 14, historicalChance: 38 })]));
    render(<StopCheckPanel />);

    expect(await screen.findByText(/falls arrive in bigger pieces than the model assumes/)).toBeInTheDocument();
    expect(screen.getByText(/take the record over the model here/)).toBeInTheDocument();
  });

  it("does not say that when the two broadly agree", async () => {
    getStopCheck.mockResolvedValue(report([stop()]));
    render(<StopCheckPanel />);

    await screen.findByText("16%");
    expect(screen.queryByText(/bigger pieces than the model assumes/)).not.toBeInTheDocument();
  });

  it("asks again for a different holding period, because the answer depends on it", async () => {
    getStopCheck.mockResolvedValue(report([stop()]));
    render(<StopCheckPanel />);

    await waitFor(() => expect(getStopCheck).toHaveBeenCalledWith(20));
    screen.getByRole("button", { name: "60d" }).click();

    await waitFor(() => expect(getStopCheck).toHaveBeenCalledWith(60));
  });

  it("carries the line saying what these figures are not", async () => {
    // A stop that is often touched may be exactly where it should be. The panel must not be read
    // as telling anybody where to put one.
    getStopCheck.mockResolvedValue(report([stop()]));
    render(<StopCheckPanel />);

    expect(await screen.findByText(LIMITATION)).toBeInTheDocument();
  });

  it("shows nothing at all when no order carries a stop", async () => {
    getStopCheck.mockResolvedValue(report([]));
    const { container } = render(<StopCheckPanel />);

    await waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it("shows nothing rather than something wrong when it cannot be fetched", async () => {
    getStopCheck.mockRejectedValue(new Error("offline"));
    const { container } = render(<StopCheckPanel />);

    await waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it("has no accessibility violations", async () => {
    getStopCheck.mockResolvedValue(report([stop()]));
    const { container } = render(<StopCheckPanel />);
    await screen.findByText("16%");

    expect(await axeViolations(container)).toEqual([]);
  });
});
