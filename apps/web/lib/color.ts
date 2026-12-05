/**
 * Institution accent colour → WCAG 2.2 AA-safe tokens for both themes.
 * The configured colour is darkened (light theme) or lightened (dark theme) until it reaches
 * 4.5:1 against the page background, so any brand colour yields readable links and buttons.
 */

export const DEFAULT_ACCENT = "#1d4f91";
const LIGHT_BG = "#ffffff";
const DARK_BG = "#17181b";
const AA = 4.5;

type Rgb = [number, number, number];

export function isHexColor(value: string | null | undefined): value is string {
  return typeof value === "string" && /^#[0-9a-fA-F]{6}$/.test(value);
}

function toRgb(hex: string): Rgb {
  const n = Number.parseInt(hex.slice(1), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

function toHex([r, g, b]: Rgb): string {
  return "#" + [r, g, b].map((c) => Math.round(c).toString(16).padStart(2, "0")).join("");
}

function channel(c: number): number {
  const s = c / 255;
  return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
}

export function luminance(hex: string): number {
  const [r, g, b] = toRgb(hex);
  return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
}

export function contrast(a: string, b: string): number {
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

function mix(hex: string, target: string, amount: number): string {
  const a = toRgb(hex);
  const b = toRgb(target);
  return toHex([0, 1, 2].map((i) => a[i] + (b[i] - a[i]) * amount) as Rgb);
}

function ensureContrast(hex: string, background: string, towards: string): string {
  let current = hex;
  for (let step = 1; step <= 20 && contrast(current, background) < AA; step++) {
    current = mix(hex, towards, step * 0.05);
  }
  return current;
}

function foregroundFor(hex: string): string {
  return contrast(hex, "#ffffff") >= contrast(hex, "#111214") ? "#ffffff" : "#111214";
}

export interface AccentPalette {
  light: string;
  lightFg: string;
  dark: string;
  darkFg: string;
  /** The configured colour as-is, for filled surfaces (header bar, profile banner) in both themes. */
  brand: string;
  brandFg: string;
}

export function accentPalette(primary: string | null | undefined): AccentPalette {
  const base = isHexColor(primary) ? primary.toLowerCase() : DEFAULT_ACCENT;
  const light = ensureContrast(base, LIGHT_BG, "#000000");
  const dark = ensureContrast(base, DARK_BG, "#ffffff");
  return { light, lightFg: foregroundFor(light), dark, darkFg: foregroundFor(dark), brand: base, brandFg: foregroundFor(base) };
}

/** CSS custom properties consumed by app/globals.css. */
export function accentStyle(primary: string | null | undefined): Record<string, string> {
  const p = accentPalette(primary);
  return {
    "--accent-light": p.light,
    "--accent-light-fg": p.lightFg,
    "--accent-dark": p.dark,
    "--accent-dark-fg": p.darkFg,
    "--brand": p.brand,
    "--brand-fg": p.brandFg,
  };
}

/** Applies the palette to the live document (used after an institution colour change). */
export function applyAccent(primary: string | null | undefined): void {
  if (typeof document === "undefined") return;
  for (const [k, v] of Object.entries(accentStyle(primary))) {
    document.documentElement.style.setProperty(k, v);
  }
}
