package net.rdlultra.platform;

/** Public API used once by the setup module to create the institution record. */
public interface InstitutionSetup {

    InstitutionInfo.Institution initialize(SettingsData data);
}
