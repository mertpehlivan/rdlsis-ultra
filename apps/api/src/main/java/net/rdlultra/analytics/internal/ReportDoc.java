package net.rdlultra.analytics.internal;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A rendered report (istatistik.md §5): header block (scope, filters, period, counting, sources, data date,
 * live or frozen), sections (tables of metric rows or text entries) and the definitions of every metric used.
 * Rendered as XLSX (numeric cells stay numeric, one sheet per section, a definitions sheet) or as an
 * institution-branded PDF (embedded Liberation Sans: Turkish and Azerbaijani glyphs).
 */
final class ReportDoc {

    /** A table section ({@code columns} → header labels) or a text section ({@code entries}). */
    record Section(String title, String note, LinkedHashMap<String, String> columns, List<Map<String, Object>> rows,
                   List<String> entries) {

        static Section table(String title, String note, LinkedHashMap<String, String> columns, List<Map<String, Object>> rows) {
            return new Section(title, note, columns, rows, null);
        }

        static Section text(String title, String note, List<String> entries) {
            return new Section(title, note, null, List.of(), entries);
        }
    }

    final String title;
    final String institution;
    final String brandColor;
    final String locale;
    final LinkedHashMap<String, String> header = new LinkedHashMap<>();
    final List<Section> sections = new ArrayList<>();
    final List<Map<String, Object>> definitions = new ArrayList<>();
    String watermark;

    ReportDoc(String title, String institution, String brandColor, String locale) {
        this.title = title;
        this.institution = institution;
        this.brandColor = brandColor;
        this.locale = locale;
    }

    static String t(String locale, String tr, String en, String az) {
        return switch (locale == null ? "tr" : locale) {
            case "en" -> en;
            case "az" -> az;
            default -> tr;
        };
    }

    // ------------------------------------------------------------------ XLSX

    byte[] xlsx() {
        List<ExportWriter.Sheet> sheets = new ArrayList<>();
        List<Map<String, Object>> head = new ArrayList<>();
        head.add(kv(t(locale, "Rapor", "Report", "Hesabat"), title));
        head.add(kv(t(locale, "Kurum", "Institution", "Təşkilat"), institution));
        header.forEach((k, v) -> head.add(kv(k, v)));
        head.add(kv(t(locale, "Filigran", "Watermark", "Su nişanı"), watermark));
        sheets.add(new ExportWriter.Sheet(t(locale, "Rapor", "Report", "Hesabat"), head));
        Set<String> names = new LinkedHashSet<>();
        int i = 1;
        for (Section s : sections) {
            String name = uniqueName(names, i++ + " " + s.title());
            List<Map<String, Object>> rows = new ArrayList<>();
            if (s.entries() != null) {
                s.entries().forEach(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put(s.title(), e);
                    rows.add(m);
                });
            } else {
                for (Map<String, Object> r : s.rows()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    s.columns().forEach((key, label) -> m.put(label, cell(r.get(key))));
                    rows.add(m);
                }
                if (rows.isEmpty()) {
                    // empty section: one "no data" row (first column carries the text; no columns at all → own column)
                    Map<String, Object> m = new LinkedHashMap<>();
                    String noData = t(locale, "Veri yok", "No data", "Məlumat yoxdur");
                    if (s.columns().isEmpty()) {
                        m.put(t(locale, "Bilgi", "Information", "Məlumat"), noData);
                    } else {
                        s.columns().values().forEach(label -> m.put(label, m.isEmpty() ? noData : null));
                    }
                    rows.add(m);
                }
            }
            if (s.note() != null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put(rows.isEmpty() || rows.getFirst().isEmpty() ? "note" : rows.getFirst().keySet().iterator().next(),
                        t(locale, "Not: ", "Note: ", "Qeyd: ") + s.note());
                rows.add(m);
            }
            sheets.add(new ExportWriter.Sheet(name, rows));
        }
        sheets.add(new ExportWriter.Sheet(t(locale, "Tanımlar", "Definitions", "Təriflər"), definitions));
        return ExportWriter.xlsx(sheets);
    }

    private static String uniqueName(Set<String> used, String raw) {
        String n = raw.replaceAll("[\\\\/?*\\[\\]:]", " ");
        n = n.length() > 31 ? n.substring(0, 31) : n;
        String out = n;
        for (int k = 2; used.contains(out); k++) {
            out = (n.length() > 28 ? n.substring(0, 28) : n) + "~" + k;
        }
        used.add(out);
        return out;
    }

    private static Object cell(Object v) {
        if (v == null || v instanceof Number || v instanceof String) {
            return v;
        }
        return String.valueOf(v);
    }

    private static Map<String, Object> kv(String k, Object v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("field", k);
        m.put("value", v == null ? "" : String.valueOf(v));
        return m;
    }

    // ------------------------------------------------------------------ PDF

    private static volatile BaseFont regular;
    private static volatile BaseFont bold;

    static BaseFont font(boolean b) {
        try {
            if (b && bold == null) {
                bold = load("liberation/LiberationSans-Bold.ttf");
            } else if (!b && regular == null) {
                regular = load("font-fallback/LiberationSans-Regular.ttf");
            }
            return b ? bold : regular;
        } catch (IOException | DocumentException e) {
            throw new IllegalStateException("PDF font not available", e);
        }
    }

    private static BaseFont load(String resource) throws IOException, DocumentException {
        try (InputStream in = ReportDoc.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException(resource);
            }
            byte[] bytes = in.readAllBytes();
            return BaseFont.createFont(resource, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, bytes, null);
        }
    }

    byte[] pdf() {
        int maxCols = sections.stream().filter(s -> s.columns() != null).mapToInt(s -> s.columns().size()).max().orElse(0);
        Rectangle size = maxCols > 7 ? PageSize.A4.rotate() : PageSize.A4;
        Color brand = color(brandColor);
        Font h1 = new Font(font(true), 15, Font.NORMAL, brand);
        Font h2 = new Font(font(true), 11, Font.NORMAL, brand);
        Font body = new Font(font(false), 8.5f);
        Font small = new Font(font(false), 7.5f, Font.NORMAL, new Color(90, 90, 90));
        Font th = new Font(font(true), 8, Font.NORMAL, Color.WHITE);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Document doc = new Document(size, 36, 36, 54, 42);
            PdfWriter writer = PdfWriter.getInstance(doc, out);
            writer.setPageEvent(new Frame(institution, watermark, brand, small, locale));
            doc.addTitle(title);
            doc.addCreator("RDL Ultra");
            doc.open();
            doc.add(new Paragraph(title, h1));
            PdfPTable meta = new PdfPTable(new float[]{1.2f, 3.8f});
            meta.setWidthPercentage(100);
            meta.setSpacingBefore(6);
            meta.setSpacingAfter(8);
            header.forEach((k, v) -> {
                meta.addCell(cell(k, small, null));
                meta.addCell(cell(v, body, null));
            });
            doc.add(meta);
            for (Section s : sections) {
                Paragraph p = new Paragraph(s.title(), h2);
                p.setSpacingBefore(8);
                p.setSpacingAfter(4);
                doc.add(p);
                if (s.entries() != null) {
                    for (String e : s.entries()) {
                        Paragraph ep = new Paragraph(e, body);
                        ep.setIndentationLeft(12);
                        ep.setFirstLineIndent(-12);
                        ep.setSpacingAfter(2);
                        doc.add(ep);
                    }
                    if (s.entries().isEmpty()) {
                        doc.add(new Paragraph("—", body));
                    }
                } else {
                    PdfPTable t = new PdfPTable(Math.max(1, s.columns().size()));
                    t.setWidthPercentage(100);
                    t.setHeaderRows(1);
                    s.columns().values().forEach(l -> t.addCell(cell(l, th, brand)));
                    for (Map<String, Object> r : s.rows()) {
                        s.columns().keySet().forEach(k -> {
                            PdfPCell c = cell(format(r.get(k)), body, null);
                            if (r.get(k) instanceof Number) {
                                c.setHorizontalAlignment(Element.ALIGN_RIGHT);
                            }
                            t.addCell(c);
                        });
                    }
                    if (s.rows().isEmpty()) {
                        PdfPCell c = cell("—", body, null);
                        c.setColspan(Math.max(1, s.columns().size()));
                        t.addCell(c);
                    }
                    doc.add(t);
                }
                if (s.note() != null) {
                    Paragraph n = new Paragraph(t(locale, "Not: ", "Note: ", "Qeyd: ") + s.note(), small);
                    n.setSpacingBefore(2);
                    doc.add(n);
                }
            }
            if (!definitions.isEmpty()) {
                Paragraph p = new Paragraph(t(locale, "Tanımlar", "Definitions", "Təriflər"), h2);
                p.setSpacingBefore(10);
                doc.add(p);
                for (Map<String, Object> d : definitions) {
                    Paragraph dp = new Paragraph();
                    dp.add(new Chunk(d.get("metric") + " · " + d.get("label") + ": ", new Font(font(true), 7.5f)));
                    dp.add(new Chunk(String.valueOf(d.getOrDefault("definition", "")), small));
                    dp.setSpacingAfter(2);
                    doc.add(dp);
                }
            }
            doc.close();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String format(Object v) {
        if (v == null) {
            return "—";
        }
        if (v instanceof BigDecimal b) {
            return b.stripTrailingZeros().toPlainString();
        }
        if (v instanceof Boolean b) {
            return b ? "+" : "–";
        }
        return String.valueOf(v);
    }

    private static PdfPCell cell(String text, Font f, Color bg) {
        PdfPCell c = new PdfPCell(new Phrase(text == null ? "" : text, f));
        c.setPadding(3);
        c.setBorderColor(new Color(210, 210, 210));
        if (bg != null) {
            c.setBackgroundColor(bg);
        }
        return c;
    }

    static Color color(String hex) {
        if (hex != null && hex.matches("^#?[0-9A-Fa-f]{6}$")) {
            String h = hex.startsWith("#") ? hex.substring(1) : hex;
            return new Color(Integer.parseInt(h, 16));
        }
        return new Color(0x1F, 0x3A, 0x5F);
    }

    /** Brand bar with the institution name on every page; watermark and page number in the footer. */
    private static final class Frame extends PdfPageEventHelper {
        private final String institution;
        private final String watermark;
        private final Color brand;
        private final Font small;
        private final String locale;

        Frame(String institution, String watermark, Color brand, Font small, String locale) {
            this.institution = institution;
            this.watermark = watermark;
            this.brand = brand;
            this.small = small;
            this.locale = locale;
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            PdfContentByte cb = writer.getDirectContent();
            Rectangle page = document.getPageSize();
            cb.saveState();
            cb.setColorFill(brand);
            cb.rectangle(0, page.getHeight() - 30, page.getWidth(), 30);
            cb.fill();
            cb.restoreState();
            ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(institution, new Font(font(true), 10, Font.NORMAL, Color.WHITE)),
                    36, page.getHeight() - 19, 0);
            ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(watermark == null ? "" : watermark, small), 36, 22, 0);
            ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase(t(locale, "Sayfa ", "Page ", "Səhifə ")
                    + writer.getPageNumber(), small), page.getWidth() - 36, 22, 0);
        }
    }
}
