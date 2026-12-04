-- Plan phase of an operation the host agent does not implement yet (SUBMIT_FAILED / not_implemented): taken from
-- the agent's problem ("phase") or, when the agent sent none, from the API's operation catalogue. The panel shows
-- "available in phase Ox" for such records without asking the agent again.
ALTER TABLE ops_job ADD COLUMN phase varchar(8);
