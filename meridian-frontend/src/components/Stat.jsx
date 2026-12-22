// One labelled figure in a <dl>.
export default function Stat({ label, value, sub, valueClass = "" }) {
  return (
    <div className="rounded-2xl bg-panel-2 p-4 min-w-0">
      <dt className="text-xs font-medium text-muted">{label}</dt>
      <dd className={`font-mono text-xl mt-1.5 truncate ${valueClass}`}>{value}</dd>
      {sub && <dd className="text-xs text-dim mt-1 truncate">{sub}</dd>}
    </div>
  );
}
