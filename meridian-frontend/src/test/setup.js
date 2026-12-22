import "@testing-library/jest-dom/vitest";
import { afterEach } from "vitest";
import { cleanup } from "@testing-library/react";

// Unmount whatever a test rendered, so tests never see each other's DOM.
afterEach(() => cleanup());

// jsdom has no ResizeObserver, and Recharts needs one. It stays for the whole file: a test that faked its own and removed
// it afterwards could fail when a chart finished mounting a moment later.
globalThis.ResizeObserver ??= class { observe() {} unobserve() {} disconnect() {} };
