import { newYorkTime, SKIES, skyAt } from "../lib/marketDay";
import { useEffect, useId, useState } from "react";
import { forgotPassword, login, register, resetPassword, startDemo } from "../lib/api";
import DemoButton from "./DemoButton";
import Icon from "./Icon";
import Logo from "./Logo";
import ThemeToggle from "./ThemeToggle";

const FEATURES = [
  { icon: "pulse", text: "Live prices over WebSocket" },
  { icon: "swap", text: "USD · EUR · GBP wallets" },
  { icon: "trend", text: "Market, limit & stop-loss orders" },
];

// Decorative globe: concentric meridians and parallels, white on the sky.
function Globe() {
  const rx = [272, 208, 136, 64];
  return (
    <svg
      className="absolute -right-40 -bottom-44 pointer-events-none"
      // Fade the globe out on its left side so its lines never run under the copy.
      style={{
        maskImage: "linear-gradient(to right, transparent 20%, black 62%)",
        WebkitMaskImage: "linear-gradient(to right, transparent 20%, black 62%)",
      }}
      width="640"
      height="640"
      viewBox="0 0 640 640"
      fill="none"
      strokeWidth="1.5"
      aria-hidden="true"
    >
      <circle cx="320" cy="320" r="319" stroke="#ffffff" opacity="0.5" />
      {rx.map((r, i) => (
        <ellipse key={r} cx="320" cy="320" rx={r} ry="319" stroke="#ffffff" opacity={0.55 - i * 0.07} />
      ))}
      <path d="M1 320h638" stroke="#ffffff" opacity="0.5" />
      <path d="M43 160h554M43 480h554" stroke="#ffffff" opacity="0.28" />
    </svg>
  );
}

function Field({ label, icon, trailing, ...inputProps }) {
  const id = useId();
  return (
    <div>
      <label htmlFor={id} className="text-[13px] font-medium block mb-2">
        {label}
      </label>
      <div className="flex items-center gap-3 h-[52px] px-4 rounded-2xl bg-panel border border-control focus-within:border-accent has-[input:focus-visible]:ring-2 has-[input:focus-visible]:ring-accent transition-colors">
        <Icon name={icon} size={18} className="text-dim" />
        <input
          id={id}
          {...inputProps}
          data-ring-parent
          className="flex-1 min-w-0 bg-transparent outline-none text-[15px] placeholder:text-dim"
        />
        {trailing}
      </div>
    </div>
  );
}

const TABS = [
  { key: "login", label: "Log in" },
  { key: "register", label: "Sign up" },
];

// Modes: "login" and "register" (the two tabs), "forgot" (ask for a reset
// link) and "reset" (choose a new password; only when the page was opened from
// the link in the reset email, which App passes in as `resetToken`).
export default function AuthPage({ onAuthenticated, resetToken = null, onResetDone, notice = null }) {
  const [mode, setMode] = useState(resetToken ? "reset" : "login");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [confirm, setConfirm] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState(null);
  const [info, setInfo] = useState(null);

  // `notice` is the result of opening an email link (e.g. "Your email address
  // is confirmed."); it can arrive after this page has already appeared.
  useEffect(() => {
    if (!notice) return;
    if (notice.kind === "error") setError(notice.message);
    else setInfo(notice.message);
  }, [notice]);
  const [submitting, setSubmitting] = useState(false);

  function goTo(next) {
    setMode(next);
    setError(null);
    setInfo(null);
  }

  function openDemo() {
    setError(null);
    startDemo().then(onAuthenticated).catch(() => setError("Couldn't open the demo. Check your connection and try again."));
  }

  async function handleSubmit(e) {
    e.preventDefault();
    setError(null);
    setInfo(null);
    setSubmitting(true);
    try {
      if (mode === "forgot") {
        const response = await forgotPassword(email);
        setInfo(response.message);
      } else if (mode === "reset") {
        if (password !== confirm) {
          setError("The two passwords don't match.");
          return;
        }
        await resetPassword(resetToken, password);
        setPassword("");
        setConfirm("");
        setMode("login");
        setInfo("Your password has been changed. Log in with the new one.");
        onResetDone?.();
      } else {
        const response = mode === "login" ? await login(email, password) : await register(email, password);
        onAuthenticated(response);
      }
    } catch (err) {
      setError(err.message);
    } finally {
      setSubmitting(false);
    }
  }

  const isLogin = mode === "login";
  const isTab = mode === "login" || mode === "register";

  // Arrow keys / Home / End move between the two tabs, as in a real tablist.
  function handleTabKeyDown(e) {
    const current = TABS.findIndex((t) => t.key === mode);
    let next = null;
    if (e.key === "ArrowRight" || e.key === "ArrowLeft") next = TABS[(current + 1) % TABS.length];
    else if (e.key === "Home") next = TABS[0];
    else if (e.key === "End") next = TABS[TABS.length - 1];
    if (!next) return;
    e.preventDefault();
    goTo(next.key);
    document.getElementById(`auth-tab-${next.key}`)?.focus();
  }
  const COPY = {
    login: { title: "Welcome back", subtitle: "Log in to your Meridian account.", button: "Log in" },
    register: { title: "Create your account", subtitle: "Start with $10,000 in virtual cash.", button: "Create account" },
    forgot: {
      title: "Reset your password",
      subtitle: "Enter your email and we'll send you a link to choose a new password.",
      button: "Send reset link",
    },
    reset: { title: "Choose a new password", subtitle: "Use at least 8 characters. You'll be signed out on any other device.", button: "Change password" },
  }[mode];
  const sky = skyAt(newYorkTime(new Date()).minutes); // the same sky as Home's

  return (
    <div className="min-h-screen grid grid-cols-1 lg:grid-cols-2 bg-ink text-bone">
      {/* Left: brand panel */}
      <aside aria-label="About Meridian" className="hidden lg:flex flex-col p-14 relative overflow-hidden text-white" style={{ backgroundImage: `linear-gradient(${SKIES[sky].join(", ")})` }}>
        <Globe />
        <div className="relative z-10">
          <Logo size={30} className="text-white" />
        </div>

        <div className="relative z-10 mt-auto mb-10 max-w-[520px]">
          <p className="font-display text-[56px] xl:text-[64px] leading-[1.02]" style={{ letterSpacing: "-0.03em" }}>
            Practise investing
            <br />
            on New York time.
          </p>
          <p className="text-white text-base leading-relaxed mt-5 max-w-[440px]">
            Stocks, crypto and multi-currency wallets in one calm place. Practise with $10,000 in virtual cash.
          </p>
          <ul className="mt-8 space-y-3">
            {FEATURES.map((f) => (
              <li key={f.text} className="flex items-center gap-3 text-sm text-white">
                <span className="w-8 h-8 rounded-full bg-white/15 text-white flex items-center justify-center">
                  <Icon name={f.icon} size={15} strokeWidth={2} />
                </span>
                {f.text}
              </li>
            ))}
          </ul>
        </div>
      </aside>

      {/* Right: form */}
      <main className="relative flex items-center justify-center p-6 sm:p-8">
        <div className="absolute top-6 right-6 sm:top-8 sm:right-8">
          <ThemeToggle />
        </div>

        <div className="w-full max-w-[400px]">
          <div className="lg:hidden mb-10">
            <Logo size={26} />
          </div>

          {isTab ? (
          <div role="tablist" aria-label="Log in or sign up" className="grid grid-cols-2 gap-1 p-1 rounded-full bg-panel-2 mb-7">
            {TABS.map((t) => (
              <button
                key={t.key}
                id={`auth-tab-${t.key}`}
                type="button"
                role="tab"
                aria-selected={mode === t.key}
                aria-controls="auth-panel"
                tabIndex={mode === t.key ? 0 : -1}
                onClick={() => goTo(t.key)}
                onKeyDown={handleTabKeyDown}
                className={`h-10 rounded-full text-sm font-semibold transition-colors ${
                  mode === t.key ? "bg-bone text-ink" : "text-muted hover:text-bone"
                }`}
              >
                {t.label}
              </button>
            ))}
          </div>
          ) : (
            <button
              type="button"
              onClick={() => goTo("login")}
              className="text-sm text-muted hover:text-bone transition-colors mb-7 inline-flex items-center gap-1.5"
            >
              ← Back to log in
            </button>
          )}

          <div
            id="auth-panel"
            role={isTab ? "tabpanel" : undefined}
            aria-labelledby={isTab ? `auth-tab-${mode}` : undefined}
          >
          <h1 className="font-display text-[38px] leading-none" style={{ letterSpacing: "-0.035em" }}>
            {COPY.title}
          </h1>
          <p className="text-[15px] text-muted mt-2 mb-8">{COPY.subtitle}</p>

          <form onSubmit={handleSubmit} className="space-y-5">
            {mode !== "reset" && (
              <Field
                label="Email"
                icon="mail"
                type="email"
                required
                autoComplete="email"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="you@example.com"
              />
            )}
            {mode !== "forgot" && (
            <Field
              label={mode === "reset" ? "New password" : "Password"}
              icon="lock"
              type={showPassword ? "text" : "password"}
              required
              autoComplete={isLogin ? "current-password" : "new-password"}
              minLength={isLogin ? undefined : 8}
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              placeholder={isLogin ? "Your password" : "At least 8 characters"}
              trailing={
                <button
                  type="button"
                  onClick={() => setShowPassword((s) => !s)}
                  aria-label={showPassword ? "Hide password" : "Show password"}
                  className="text-dim hover:text-bone transition-colors"
                >
                  <Icon name={showPassword ? "eyeOff" : "eye"} size={18} />
                </button>
              }
            />
            )}

            {mode === "reset" && (
              <Field
                label="Confirm new password"
                icon="lock"
                type={showPassword ? "text" : "password"}
                required
                autoComplete="new-password"
                minLength={8}
                value={confirm}
                onChange={(e) => setConfirm(e.target.value)}
                placeholder="Type it again"
              />
            )}

            {isLogin && (
              <div className="-mt-2 text-right">
                <button type="button" onClick={() => goTo("forgot")} className="text-[13px] text-accent hover:underline">
                  Forgot password?
                </button>
              </div>
            )}

            {info && (
              <div role="status" className="text-sm text-gain bg-gain-dim border border-gain/30 p-3 rounded-xl">
                {info}
              </div>
            )}

            {error && (
              <div role="alert" className="text-sm text-loss bg-loss-dim border border-loss/30 p-3 rounded-xl">
                {error}
              </div>
            )}

            <button
              type="submit"
              disabled={submitting}
              className="w-full h-[52px] rounded-full bg-primary text-on-primary text-base font-semibold hover:brightness-110 active:scale-[0.99] transition-all disabled:opacity-50"
            >
              {submitting ? "Please wait…" : COPY.button}
            </button>
            {isTab && <DemoButton onClick={openDemo} />}
          </form>
          </div>

          <div className="flex items-center justify-center gap-2 mt-7 text-xs text-muted">
            <Icon name="info" size={14} className="text-dim" />
            Simulated trading — no real money involved.
          </div>
        </div>
      </main>
    </div>
  );
}
