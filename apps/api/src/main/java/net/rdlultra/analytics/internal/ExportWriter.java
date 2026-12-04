package net.rdlultra.analytics.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * CSV and XLSX writers without third-party dependencies. XLSX is written as a minimal
 * SpreadsheetML package (inline strings, numeric cells stay numeric) with one sheet per table.
 */
final class ExportWriter {

    /** A named table. */
    record Sheet(String name, List<Map<String, Object>> rows) {
    }

    private ExportWriter() {
    }

    static List<String> columns(List<Map<String, Object>> rows) {
        Set<String> cols = new LinkedHashSet<>();
        rows.forEach(r -> cols.addAll(r.keySet()));
        return new ArrayList<>(cols);
    }

    static byte[] csv(List<String> headerLines, List<Map<String, Object>> rows) {
        StringBuilder b = new StringBuilder("﻿");
        for (String h : headerLines) {
            b.append("# ").append(h.replace("\n", " ")).append("\r\n");
        }
        List<String> cols = columns(rows);
        b.append(String.join(",", cols.stream().map(ExportWriter::csvCell).toList())).append("\r\n");
        for (Map<String, Object> r : rows) {
            List<String> cells = new ArrayList<>();
            for (String c : cols) {
                Object v = r.get(c);
                cells.add(v == null ? "" : csvCell(String.valueOf(v)));
            }
            b.append(String.join(",", cells)).append("\r\n");
        }
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    static String csvCell(String s) {
        // formula injection guard for spreadsheet apps (OWASP: = + - @ and TAB / CR, which some apps strip first)
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0 && !s.matches("^-?\\d+(\\.\\d+)?$")) {
            s = "'" + s;
        }
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    static byte[] xlsx(List<Sheet> sheets) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); ZipOutputStream zip = new ZipOutputStream(bytes)) {
            put(zip, "[Content_Types].xml", contentTypes(sheets.size()));
            put(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                    </Relationships>""");
            StringBuilder wb = new StringBuilder("""
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""");
            StringBuilder rels = new StringBuilder("""
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""");
            for (int i = 0; i < sheets.size(); i++) {
                String name = sheets.get(i).name().replaceAll("[\\\\/?*\\[\\]:]", " ");
                name = name.length() > 31 ? name.substring(0, 31) : name;
                wb.append("<sheet name=\"").append(esc(name)).append("\" sheetId=\"").append(i + 1)
                        .append("\" r:id=\"rId").append(i + 1).append("\"/>");
                rels.append("<Relationship Id=\"rId").append(i + 1)
                        .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                        .append(i + 1).append(".xml\"/>");
                put(zip, "xl/worksheets/sheet" + (i + 1) + ".xml", sheet(sheets.get(i).rows()));
            }
            wb.append("</sheets></workbook>");
            rels.append("</Relationships>");
            put(zip, "xl/workbook.xml", wb.toString());
            put(zip, "xl/_rels/workbook.xml.rels", rels.toString());
            zip.finish();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String contentTypes(int n) {
        StringBuilder b = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                <Default Extension="xml" ContentType="application/xml"/>
                <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""");
        for (int i = 1; i <= n; i++) {
            b.append("<Override PartName=\"/xl/worksheets/sheet").append(i)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        return b.append("</Types>").toString();
    }

    private static String sheet(List<Map<String, Object>> rows) {
        List<String> cols = columns(rows);
        StringBuilder b = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""");
        int r = 1;
        b.append("<row r=\"1\">");
        for (String c : cols) {
            b.append(str(c));
        }
        b.append("</row>");
        for (Map<String, Object> row : rows) {
            r++;
            b.append("<row r=\"").append(r).append("\">");
            for (String c : cols) {
                Object v = row.get(c);
                if (v == null) {
                    b.append("<c/>");
                } else if (v instanceof Number n) {
                    b.append("<c t=\"n\"><v>").append(n instanceof java.math.BigDecimal bd ? bd.toPlainString() : n.toString())
                            .append("</v></c>");
                } else {
                    b.append(str(String.valueOf(v)));
                }
            }
            b.append("</row>");
        }
        return b.append("</sheetData></worksheet>").toString();
    }

    private static String str(String s) {
        return "<c t=\"inlineStr\"><is><t xml:space=\"preserve\">" + esc(s) + "</t></is></c>";
    }

    private static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                default -> {
                    if (ch >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') {
                        b.append(ch);
                    }
                }
            }
        }
        return b.toString();
    }

    private static void put(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
