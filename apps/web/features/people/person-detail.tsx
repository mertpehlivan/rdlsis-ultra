"use client";

import { BookOpenText, Inbox, UserCheck, UserX } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { Link } from "@/i18n/navigation";
import { peopleApi } from "@/lib/api/endpoints";
import type { LocaleCode, PersonDetail as Person, Uuid } from "@/lib/api/types";
import { useProblemMessage } from "@/lib/use-messages";
import { AccountTab } from "./account-tab";
import { ContactTab, EmploymentTab, LanguagesTab, ResearchAreasTab, VisibilityTab } from "./cv-tabs";
import { EraseZone } from "./erase-zone";
import { PersonStatusBadge } from "./person-status-badge";
import { AffiliationsTab, AppointmentsTab, DegreesTab, IdentifiersTab, TitlesTab } from "./person-parts";
import { ProfileTab } from "./profile-tab";
import { usePerson, useRefreshPerson } from "./person-query";

const TABS = [
  "profile",
  "affiliations",
  "titles",
  "degrees",
  "researchAreas",
  "employment",
  "languages",
  "contact",
  "visibility",
  "appointments",
  "identifiers",
  "account",
] as const;
type Tab = (typeof TABS)[number];

export interface PersonDetailProps {
  personId: Uuid;
  requiredLocales: readonly LocaleCode[];
  canManageRoles: boolean;
  canInvite: boolean;
  canErase: boolean;
}

export function PersonDetail({ personId, requiredLocales, canManageRoles, canInvite, canErase }: PersonDetailProps) {
  const t = useTranslations("people");
  const problem = useProblemMessage();
  const person = usePerson(personId);
  const [tab, setTab] = useState<Tab>("profile");

  if (person.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-24 w-full" />
        <Skeleton className="h-10 w-full max-w-2xl" />
        <Skeleton className="h-72 w-full" />
      </div>
    );
  }
  if (person.isError) {
    return <Callout variant="danger">{problem(person.error)}</Callout>;
  }
  const p = person.data;
  const erased = p.status === "ERASED";

  return (
    <div className="flex flex-col gap-6">
      <PersonHeader person={p} />
      {erased ? <Callout variant="warning">{t("erasedNotice")}</Callout> : null}
      <Tabs value={tab} onValueChange={(v) => setTab(v as Tab)}>
        <div className="-mx-1 overflow-x-auto px-1 pb-1">
          <TabsList aria-label={t("tabsLabel")}>
            {TABS.map((k) => (
              <TabsTrigger key={k} value={k} disabled={erased && k !== "profile"}>
                {t(`tabs.${k}`)}
              </TabsTrigger>
            ))}
          </TabsList>
        </div>
        <TabsContent value="profile" className="mt-5">
          <ProfileTab person={p} requiredLocales={requiredLocales} />
        </TabsContent>
        <TabsContent value="affiliations" className="mt-5">
          <AffiliationsTab person={p} />
        </TabsContent>
        <TabsContent value="titles" className="mt-5">
          <TitlesTab person={p} />
        </TabsContent>
        <TabsContent value="degrees" className="mt-5">
          <DegreesTab person={p} />
        </TabsContent>
        <TabsContent value="researchAreas" className="mt-5">
          <ResearchAreasTab person={p} />
        </TabsContent>
        <TabsContent value="employment" className="mt-5">
          <EmploymentTab person={p} />
        </TabsContent>
        <TabsContent value="languages" className="mt-5">
          <LanguagesTab person={p} />
        </TabsContent>
        <TabsContent value="contact" className="mt-5">
          <ContactTab person={p} />
        </TabsContent>
        <TabsContent value="visibility" className="mt-5">
          <VisibilityTab person={p} />
        </TabsContent>
        <TabsContent value="appointments" className="mt-5">
          <AppointmentsTab person={p} canManage={canManageRoles} />
        </TabsContent>
        <TabsContent value="identifiers" className="mt-5">
          <IdentifiersTab person={p} />
        </TabsContent>
        <TabsContent value="account" className="mt-5">
          <AccountTab person={p} canInvite={canInvite} />
        </TabsContent>
      </Tabs>
      {canErase && !erased ? <EraseZone person={p} /> : null}
    </div>
  );
}

function PersonHeader({ person: p }: { person: Person }) {
  const t = useTranslations("people");
  const refresh = useRefreshPerson(p.id);
  const [statusOpen, setStatusOpen] = useState(false);
  const leaving = p.status === "ACTIVE";
  const name = `${p.givenName} ${p.familyName}`;

  return (
    <section className="flex flex-col gap-4 rounded-lg border border-border bg-surface p-5 shadow-card sm:flex-row sm:items-start sm:justify-between">
      <div className="flex min-w-0 items-start gap-4">
        <span
          aria-hidden="true"
          className="flex size-12 shrink-0 items-center justify-center rounded-full bg-accent-soft font-serif text-lg font-semibold text-accent"
        >
          {(p.givenName[0] ?? "") + (p.familyName[0] ?? "")}
        </span>
        <div className="flex min-w-0 flex-col gap-1">
          <p className="font-serif text-xl font-semibold">{name}</p>
          <div className="flex flex-wrap items-center gap-2 text-sm text-muted">
            <PersonStatusBadge status={p.status} />
            <Badge variant="outline">
              <span className="font-mono">{p.publicId}</span>
            </Badge>
            {p.email ? <span className="break-all">{p.email}</span> : null}
          </div>
        </div>
      </div>
      {p.status !== "ERASED" ? (
        <div className="flex flex-wrap gap-2">
          <Button asChild variant="secondary" size="sm">
            <Link href={`/panel/admin/people/${p.id}/cv`}>
              <BookOpenText aria-hidden="true" />
              {t("editOnBehalf")}
            </Link>
          </Button>
          <Button asChild variant="secondary" size="sm">
            <Link href={`/panel/admin/people/${p.id}/cv/inbox`}>
              <Inbox aria-hidden="true" />
              {t("inboxOnBehalf")}
            </Link>
          </Button>
          <Button variant="ghost" size="sm" onClick={() => setStatusOpen(true)}>
            {leaving ? <UserX aria-hidden="true" /> : <UserCheck aria-hidden="true" />}
            {leaving ? t("markLeft") : t("reactivate")}
          </Button>
        </div>
      ) : null}
      <ConfirmDialog
        open={statusOpen}
        onOpenChange={setStatusOpen}
        title={leaving ? t("markLeftTitle") : t("reactivateTitle")}
        description={leaving ? t("markLeftDescription", { name }) : t("reactivateDescription", { name })}
        confirmLabel={leaving ? t("markLeft") : t("reactivate")}
        destructive={leaving}
        requireReason
        onConfirm={async (reason) => {
          await peopleApi.setStatus(p.id, leaving ? "LEFT" : "ACTIVE", reason);
          toast.success(t("statusChanged"));
          await refresh();
        }}
      />
    </section>
  );
}
