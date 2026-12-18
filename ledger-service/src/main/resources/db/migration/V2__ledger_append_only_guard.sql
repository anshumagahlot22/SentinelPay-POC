-- ============================================================================
-- Second line of defence for the append-only rule. The application already
-- has no code path that updates or deletes a ledger row; this trigger makes the
-- database refuse it too (for example a manual UPDATE in psql).
-- ============================================================================
CREATE OR REPLACE FUNCTION reject_ledger_entry_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries is append-only: % is not allowed', TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_entries_append_only
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_entry_change();
