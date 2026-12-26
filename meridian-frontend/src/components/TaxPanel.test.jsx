import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, expect, it, vi } from "vitest";
import { axeViolations } from "../test/axe";
import { getTaxReport } from "../lib/api";
import { downloadCsv } from "../lib/csv";
import TaxPanel from "./TaxPanel";

vi.mock("../lib/api", () => ({ getTaxReport: vi.fn() }));
vi.mock("../lib/csv", async (original) => ({ ...(await original()), downloadCsv: vi.fn() }));
beforeEach(() => vi.clearAllMocks());

const SALE = {
  symbol: "NVDA", name: "NVIDIA", date: "2026-12-04", quantity: 3, proceeds: 600, costs: 401.5, fee: 1.5, gain: 198.5,
  matches: [{ rule: "THIRTY_DAYS", boughtOn: "2026-12-10", quantity: 1, cost: 190 }, { rule: "POOL", boughtOn: null, quantity: 2, cost: 210 }],
};
const report = (more) => ({
  year: "2026-27", years: ["2026-27"], from: "2026-04-06", to: "2027-04-05", proceeds: 600, gains: 198.5, losses: 0, net: 198.5, allowance: 3000, taxable: 0,
  basicRate: 18, higherRate: 24, basicTax: 0, higherTax: 0, sales: [SALE], buyBacks: [], estimatedRates: 0, ...more,
});

it("shows how much of the allowance is used, and the working behind a sale", async () => {
  getTaxReport.mockResolvedValue(report());
  const { container } = render(<TaxPanel />);
  expect(await screen.findByRole("meter")).toHaveAttribute("aria-valuetext", "£198.50 of £3,000.00");
  expect(screen.getByText(/£2,801\.50 more in gains before 5 April 2027/)).toBeInTheDocument();
  await userEvent.click(screen.getByText("Sold 3 on 4 December"));
  expect(screen.getByText("1 share bought back on 10 December")).toBeVisible();
  expect(screen.getByText("2 shares at your average cost")).toBeVisible();
  expect(await axeViolations(container)).toEqual([]);
});

it("gives the tax as a range, because it doesn't know your income", async () => {
  getTaxReport.mockResolvedValue(report({ net: 4937.5, taxable: 1937.5, basicTax: 348.75, higherTax: 465 }));
  render(<TaxPanel />);
  expect(await screen.findByText(/between £348\.75 \(18%\) and £465\.00 \(24%\)/)).toBeInTheDocument();
  expect(screen.getByRole("meter")).toHaveAttribute("aria-valuenow", "3000");
});

it("warns about buying back within 30 days", async () => {
  getTaxReport.mockResolvedValue(report({ buyBacks: [{ symbol: "NVDA", soldOn: "2026-12-04", until: "2027-01-03", quantity: 2 }] }));
  render(<TaxPanel />);
  expect(await screen.findByText(/Buying NVDA again by 3 January 2027/)).toBeInTheDocument();
});

it("says what a loss means, and doesn't invent tax for a year it has no rates for", async () => {
  getTaxReport.mockResolvedValueOnce(report({ net: -50, gains: 0, losses: 50 }));
  const { unmount } = render(<TaxPanel />);
  expect(await screen.findByText("A loss of £50.00 overall")).toBeInTheDocument();
  unmount();
  getTaxReport.mockResolvedValueOnce(report({ allowance: null, taxable: null, basicRate: null, higherRate: null, basicTax: null, higherTax: null }));
  render(<TaxPanel />);
  expect(await screen.findByText(/doesn't have this year's allowance/)).toBeInTheDocument();
  expect(screen.queryByRole("meter")).not.toBeInTheDocument();
});

it("explains an account that hasn't sold, and says when a rate was estimated", async () => {
  getTaxReport.mockResolvedValue(report({ sales: [], net: 0, gains: 0, estimatedRates: 2 }));
  render(<TaxPanel />);
  expect(await screen.findByText(/Nothing sold in this tax year/)).toBeInTheDocument();
  expect(screen.getByText(/2 trades have no exchange rate saved/)).toBeInTheDocument();
  expect(screen.queryByRole("button", { name: /Download/ })).not.toBeInTheDocument();
});

it("can be tried again after a failure", async () => {
  getTaxReport.mockRejectedValueOnce(new Error("offline")).mockResolvedValueOnce(report());
  render(<TaxPanel />);
  await userEvent.click(within(await screen.findByRole("alert")).getByRole("button", { name: "Try again" }));
  expect(await screen.findByRole("meter")).toBeInTheDocument();
});

it("switches between tax years", async () => {
  getTaxReport.mockResolvedValue(report({ years: ["2026-27", "2025-26"] }));
  render(<TaxPanel />);
  await userEvent.click(await screen.findByRole("button", { name: "2025–26" }));
  expect(getTaxReport).toHaveBeenLastCalledWith("2025-26");
});

it("downloads one line for each match, with the sale's own figures once", async () => {
  getTaxReport.mockResolvedValue(report());
  render(<TaxPanel />);
  await userEvent.click(await screen.findByRole("button", { name: /Download the working/ }));
  const [name, text] = downloadCsv.mock.calls[0];
  expect(name).toBe("meridian-uk-gains-2026-27.csv");
  expect(text.trim().split("\r\n").slice(1)).toEqual([
    "2026-12-04,NVDA,1,THIRTY_DAYS,2026-12-10,190.00,600.00,1.50,198.50", "2026-12-04,NVDA,2,POOL,,210.00,,,",
  ]);
});
