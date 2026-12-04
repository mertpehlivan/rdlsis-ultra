package net.rdlultra.people;

import java.util.Map;
import java.util.UUID;

/** Public API used by ingestion (MAW): identifiers to send and the MAW researcher link. */
public interface PeopleIntegration {

    /** scheme → value for the person's verified/admin identifiers (orcid, scopus, wos_researcher_id, google_scholar …). */
    Map<String, String> identifiers(UUID personId);

    void linkMawResearcher(UUID personId, long mawResearcherId);
}
