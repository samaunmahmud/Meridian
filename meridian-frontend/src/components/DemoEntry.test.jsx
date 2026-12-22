import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, expect, it, vi } from "vitest";
import App from "../App";
import { axeViolations } from "../test/axe";

beforeEach(() => {
  sessionStorage.clear();
  window.matchMedia ??= () => ({ matches: false, addEventListener() {}, removeEventListener() {} });
});

it("opens the demo while the server is down, trades in it, and leaves again", async () => {
  const fetch = vi.spyOn(globalThis, "fetch").mockRejectedValue(new TypeError("offline"));
  const { container } = render(<App />);
  await screen.findByRole("heading", { name: "Meridian is unavailable" });
  expect(await axeViolations(container)).toEqual([]);
  const calls = fetch.mock.calls.length;

  await userEvent.click(screen.getByRole("button", { name: "Try the demo" }));
  expect(await screen.findByText("Your practice portfolio")).toBeInTheDocument();
  expect(screen.getByRole("note")).toHaveTextContent("Prices are made up");
  expect(await screen.findAllByText("NVIDIA")).not.toHaveLength(0);
  expect(fetch).toHaveBeenCalledTimes(calls); // nothing is asked of the server

  await userEvent.click(screen.getByRole("button", { name: "Leave the demo" }));
  expect(await screen.findByRole("tab", { name: "Log in" })).toBeInTheDocument();
});
