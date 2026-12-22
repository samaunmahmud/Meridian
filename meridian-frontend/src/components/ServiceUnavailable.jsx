import { useEffect } from "react";
import DemoButton from "./DemoButton";
import { LogoMark } from "./Logo";

const RETRY_EVERY_MS = 15000;

// Shown instead of the login page when the server could not say whether anyone is signed in (it is down,
// or its database is): a login form would only fail, and would suggest the session had ended.
export default function ServiceUnavailable({ onRetry, retrying, onDemo }) {
  useEffect(() => {
    const timer = setInterval(onRetry, RETRY_EVERY_MS);
    return () => clearInterval(timer);
  }, [onRetry]);

  return (
    <main className="min-h-screen bg-ink text-bone flex items-center justify-center px-4">
      <div className="max-w-sm text-center">
        <LogoMark size={40} className="text-accent mx-auto mb-5" />
        <h1 className="font-display text-2xl mb-2">Meridian is unavailable</h1>
        <p className="text-sm text-muted mb-6">
          We cannot reach the server right now. Your account and your portfolio are safe. This page tries again on
          its own every few seconds.
        </p>
        <button
          type="button"
          onClick={onRetry}
          disabled={retrying}
          className="h-10 px-5 rounded-full bg-primary text-on-primary font-semibold disabled:opacity-60"
        >
          {retrying ? "Trying…" : "Try again"}
        </button>
        {onDemo && (
          <div className="mt-10 pt-8 border-t border-line">
            <p className="text-sm text-muted mb-4">The demo doesn't need the server.</p>
            <DemoButton onClick={onDemo} />
          </div>
        )}
      </div>
    </main>
  );
}
