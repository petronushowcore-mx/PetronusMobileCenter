export function Logo({ compact = false }: { compact?: boolean }) {
  return (
    <div className="brand" aria-label="Keys">
      <svg viewBox="0 0 40 40" role="img" aria-hidden="true">
        <rect x="2" y="2" width="36" height="36" rx="11" fill="currentColor" />
        <path d="M11 10v20M12 21l10-11M12 20l12 10M27 10v20" fill="none" stroke="var(--background)" strokeWidth="3.4" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
      {!compact && <><strong>Keys</strong><span>typing trainer</span></>}
    </div>
  )
}
