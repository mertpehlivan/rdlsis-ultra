import {
  Award,
  BookOpenText,
  BriefcaseBusiness,
  Database,
  FlaskConical,
  FolderKanban,
  FolderOpen,
  GraduationCap,
  Landmark,
  Palette,
  ShieldCheck,
  type LucideIcon,
} from "lucide-react";

/** Icons of the record-type groups (record_group reference list), shared by the panel and the public profile. */
const GROUP_ICONS: Record<string, LucideIcon> = {
  publications: BookOpenText,
  projects: FolderKanban,
  intellectual_property: ShieldCheck,
  scientific_activities: FlaskConical,
  achievements: Award,
  scientific_data: Database,
  art_works: Palette,
  institutional_reputation: Landmark,
  education: GraduationCap,
  professional_experience: BriefcaseBusiness,
};

/** Icon of a record group; a group an institution adds gets a folder. */
export function recordGroupIcon(code: string): LucideIcon {
  return GROUP_ICONS[code] ?? FolderOpen;
}
