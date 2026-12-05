import { cn } from "@/lib/utils";

/**
 * Placeholder portrait for people without a photo: a figure in academic dress (mortarboard and gown), drawn in the
 * theme's accent colours so it fits light and dark modes. Decorative — the person's name is always shown beside it.
 * `muted` is for people outside the institution (external authors).
 */
export function AcademicAvatar({ className, muted = false }: { className?: string; muted?: boolean }) {
  return (
    <span
      aria-hidden="true"
      className={cn(
        "flex shrink-0 overflow-hidden rounded-full",
        muted ? "bg-surface-2 text-muted" : "bg-accent-soft text-accent",
        className,
      )}
    >
      <svg viewBox="0 0 100 100" className="size-full" focusable="false">
        {/* gown with a light collar */}
        <path d="M14 104c0-21 15-33 36-33s36 12 36 33z" fill="currentColor" />
        <path d="M40 72l10 15 10-15c-3-1-6-1.5-10-1.5s-7 .5-10 1.5z" fill="currentColor" fillOpacity={0.35} />
        <path d="M40 72l10 15 10-15" fill="none" stroke="var(--color-surface, #fff)" strokeOpacity={0.55} strokeWidth={2} />
        {/* neck and head */}
        <rect x="44.5" y="56" width="11" height="15" rx="4" fill="currentColor" fillOpacity={0.55} />
        <circle cx="50" cy="45" r="14.5" fill="currentColor" fillOpacity={0.55} />
        {/* mortarboard: cap band, board, tassel */}
        <path d="M35.5 33v7.5c4.5 3 9.5 4.3 14.5 4.3s10-1.3 14.5-4.3V33z" fill="currentColor" />
        <path d="M50 19l30 11-30 11-30-11z" fill="currentColor" />
        <path d="M50 30l22 3.5v12" fill="none" stroke="currentColor" strokeWidth={1.6} strokeLinecap="round" />
        <circle cx="72" cy="47" r="2.6" fill="currentColor" />
      </svg>
    </span>
  );
}
