import { Fragment, type ReactNode } from "react";
import { isAppLocale } from "@/i18n/routing";
import { cn } from "@/lib/utils";

/**
 * Safe Markdown for CMS bodies (PLAN §12, no stored XSS): the text is parsed into React elements,
 * so raw HTML is shown as text and never interpreted. Supported: headings, paragraphs, emphasis,
 * inline code, fenced code, block quotes, ordered/unordered lists, rules and links with http(s),
 * mailto or site-relative targets only. Renders on the server; ships no JavaScript.
 */

type Block =
  | { type: "heading"; level: number; text: string }
  | { type: "paragraph"; text: string }
  | { type: "code"; text: string }
  | { type: "quote"; lines: string[] }
  | { type: "list"; ordered: boolean; items: string[] }
  | { type: "rule" };

const HEADING = /^(#{1,6})\s+(.*?)\s*#*\s*$/;
const BULLET = /^\s*[-*+]\s+(.*)$/;
const ORDERED = /^\s*\d{1,9}[.)]\s+(.*)$/;
const RULE = /^\s*([-*_])(\s*\1){2,}\s*$/;
const FENCE = /^\s*(```|~~~)/;

function parseBlocks(source: string): Block[] {
  const lines = source.replace(/\r\n?/g, "\n").split("\n");
  const blocks: Block[] = [];
  let i = 0;
  while (i < lines.length) {
    const line = lines[i] ?? "";
    if (!line.trim()) {
      i++;
      continue;
    }
    const fence = FENCE.exec(line);
    if (fence) {
      const marker = fence[1] ?? "```";
      const body: string[] = [];
      i++;
      while (i < lines.length && !(lines[i] ?? "").trim().startsWith(marker)) body.push(lines[i++] ?? "");
      i++;
      blocks.push({ type: "code", text: body.join("\n") });
      continue;
    }
    const heading = HEADING.exec(line);
    if (heading) {
      blocks.push({ type: "heading", level: heading[1]?.length ?? 1, text: heading[2] ?? "" });
      i++;
      continue;
    }
    if (RULE.test(line)) {
      blocks.push({ type: "rule" });
      i++;
      continue;
    }
    if (line.trimStart().startsWith(">")) {
      const quote: string[] = [];
      while (i < lines.length && (lines[i] ?? "").trimStart().startsWith(">")) {
        quote.push((lines[i] ?? "").trimStart().replace(/^>\s?/, ""));
        i++;
      }
      blocks.push({ type: "quote", lines: quote });
      continue;
    }
    const listMatch = BULLET.exec(line) ?? ORDERED.exec(line);
    if (listMatch) {
      const ordered = !BULLET.test(line);
      const pattern = ordered ? ORDERED : BULLET;
      const items: string[] = [];
      while (i < lines.length) {
        const current = lines[i] ?? "";
        const m = pattern.exec(current);
        if (m) {
          items.push(m[1] ?? "");
        } else if (current.trim() && /^\s{2,}/.test(current) && items.length) {
          items[items.length - 1] += ` ${current.trim()}`;
        } else {
          break;
        }
        i++;
      }
      blocks.push({ type: "list", ordered, items });
      continue;
    }
    const para: string[] = [];
    while (i < lines.length) {
      const current = lines[i] ?? "";
      if (!current.trim() || HEADING.test(current) || FENCE.test(current) || RULE.test(current)) break;
      if (current.trimStart().startsWith(">") || BULLET.test(current) || ORDERED.test(current)) break;
      para.push(current.trim());
      i++;
    }
    blocks.push({ type: "paragraph", text: para.join(" ") });
  }
  return blocks;
}

/** http(s), mailto and site-relative links only; site paths without a locale get the current one. */
function safeHref(raw: string, locale: string): { href: string; external: boolean } | null {
  const url = raw.trim();
  if (/^https?:\/\//i.test(url)) return { href: url, external: true };
  if (/^mailto:[^\s]+$/i.test(url)) return { href: url, external: false };
  if (url.startsWith("#")) return { href: url, external: false };
  if (url.startsWith("/") && !url.startsWith("//") && !url.includes("\\")) {
    const first = url.split(/[/?#]/)[1];
    return { href: isAppLocale(first) ? url : `/${locale}${url === "/" ? "" : url}`, external: false };
  }
  return null;
}

const INLINE =
  /(`[^`\n]+`)|(\*\*(?=\S)[\s\S]*?\S\*\*|__(?=\S)[\s\S]*?\S__)|(\*(?=[^\s*])[^*\n]*?[^\s*]\*|\*[^\s*]\*|(?<![\p{L}\p{N}])_(?=[^\s_])[^_\n]*?[^\s_]_(?![\p{L}\p{N}]))|(\[[^\]\n]+\]\([^)\s]+(?:\s+"[^"\n]*")?\))|(<(?:https?:\/\/|mailto:)[^>\s]+>)/gu;

function inline(text: string, locale: string, key = "i"): ReactNode[] {
  const out: ReactNode[] = [];
  let last = 0;
  let n = 0;
  for (const m of text.matchAll(INLINE)) {
    const start = m.index ?? 0;
    if (start > last) out.push(text.slice(last, start));
    const token = m[0];
    const k = `${key}-${n++}`;
    if (m[1]) {
      out.push(
        <code key={k} className="rounded bg-surface-2 px-1 py-0.5 font-mono text-[0.9em]">
          {token.slice(1, -1)}
        </code>,
      );
    } else if (m[2]) {
      out.push(<strong key={k}>{inline(token.slice(2, -2), locale, k)}</strong>);
    } else if (m[3]) {
      out.push(<em key={k}>{inline(token.slice(1, -1), locale, k)}</em>);
    } else if (m[4]) {
      const lm = /^\[([^\]]+)\]\(([^)\s]+)/.exec(token);
      const target = lm?.[2] ? safeHref(lm[2], locale) : null;
      const label = inline(lm?.[1] ?? "", locale, k);
      out.push(
        target ? (
          <a
            key={k}
            href={target.href}
            className="font-medium text-accent underline underline-offset-4 hover:no-underline"
            rel={target.external ? "noopener noreferrer" : undefined}
          >
            {label}
          </a>
        ) : (
          <Fragment key={k}>{label}</Fragment>
        ),
      );
    } else if (m[5]) {
      const url = token.slice(1, -1);
      const target = safeHref(url, locale);
      out.push(
        target ? (
          <a key={k} href={target.href} className="break-all text-accent underline underline-offset-4" rel="noopener noreferrer">
            {url.replace(/^mailto:/i, "")}
          </a>
        ) : (
          url
        ),
      );
    }
    last = start + token.length;
  }
  if (last < text.length) out.push(text.slice(last));
  return out;
}

export interface MarkdownProps {
  source: string | null | undefined;
  locale: string;
  /** Markdown "#" maps to h(1 + offset); pages pass 1 so the page title stays the only h1. */
  headingOffset?: number;
  lang?: string;
  className?: string;
}

export function Markdown({ source, locale, headingOffset = 1, lang, className }: MarkdownProps) {
  if (!source?.trim()) return null;
  const blocks = parseBlocks(source);
  return (
    <div lang={lang} className={cn("prose-portal flex flex-col gap-4 text-base leading-7", className)}>
      {blocks.map((b, i) => {
        const k = `b${i}`;
        switch (b.type) {
          case "heading": {
            const level = Math.min(6, b.level + headingOffset);
            const Tag = `h${level}` as "h2";
            return (
              <Tag key={k} className={cn("font-serif font-semibold", level <= 2 ? "mt-4 text-2xl" : level === 3 ? "mt-2 text-xl" : "text-lg")}>
                {inline(b.text, locale, k)}
              </Tag>
            );
          }
          case "paragraph":
            return <p key={k}>{inline(b.text, locale, k)}</p>;
          case "code":
            return (
              <pre key={k} className="overflow-x-auto rounded-md border border-border bg-surface-2 p-4 font-mono text-sm leading-6">
                <code>{b.text}</code>
              </pre>
            );
          case "quote":
            return (
              <blockquote key={k} className="border-s-4 border-accent/40 ps-4 text-muted italic">
                {inline(b.lines.join(" "), locale, k)}
              </blockquote>
            );
          case "list": {
            const List = b.ordered ? "ol" : "ul";
            return (
              <List key={k} className={cn("flex flex-col gap-1.5 ps-6", b.ordered ? "list-decimal" : "list-disc")}>
                {b.items.map((item, j) => (
                  <li key={`${k}-${j}`}>{inline(item, locale, `${k}-${j}`)}</li>
                ))}
              </List>
            );
          }
          case "rule":
            return <hr key={k} className="border-border" />;
          default:
            return null;
        }
      })}
    </div>
  );
}

/** Plain-text preview of Markdown (for cards and meta descriptions). */
export function markdownToText(source: string | null | undefined): string {
  if (!source) return "";
  return parseBlocks(source)
    .map((b) => (b.type === "list" ? b.items.join(" ") : b.type === "quote" ? b.lines.join(" ") : b.type === "rule" ? "" : b.text))
    .join(" ")
    .replace(/\[([^\]]+)\]\((?:[^()]|\([^)]*\))*\)/g, "$1")
    .replace(/<\/?[a-z][^>]*>/gi, " ")
    .replace(/[*_`]+/g, "")
    .replace(/\s+/g, " ")
    .trim();
}
