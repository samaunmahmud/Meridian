import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, expect, it, vi } from "vitest";
import { axeViolations } from "../test/axe";
import { checkBooks } from "../lib/api";
import BooksPanel from "./BooksPanel";

vi.mock("../lib/api", () => ({ checkBooks: vi.fn() }));
beforeEach(() => checkBooks.mockReset());

const answer = (extra) => ({ balanced: true, entriesChecked: 128, differences: [], checkedAt: "2026-12-23T16:00:00Z", ...extra });

it("says the balances match and how much was added up", async () => {
  checkBooks.mockResolvedValue(answer());
  const { container } = render(<BooksPanel />);
  expect(await screen.findByText("Every balance matches its history")).toBeInTheDocument();
  expect(screen.getByText(/from 128 entries/)).toBeInTheDocument();
  expect(await axeViolations(container)).toEqual([]);
});

it("names each figure that doesn't match, with both values", async () => {
  checkBooks.mockResolvedValue(answer({ balanced: false, differences: [
    { item: "USD balance", recorded: 9804, expected: 9799 }, { item: "NVDA shares", recorded: 3, expected: 2 },
  ] }));
  render(<BooksPanel />);
  expect(await screen.findByText("2 figures don't match the history")).toBeInTheDocument();
  expect(screen.getByText(/Shown as \$9,804\.00, but the history adds up to \$9,799\.00/)).toBeInTheDocument();
  expect(screen.getByText(/Shown as 3, but the history adds up to 2/)).toBeInTheDocument();
  expect(screen.queryByText("Every balance matches its history")).not.toBeInTheDocument();
});

it("never claims success when the check fails, and can run it again", async () => {
  checkBooks.mockRejectedValueOnce(new Error("offline")).mockResolvedValueOnce(answer({ entriesChecked: 1 }));
  render(<BooksPanel />);
  expect(await screen.findByText(/didn't run/)).toBeInTheDocument();
  expect(screen.queryByText("Every balance matches its history")).not.toBeInTheDocument();
  await userEvent.click(screen.getByRole("button", { name: "Check again" }));
  expect(await screen.findByText(/from 1 entry\./)).toBeInTheDocument();
});
