-- O8 fleet heartbeat (kurulum-yonetimi.md §9, §11 O8, K28; agent-protocol.md §5.11, §9.12).
-- The institution's heartbeat decision is now part of the versioned infrastructure settings (ops_setting, section
-- "fleet": {"heartbeat": bool}) and reaches the agent through config.apply like every other setting. Installations
-- whose active settings were written before O8 carry no decision; the API carries the earlier panel setting
-- (ops_policy.heartbeat_enabled, default on) into a new settings version by itself: source 'system'.
ALTER TABLE ops_setting DROP CONSTRAINT IF EXISTS ops_setting_source_check;
ALTER TABLE ops_setting ADD CONSTRAINT ops_setting_source_check
    CHECK (source IN ('install', 'panel', 'setup', 'revert', 'import', 'adopted', 'system'));

-- ops_policy.heartbeat_enabled stays as a mirror of the decision (written together with every settings version that
-- changes it) so that an API rolled back to an earlier release still reads the institution's choice.
COMMENT ON COLUMN ops_policy.heartbeat_enabled IS
    'Mirror of the K28 heartbeat decision; the source of truth is ops_setting.settings->fleet->heartbeat (O8)';
