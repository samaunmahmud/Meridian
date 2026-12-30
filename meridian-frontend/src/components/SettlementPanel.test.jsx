import { render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import SettlementPanel from "./SettlementPanel";
import { getSettlement } from "../lib/api";
import { axeViolations } from "../test/axe";

vi.mock("../lib/api", () => ({ getSettlement: vi.fn() }));

const DATA = {
  asOf: "2026-06-01",
  currencies: [{ currency: "USD", settled: 4200.5, unsettled: 1000, total: 5200.5 }],
  pending: [
    { orderId: 7, symbol: "NVDA", amount: 1000, currency: "USD", tradeDate: "2026-06-01", settlementDate: "2026-06-02", daysAway: 1 },
  ],
  violations: [],
  violationsInYear: 0,
  restrictedUntil: null,
};

const VIOLATION = {
  sellOrderId: 9,
  buyOrderId: 8,
  symbol: "AAPL",
  currency: "USD",
  tradeDate: "2026-05-28",
  fundsSettleOn: "2026-05-29",
  unsettledUsed: 800,
  withinYear: true,
};

beforeEach(() => vi.clearAllMocks());

describe("SettlementPanel", () => {
  it("shows a skeleton while it loads, then the settled and unsettled split", async () => {
    getSettlement.mockResolvedValue(DATA);
    const { container } = render(<SettlementPanel refreshKey={0} />);

    expect(container.querySelectorAll(".skeleton").length).toBeGreaterThan(0);
    expect(await screen.findByText("$4,200.50")).toBeInTheDocument();
    expect(screen.getByText("$1,000.00 still on its way")).toBeInTheDocument();
    expect(container.querySelectorAll(".skeleton")).toHaveLength(0);
  });

  it("lists money that has not arrived, with the day it lands", async () => {
    getSettlement.mockResolvedValue(DATA);
    render(<SettlementPanel refreshKey={0} />);

    expect(await screen.findByText("NVDA")).toBeInTheDocument();
    expect(screen.getByText("tomorrow")).toBeInTheDocument();
    expect(screen.getByText(/Sold 1 Jun 2026 · lands 2 Jun 2026/)).toBeInTheDocument();
  });

  it("says plainly that there is nothing to settle before anything has been sold", async () => {
    getSettlement.mockResolvedValue({ ...DATA, currencies: [], pending: [] });
    render(<SettlementPanel refreshKey={0} />);

    expect(await screen.findByText(/Nothing to settle yet/)).toBeInTheDocument();
    expect(screen.queryByText("On its way")).not.toBeInTheDocument();
  });

  it("explains a good faith violation in terms of what to have done instead", async () => {
    getSettlement.mockResolvedValue({ ...DATA, violations: [VIOLATION], violationsInYear: 1 });
    render(<SettlementPanel refreshKey={0} />);

    expect(await screen.findByText("AAPL")).toBeInTheDocument();
    expect(screen.getByText(/\$800\.00 that had not arrived/)).toBeInTheDocument();
    expect(screen.getByText(/waiting until then would have been fine/)).toBeInTheDocument();
    expect(screen.getByText("1 in the last year")).toBeInTheDocument();
  });

  it("warns when a real account would be restricted, and not otherwise", async () => {
    getSettlement.mockResolvedValueOnce({ ...DATA, violations: [VIOLATION], violationsInYear: 3, restrictedUntil: "2026-08-26" });
    const { unmount } = render(<SettlementPanel refreshKey={0} />);
    expect(await screen.findByRole("status")).toHaveTextContent(/pay cash up front .* until 26 Aug 2026/);
    unmount();

    getSettlement.mockResolvedValueOnce(DATA);
    render(<SettlementPanel refreshKey={0} />);
    await screen.findByText("$4,200.50");
    expect(screen.queryByRole("status")).not.toBeInTheDocument();
  });

  it("says so when the figures can't be loaded, instead of showing nothing", async () => {
    getSettlement.mockRejectedValue(new Error("offline"));
    render(<SettlementPanel refreshKey={0} />);

    expect(await screen.findByText(/Couldn't work out what has settled/)).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Settlement" })).toBeInTheDocument();
  });

  it("has no accessibility violations", async () => {
    getSettlement.mockResolvedValue({ ...DATA, violations: [VIOLATION], violationsInYear: 1, restrictedUntil: "2026-08-26" });
    const { container } = render(<SettlementPanel refreshKey={0} />);
    await screen.findByText("$4,200.50");

    expect(await axeViolations(container)).toEqual([]);
  });
});
