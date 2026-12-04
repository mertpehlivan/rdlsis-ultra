"use client";

import { ResearchAreasSection, VisibilityCard } from "@/features/cv/cv-privacy";
import { ContactCard, EmploymentSection, LanguagesSection } from "@/features/cv/cv-sections";
import { cvApi, peopleApi } from "@/lib/api/endpoints";
import type { PersonDetail } from "@/lib/api/types";
import { useRefreshPerson } from "./person-query";

const NO_CONTACT = { phone: null, office: null, website: null, contactPublic: false };

/** Ş4 contact details of a managed person (same endpoint as self-service; audited as on-behalf). */
export function ContactTab({ person }: { person: PersonDetail }) {
  const refresh = useRefreshPerson(person.id);
  return (
    <ContactCard contact={person.contact ?? NO_CONTACT} onSave={(input) => cvApi.saveContact(person.id, input)} onSaved={refresh} />
  );
}

/** Ş3 employment history outside the institution. */
export function EmploymentTab({ person }: { person: PersonDetail }) {
  const refresh = useRefreshPerson(person.id);
  return (
    <EmploymentSection
      items={person.employment ?? []}
      onSave={(id, input) => peopleApi.saveEmployment(person.id, id, input)}
      onRemove={(id) => peopleApi.removeEmployment(person.id, id)}
      onChanged={refresh}
    />
  );
}

/** Ş5 language proficiency (CEFR) and exam results. */
export function LanguagesTab({ person }: { person: PersonDetail }) {
  const refresh = useRefreshPerson(person.id);
  return (
    <LanguagesSection
      items={person.languageSkills ?? []}
      onSave={(id, input) => peopleApi.saveLanguage(person.id, id, input)}
      onRemove={(id) => peopleApi.removeLanguage(person.id, id)}
      onChanged={refresh}
    />
  );
}

const NO_VISIBILITY = { publicProfile: false, employmentPublic: false, languagesPublic: false, researchAreasPublic: true, contactPublic: false };

/** M7 profile and section visibility of a managed person (admin endpoint; audited as on-behalf). */
export function VisibilityTab({ person }: { person: PersonDetail }) {
  const refresh = useRefreshPerson(person.id);
  const contact = person.contact ?? NO_CONTACT;
  return (
    <VisibilityCard
      visibility={person.visibility ?? { ...NO_VISIBILITY, publicProfile: person.publicProfile, contactPublic: contact.contactPublic }}
      contact={contact}
      onSave={(input) => peopleApi.setVisibility(person.id, input)}
      onSaveContact={(c) => cvApi.saveContact(person.id, c)}
      onSaved={refresh}
    />
  );
}

/** T4 fields of expertise (area / sub-area per language, keywords, OECD FORD field). */
export function ResearchAreasTab({ person }: { person: PersonDetail }) {
  const refresh = useRefreshPerson(person.id);
  return (
    <ResearchAreasSection
      items={person.researchAreas ?? []}
      onSave={(id, input) => peopleApi.saveResearchArea(person.id, id, input)}
      onRemove={(id) => peopleApi.removeResearchArea(person.id, id)}
      onChanged={refresh}
    />
  );
}
