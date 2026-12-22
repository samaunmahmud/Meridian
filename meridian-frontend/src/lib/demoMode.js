import { DEMO_ONLY } from "./config";

// Whether this tab is in the browser demo. It survives a reload but not closing the tab, and only the mode is
// kept: the demo account itself starts again.
const KEY = "meridian_demo";

export function inDemo() {
  if (DEMO_ONLY) return true;
  try {
    return sessionStorage.getItem(KEY) === "1";
  } catch {
    return false;
  }
}

export function setDemo(on) {
  try {
    if (on) sessionStorage.setItem(KEY, "1");
    else sessionStorage.removeItem(KEY);
  } catch {
    // Without storage there is no demo; everything else works.
  }
}
