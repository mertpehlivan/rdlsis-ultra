import { defineConfig, globalIgnores } from "eslint/config";
import nextVitals from "eslint-config-next/core-web-vitals";
import nextTs from "eslint-config-next/typescript";

/**
 * Project guard rails (docs/PLAN.md §9.6):
 *  - locale-aware navigation only through i18n/navigation.ts
 *  - network access only through lib/api (no raw fetch)
 *  - no hardcoded UI strings in JSX, no `locale === 'tr' ? … : …` branching
 *  - no window.confirm (destructive actions use AlertDialog with a typed reason)
 */
const restrictedNavigation = {
  paths: [
    {
      name: "next/link",
      message: "Use Link from '@/i18n/navigation' so the locale prefix is preserved.",
    },
    {
      name: "zod",
      message: "Import z from '@/lib/zod' (CSP-safe configuration: no eval probe).",
    },
    {
      name: "next/navigation",
      importNames: ["redirect", "permanentRedirect", "useRouter", "usePathname"],
      message: "Use the locale-aware helpers from '@/i18n/navigation'.",
    },
  ],
};

const restrictedSyntax = [
  {
    selector: "CallExpression[callee.name='fetch']",
    message: "Call the API through '@/lib/api' (api() in client code, serverApi() in RSC).",
  },
  {
    selector: "CallExpression[callee.object.name='window'][callee.property.name='fetch']",
    message: "Call the API through '@/lib/api'.",
  },
  {
    selector: "CallExpression[callee.name=/^(confirm|alert|prompt)$/]",
    message: "Use AlertDialog / Toast components instead of browser dialogs.",
  },
  {
    selector: "CallExpression[callee.object.name='window'][callee.property.name=/^(confirm|alert|prompt)$/]",
    message: "Use AlertDialog / Toast components instead of browser dialogs.",
  },
  {
    selector:
      "ConditionalExpression > BinaryExpression.test[operator=/^(===|==|!==|!=)$/] > Identifier[name='locale']",
    message: "Do not branch on the locale; put the text in the message catalogues.",
  },
  {
    selector:
      "ConditionalExpression > BinaryExpression.test[operator=/^(===|==|!==|!=)$/] > Literal[value=/^(tr|en|az)$/]",
    message: "Do not branch on the locale; put the text in the message catalogues.",
  },
];

export default defineConfig([
  ...nextVitals,
  ...nextTs,
  globalIgnores([".next/**", "out/**", "build/**", "next-env.d.ts"]),
  {
    rules: {
      "@typescript-eslint/no-explicit-any": "error",
      "@typescript-eslint/consistent-type-imports": ["error", { fixStyle: "inline-type-imports" }],
      "no-restricted-imports": ["error", restrictedNavigation],
      "no-restricted-syntax": ["error", ...restrictedSyntax],
      "react/jsx-no-literals": [
        "error",
        {
          noStrings: false,
          ignoreProps: true,
          allowedStrings: ["·", "—", "–", "/", ":", "*", "(", ")", "…", "→", "+", "©", "#", "%", "|", "-", ","],
        },
      ],
      "jsx-a11y/alt-text": "error",
      "jsx-a11y/aria-props": "error",
      "jsx-a11y/aria-proptypes": "error",
      "jsx-a11y/role-has-required-aria-props": "error",
      "jsx-a11y/role-supports-aria-props": "error",
    },
  },
  {
    files: ["i18n/navigation.ts", "lib/zod.ts"],
    rules: { "no-restricted-imports": "off" },
  },
  {
    files: ["lib/api/**"],
    rules: {
      "no-restricted-syntax": ["error", ...restrictedSyntax.filter((r) => !r.message.includes("'@/lib/api'"))],
    },
  },
]);
