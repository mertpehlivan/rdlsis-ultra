import { cn } from "@/lib/utils";
import { AcademicAvatar } from "./academic-avatar";

/**
 * Researcher photo, or the academic placeholder portrait when there is none. Fixed square size either way, so lists do not shift while
 * photos load; the image is decorative (the name is always next to it).
 */
export function ResearcherAvatar({ photoUrl, className }: { name: string; photoUrl: string | null | undefined; className: string }) {
  if (photoUrl) {
    return (
      // eslint-disable-next-line @next/next/no-img-element -- versioned API image; sizes come from the class
      <img src={photoUrl} alt="" loading="lazy" decoding="async" className={cn("shrink-0 rounded-full border border-border bg-surface-2 object-cover", className)} />
    );
  }
  return <AcademicAvatar className={className} />;
}
