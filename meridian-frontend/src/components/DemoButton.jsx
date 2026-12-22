/** Opens the browser demo: the quickest way in, and the only one while the server is down. */
export default function DemoButton({ onClick }) {
  return (
    <div>
      <button
        type="button"
        onClick={onClick}
        className="w-full h-[52px] rounded-full bg-[#ffd166] text-[#0a0d2e] text-base font-semibold hover:brightness-105 active:scale-[0.99] transition-all"
      >
        Try the demo
      </button>
      <p className="text-[13px] text-muted text-center mt-2.5">No sign-up. Trade with made-up prices, straight away.</p>
    </div>
  );
}
