package net.rdlultra.publicsite.internal;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Anonymous read API behind the SSR portal. Responses are cacheable for a short time so the
 * Next.js ISR layer and any CDN can absorb crawler traffic (rdl-sis audit B7: crawlers hit the DB).
 */
@RestController
@RequestMapping("/api/v1/public")
class PublicController {

    private static final CacheControl SHORT = CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic();

    private final PublicReadService read;
    private final PublicStatsService stats;
    private final PublicRecordsService records;
    private final CmsService cms;
    private final net.rdlultra.shared.security.RateLimiter limiter;
    private final int searchesPerMinute;
    private final net.rdlultra.shared.security.InternalClientAddress clientAddress;

    PublicController(PublicReadService read, PublicStatsService stats, PublicRecordsService records, CmsService cms,
                     net.rdlultra.shared.security.RateLimiter limiter,
                     @org.springframework.beans.factory.annotation.Value("${app.publicsite.searches-per-minute:120}") int searchesPerMinute,
                     net.rdlultra.shared.security.InternalClientAddress clientAddress) {
        this.read = read;
        this.stats = stats;
        this.records = records;
        this.cms = cms;
        this.limiter = limiter;
        this.searchesPerMinute = searchesPerMinute;
        this.clientAddress = clientAddress;
    }

    /**
     * Free-text searches are LIKE scans: a cheap per-client budget keeps them from being used for load (review). The
     * portal calls this API from the Next server, so the visitor's address comes from the trusted internal hint
     * (X-Ultra-Client-IP + X-Ultra-Internal token); without a valid token the remote address counts.
     */
    private void searchBudget(String q, jakarta.servlet.http.HttpServletRequest req) {
        if (q != null && !q.isBlank()) {
            limiter.hit("public-search", clientAddress.resolve(req), searchesPerMinute, Duration.ofMinutes(1));
        }
    }

    private static int size(int size) {
        return Math.min(Math.max(size, 1), 100);
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(SHORT).body(body);
    }

    @GetMapping("/researchers")
    ResponseEntity<PublicReadService.Page<PublicReadService.ResearcherRow>> researchers(
            @RequestParam(required = false) String q, @RequestParam(required = false) String unit,
            @RequestParam(defaultValue = "tr") String locale, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "24") int size, jakarta.servlet.http.HttpServletRequest req) {
        searchBudget(q, req);
        return ok(read.researchers(q, unit, locale, Math.max(page, 0), size(size)));
    }

    @GetMapping("/researchers/{slug}")
    ResponseEntity<Map<String, Object>> researcher(@PathVariable String slug, @RequestParam(defaultValue = "tr") String locale) {
        Map<String, Object> profile = read.researcher(slug, locale);
        profile.put("recordTypes", records.types(slug, locale));
        return ok(profile);
    }

    /** One record type of a public profile's CV (projects, awards, activities, …): public, confirmed records only. */
    @GetMapping("/researchers/{slug}/records")
    ResponseEntity<PublicReadService.Page<PublicRecordsService.RecordRow>> researcherRecords(
            @PathVariable String slug, @RequestParam String type, @RequestParam(defaultValue = "tr") String locale,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(records.records(slug, type, locale, Math.max(page, 0), size(size)));
    }

    /** Statistics tab of a public profile: only the works the public publication list shows for the researcher. */
    @GetMapping("/researchers/{slug}/stats")
    ResponseEntity<PublicStatsService.ResearcherStats> researcherStats(@PathVariable String slug,
                                                                      @RequestParam(defaultValue = "tr") String locale) {
        return ok(stats.researcher(slug, locale));
    }

    @GetMapping("/publications")
    ResponseEntity<PublicReadService.Page<PublicReadService.WorkRow>> publications(
            @RequestParam(required = false) String q, @RequestParam(required = false) Integer yearFrom,
            @RequestParam(required = false) Integer yearTo, @RequestParam(required = false) String type,
            @RequestParam(required = false) String researcher, @RequestParam(required = false) String unit,
            @RequestParam(defaultValue = "tr") String locale, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @RequestParam(defaultValue = "false") boolean detail,
            jakarta.servlet.http.HttpServletRequest req) {
        searchBudget(q, req);
        return ok(read.publications(q, yearFrom, yearTo, type, researcher, unit, locale, Math.max(page, 0), size(size), detail));
    }

    /** Accepts "{publicId}" or "{publicId}-{slug}"; the portal canonicalises the slug part. */
    @GetMapping("/publications/{key}")
    ResponseEntity<Map<String, Object>> publication(@PathVariable String key, @RequestParam(defaultValue = "tr") String locale) {
        int dash = key.indexOf('-');
        return ok(read.publication(dash > 0 ? key.substring(0, dash) : key, locale));
    }

    @GetMapping("/units")
    ResponseEntity<List<Map<String, Object>>> units(@RequestParam(defaultValue = "tr") String locale) {
        return ok(read.units(locale));
    }

    @GetMapping("/units/{slug}")
    ResponseEntity<Map<String, Object>> unit(@PathVariable String slug, @RequestParam(defaultValue = "tr") String locale) {
        return ok(read.unit(slug, locale));
    }

    /** Quick search across entity kinds for the portal's global search box. */
    @GetMapping("/search")
    ResponseEntity<Map<String, Object>> search(@RequestParam String q, @RequestParam(defaultValue = "tr") String locale,
                                               jakarta.servlet.http.HttpServletRequest req) {
        searchBudget(q, req);
        Map<String, Object> m = new LinkedHashMap<>();
        if (q.strip().length() < 2) {
            m.put("researchers", List.of());
            m.put("publications", List.of());
            return ok(m);
        }
        m.put("researchers", read.researchers(q, null, locale, 0, 5));
        m.put("publications", read.publications(q, null, null, null, null, null, locale, 0, 8));
        return ok(m);
    }

    @GetMapping("/sitemap")
    ResponseEntity<Map<String, Long>> sitemapIndex() {
        return ok(read.sitemapCounts());
    }

    @GetMapping("/sitemap/{kind}")
    ResponseEntity<List<PublicReadService.SitemapEntry>> sitemap(@PathVariable String kind,
                                                                  @RequestParam(defaultValue = "0") int page) {
        return ok(read.sitemap(kind, Math.max(page, 0), 10_000));
    }

    /** 301 lookup for changed or legacy (rdl-sis) URLs; 204 when there is none. */
    @GetMapping("/redirect")
    ResponseEntity<Map<String, String>> redirect(@RequestParam String path) {
        String to = read.redirect(path);
        return to == null ? ResponseEntity.noContent().build() : ok(Map.of("to", to));
    }

    @GetMapping("/pages")
    ResponseEntity<List<CmsService.PageView>> pages(@RequestParam(required = false) String kind) {
        return ok(cms.published(kind));
    }

    @GetMapping("/pages/{slug}")
    ResponseEntity<CmsService.PageView> page(@PathVariable String slug) {
        return ok(cms.publishedPage(slug));
    }
}
