import { serializeJsonLd, type JsonLd as JsonLdData } from "@/lib/public/seo";

/** Structured data block; the payload is escaped so no `</script>` can break out of it. */
export function JsonLd({ data }: { data: JsonLdData | JsonLdData[] }) {
  return <script type="application/ld+json" dangerouslySetInnerHTML={{ __html: serializeJsonLd(data) }} />;
}
