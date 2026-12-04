package net.rdlultra.ingestion.internal;

import net.rdlultra.shared.json.Json;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Contract tests of the MAW item mapping rules (spec/maw-metrik-semantigi.md). */
class MawPublicationMapperTest {

    static final String ITEM = """
            {"publication_id":12,"title":"Kentsel ısı adaları","year":2024,"pub_date":"2024-03-15T00:00:00",
             "early_access_year":null,"type":"review","doi":"10.1016/J.UCLIM.2024.101","pmid":null,
             "venue":{"name":"Urban Climate","issns":["2212-0955"],"issn_l":"2212-0955"},
             "volume":"53","issue":"2","pages":"101-118","language":"English, Turkish","abstract":"Özet",
             "keywords":["heat island","Heat Island","urban climate"],"oa_status":"gold, green_submitted, green_submitted",
             "is_retracted":false,"fwci":1.83,"citation_percentile":0.91,
             "authors":[{"name":"Kara, A.","position":1,"orcid":"https://orcid.org/0000-0002-1825-0097","is_corresponding":true,"is_owner":false},
                        {"name":"Demir, C.","position":2,"is_owner":false}],
             "owner_position":1,"author_count":2,
             "sources":[
               {"source":"WOS","external_id":"WOS:000443665000054","citations":12,"citations_alt":15,"citation_indexes":["SCI-EXPANDED","CPCI-S"]},
               {"source":"WOS","external_id":"MEDLINE:123","citations":0,"citation_indexes":[]},
               {"source":"SCOPUS","external_id":"2-s2.0-85000000000","citations":14},
               {"source":"SCOPUS","external_id":"2-s2.0-85000000001","citations":17},
               {"source":"OPENALEX","external_id":"https://openalex.org/W123","citations":20}],
             "active_sources":["WOS","SCOPUS","OPENALEX"],
             "citations_by_year":{"WOS":{"2024":4,"2025":8,"2099":3},"SCHOLAR":{"2024":9}},
             "quartiles":{"SJR":{"best_quartile":"Q1","metric_year":2023,"pub_year":2024,"is_proxy_year":true,"value":1.9},"JCR":{}},
             "sdgs":[{"no":11,"name":"Cities"},{"no":13},{"no":99}],"active":true}
            """;

    @Test
    @SuppressWarnings("unchecked")
    void mapsAContractItem() {
        var m = MawPublicationMapper.map(Json.read(ITEM, Map.class));
        var p = m.publication();
        assertThat(m.exclusion()).isNull();
        assertThat(m.active()).isTrue();
        assertThat(p.publicationType()).isEqualTo("core:review");
        assertThat(p.doi()).isEqualTo("10.1016/j.uclim.2024.101");
        assertThat(p.language()).isEqualTo("en");
        assertThat(p.title()).containsEntry("lang", "en").containsEntry("en", "Kentsel ısı adaları");
        assertThat(p.publicationDate()).isEqualTo("2024-03-15");
        assertThat(p.openAccess()).isEqualTo("core:gold");
        assertThat(p.keywords()).containsExactly("heat island", "urban climate");
        assertThat(p.wosUt()).isEqualTo("WOS:000443665000054");
        assertThat(p.scopusEid()).isEqualTo("2-s2.0-85000000000");
        assertThat(p.openalexId()).isEqualTo("W123");
        assertThat(p.issn()).isEqualTo("2212-0955");
        assertThat(p.indexCodes()).containsExactly("wos:sci_e", "wos:cpci_s", "core:scopus");
        assertThat(p.sdgs()).containsExactly(11, 13);
        // owner flagged from owner_position when no author carries is_owner
        assertThat(m.ownerFlagged()).isTrue();
        assertThat(p.authors().getFirst().owner()).isTrue();
        assertThat(p.authors().getFirst().orcid()).isEqualTo("0000-0002-1825-0097");
        // non-Core WoS record: citations unknown (null), not 0
        assertThat(p.metrics()).anyMatch(x -> "MEDLINE:123".equals(x.externalId()) && x.citations() == null);
        // yearly series only for WOS/OPENALEX, future years dropped
        assertThat(p.metrics().stream().filter(x -> "WOS".equals(x.source())).findFirst().orElseThrow().citationsByYear())
                .containsOnlyKeys(2024, 2025);
        assertThat(p.quartiles()).singleElement().satisfies(q -> {
            assertThat(q.source()).isEqualTo("SJR");
            assertThat(q.proxyYear()).isTrue();
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void exclusionsAndTypes() {
        Map<String, Object> scholarOnly = Json.read("""
                {"publication_id":1,"title":"X","type":"article","active_sources":["SCHOLAR"],"sources":[]}""", Map.class);
        assertThat(MawPublicationMapper.map(scholarOnly).exclusion()).isEqualTo("scholar_only");
        Map<String, Object> orcidNoDoi = Json.read("""
                {"publication_id":2,"title":"X","type":"article","active_sources":["ORCID"],"sources":[]}""", Map.class);
        assertThat(MawPublicationMapper.map(orcidNoDoi).exclusion()).isEqualTo("orcid_only_without_doi");
        Map<String, Object> thesis = Json.read("""
                {"publication_id":3,"title":"T","type":"thesis","author_count":3,"sources":[]}""", Map.class);
        assertThat(MawPublicationMapper.map(thesis).publication().publicationType()).isEqualTo("core:other");
        // patents belong to the IP module: never imported as (other) publications, recorded as excluded by rule
        Map<String, Object> patent = Json.read("""
                {"publication_id":4,"title":"Sensor","type":"patent","doi":"10.5555/pat.4","sources":[]}""", Map.class);
        assertThat(MawPublicationMapper.map(patent).exclusion()).isEqualTo("patent_ip_domain");
        // a type MAW adds later is reported, not guessed into core:other
        Map<String, Object> unknown = Json.read("""
                {"publication_id":5,"title":"Talk","type":"presentation","doi":"10.5555/x.5","sources":[]}""", Map.class);
        assertThat(MawPublicationMapper.map(unknown).exclusion()).isEqualTo("unmapped_maw_type");
        Map<String, Object> other = Json.read("""
                {"publication_id":6,"title":"Misc","type":"other","doi":"10.5555/x.6","sources":[]}""", Map.class);
        assertThat(MawPublicationMapper.map(other).exclusion()).isNull();
        assertThat(MawPublicationMapper.openAccess("open")).isNull();
        assertThat(MawPublicationMapper.language("tr")).isEqualTo("tr");
    }
}
