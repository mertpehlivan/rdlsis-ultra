"use client";

import { useSyncExternalStore } from "react";

/**
 * Last-resort boundary for failures in the root layout itself, where neither the message
 * catalogues nor the stylesheet are available. The three strings mirror pages.errorTitle,
 * pages.errorBody and common.retry; the language comes from the URL. No error details are shown
 * (only the digest that matches the server log).
 */
const TEXT = {
  tr: {
    title: "Beklenmeyen bir sorun oluştu",
    body: "İsteğiniz şu anda tamamlanamadı. Lütfen biraz sonra yeniden deneyin.",
    retry: "Yeniden dene",
    code: "Hata kodu",
  },
  en: {
    title: "Something went wrong",
    body: "Your request could not be completed right now. Please try again in a moment.",
    retry: "Try again",
    code: "Error code",
  },
  az: {
    title: "Gözlənilməz xəta baş verdi",
    body: "Sorğunuzu hazırda tamamlamaq mümkün olmadı. Bir az sonra yenidən cəhd edin.",
    retry: "Yenidən cəhd et",
    code: "Xəta kodu",
  },
} as const;

type Lang = keyof typeof TEXT;

function langFromPath(): Lang {
  if (typeof window === "undefined") return "tr";
  const first = window.location.pathname.split("/")[1];
  return first === "en" || first === "az" ? first : "tr";
}

const subscribeNever = () => () => {};

export default function GlobalError({ error, retry }: { error: unknown; retry: () => void }) {
  const lang = useSyncExternalStore(subscribeNever, langFromPath, () => "tr" as Lang);
  const text = TEXT[lang];
  const digest = error instanceof Error && "digest" in error && typeof error.digest === "string" ? error.digest : null;
  return (
    <html lang={lang}>
      <body
        style={{
          margin: 0,
          minHeight: "100dvh",
          display: "grid",
          placeItems: "center",
          fontFamily: "system-ui, sans-serif",
          colorScheme: "light dark",
          padding: "1rem",
        }}
      >
        <main style={{ maxWidth: "32rem", textAlign: "center" }}>
          <h1 style={{ fontSize: "1.5rem", marginBottom: "0.5rem" }}>{text.title}</h1>
          <p style={{ lineHeight: 1.5 }}>{text.body}</p>
          {digest ? (
            <p style={{ fontFamily: "monospace", fontSize: "0.8rem" }}>
              {`${text.code}: ${digest}`}
            </p>
          ) : null}
          <button
            type="button"
            onClick={retry}
            style={{ marginTop: "1rem", padding: "0.5rem 1rem", fontSize: "1rem", cursor: "pointer" }}
          >
            {text.retry}
          </button>
        </main>
      </body>
    </html>
  );
}
