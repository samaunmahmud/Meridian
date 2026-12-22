import { DEMO_ONLY } from "../lib/config";

/** Shown on every page of the demo, so nobody takes its prices for real ones. */
export default function DemoBanner({ onLeave }) {
  return (
    <div role="note" className="mx-4 sm:mx-6 lg:mx-8 mt-4 max-w-[1176px] flex flex-wrap items-center gap-x-4 gap-y-2 rounded-2xl bg-accent-dim px-4 py-3 text-sm">
      <p className="flex-1 min-w-[220px]">
        <strong>This is the demo.</strong> Prices are made up and your trades are only in this tab. Reload to start again.
      </p>
      {DEMO_ONLY ? (
        <a href="https://github.com/samaunmahmud/Meridian" className="font-semibold text-accent hover:underline">
          See how it's built
        </a>
      ) : (
        <button type="button" onClick={onLeave} className="font-semibold text-accent hover:underline">
          Leave the demo
        </button>
      )}
    </div>
  );
}
