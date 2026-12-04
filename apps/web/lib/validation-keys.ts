import type { Messages } from "@/i18n/messages";

/** Validation limits and message keys shared by forms and error translation (no zod). */

export const LIMITS = {
  passwordMin: 10,
  passwordMax: 128,
  nameMax: 200,
  shortNameMax: 40,
  reasonMin: 5,
} as const;

export const ROR_PATTERN = /^(https:\/\/ror\.org\/)?0[a-z0-9]{6}[0-9]{2}$/;

export type ValidationKey = keyof Messages["validation"];

const VALIDATION_KEYS = [
  "required",
  "email",
  "passwordTooShort",
  "passwordTooLong",
  "passwordTooSimple",
  "passwordContainsEmail",
  "passwordsMismatch",
  "otp",
  "countryCode",
  "hexColor",
  "rorId",
  "url",
  "uuid",
  "nameTooLong",
  "shortNameTooLong",
  "roleCode",
  "localesRequired",
  "defaultLocaleRequired",
  "missingTranslations",
  "reasonRequired",
  "dateOrder",
  "setupToken",
  "invalid",
] as const satisfies readonly ValidationKey[];

export function isValidationKey(value: string): value is ValidationKey {
  return (VALIDATION_KEYS as readonly string[]).includes(value);
}

/** Maps Bean Validation constraint names (validation_failed → errors[].code) to message keys. */
export function validationKeyForServerCode(code: string): ValidationKey {
  switch (code) {
    case "NotBlank":
    case "NotNull":
    case "NotEmpty":
      return "required";
    case "Email":
      return "email";
    default:
      return "invalid";
  }
}
