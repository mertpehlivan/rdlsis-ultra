"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Callout } from "@/components/ui/callout";
import { Skeleton } from "@/components/ui/skeleton";
import { cvApi } from "@/lib/api/endpoints";
import type { Uuid } from "@/lib/api/types";
import { useProblemMessage } from "@/lib/use-messages";
import { ResearchAreasSection, VisibilityCard } from "./cv-privacy";
import { ContactCard, EmploymentSection, LanguagesSection } from "./cv-sections";

/**
 * Person-level CV parts (M7 visibility, T4 research areas, Ş3 employment history, Ş4 contact, Ş5 language skills). The owner reads
 * /me/cv; a manager editing on behalf reads /people/{id}/cv. Writes go to /people/{id}/… for both.
 */
export function CvProfile({ personId, onBehalf }: { personId: Uuid; onBehalf: boolean }) {
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const key = ["cv", personId, "profile"] as const;
  const cv = useQuery({ queryKey: key, queryFn: () => (onBehalf ? cvApi.get(personId) : cvApi.mine()) });
  const refresh = () => queryClient.invalidateQueries({ queryKey: key });

  if (cv.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-48 w-full" />
        <Skeleton className="h-32 w-full" />
      </div>
    );
  }
  if (cv.isError) return <Callout variant="danger">{problem(cv.error)}</Callout>;

  return (
    <div className="flex flex-col gap-6">
      {cv.data.visibility ? (
        <VisibilityCard
          visibility={cv.data.visibility}
          contact={cv.data.contact}
          onSave={(input) => cvApi.setVisibility(personId, input)}
          onSaveContact={(contact) => cvApi.saveContact(personId, contact)}
          onSaved={refresh}
        />
      ) : null}
      {cv.data.researchAreas ? (
        <ResearchAreasSection
          items={cv.data.researchAreas}
          onSave={(id, input) => cvApi.saveResearchArea(personId, id, input)}
          onRemove={(id) => cvApi.removeResearchArea(personId, id)}
          onChanged={refresh}
        />
      ) : null}
      <EmploymentSection
        items={cv.data.employment}
        onSave={(id, input) => cvApi.saveEmployment(personId, id, input)}
        onRemove={(id) => cvApi.removeEmployment(personId, id)}
        onChanged={refresh}
      />
      <LanguagesSection
        items={cv.data.languageSkills}
        onSave={(id, input) => cvApi.saveLanguage(personId, id, input)}
        onRemove={(id) => cvApi.removeLanguage(personId, id)}
        onChanged={refresh}
      />
      <ContactCard contact={cv.data.contact} onSave={(input) => cvApi.saveContact(personId, input)} onSaved={refresh} />
    </div>
  );
}
