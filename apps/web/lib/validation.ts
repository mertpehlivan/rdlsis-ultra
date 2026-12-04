import { z } from "@/lib/zod";
import { LIMITS, ROR_PATTERN, type ValidationKey } from "@/lib/validation-keys";

/**
 * Client-side rules mirroring the server (PasswordPolicy, SettingsData, request records).
 * Error messages are message keys under `validation.*`; FormField translates them.
 */

// Zod-free helpers (limits, message keys) live in validation-keys.ts so that components which only
// translate errors do not download zod; re-exported here for existing imports.
export {
  isValidationKey,
  LIMITS,
  ROR_PATTERN,
  validationKeyForServerCode,
  type ValidationKey,
} from "@/lib/validation-keys";

const k = (key: ValidationKey) => ({ error: key });

export const requiredText = () => z.string().trim().min(1, k("required"));

export const emailField = () => requiredText().pipe(z.email(k("email")));

export const optionalEmailField = () =>
  z
    .string()
    .trim()
    .refine((v) => v === "" || z.email().safeParse(v).success, k("email"));

export const passwordField = () =>
  z
    .string()
    .min(LIMITS.passwordMin, k("passwordTooShort"))
    .max(LIMITS.passwordMax, k("passwordTooLong"))
    .refine((p) => new Set(p).size >= 4, k("passwordTooSimple"));

/** Server rule: the password must not contain the local part of the account's e-mail. */
export function passwordContainsEmail(password: string, email: string | null | undefined): boolean {
  const local = email?.split("@")[0]?.toLowerCase();
  return !!local && password.toLowerCase().includes(local);
}

export const otpField = () =>
  z
    .string()
    .trim()
    .regex(/^\d{6}$/, k("otp"));

export const displayNameField = () => requiredText().max(LIMITS.nameMax, k("nameTooLong"));

export const reasonField = () => z.string().trim().min(LIMITS.reasonMin, k("reasonRequired"));

export const optionalUuidField = () =>
  z
    .string()
    .trim()
    .refine((v) => v === "" || z.uuid().safeParse(v).success, k("uuid"));

export const localeEnum = z.enum(["tr", "en", "az"]);


/** Shape shared by the setup wizard and the institution settings page. */
export const institutionSchema = z
  .object({
    name: z.object({ tr: z.string().trim(), en: z.string().trim(), az: z.string().trim() }),
    shortName: z.string().trim().max(LIMITS.shortNameMax, k("shortNameTooLong")),
    rorId: z
      .string()
      .trim()
      .refine((v) => v === "" || ROR_PATTERN.test(v), k("rorId")),
    countryCode: z
      .string()
      .trim()
      .regex(/^[A-Z]{2}$/, k("countryCode")),
    regionProfile: z.enum(["TR", "AZ"]),
    defaultLocale: localeEnum,
    requiredLocales: z.array(localeEnum).min(1, k("localesRequired")),
    primaryColor: z.string().regex(/^#[0-9a-fA-F]{6}$/, k("hexColor")),
    publicBaseUrl: z
      .string()
      .trim()
      .max(255, k("invalid"))
      .refine((v) => v === "" || /^https?:\/\/[^\s]+$/.test(v), k("url")),
    contactEmail: optionalEmailField(),
    nameVariants: z.string(),
    publicProfileDefault: z.boolean(),
  })
  .superRefine((v, ctx) => {
    if (!v.requiredLocales.includes(v.defaultLocale)) {
      ctx.addIssue({ code: "custom", path: ["defaultLocale"], message: "defaultLocaleRequired" });
    }
    if (v.requiredLocales.some((l) => v.name[l] === "")) {
      ctx.addIssue({ code: "custom", path: ["name"], message: "missingTranslations" });
    }
  });

export type InstitutionFormValues = z.input<typeof institutionSchema>;
