import { createNavigation } from "next-intl/navigation";
import { routing } from "./routing";

/** The only place allowed to wrap Next's navigation APIs (enforced by ESLint). */
export const { Link, redirect, usePathname, useRouter, getPathname, permanentRedirect } =
  createNavigation(routing);
