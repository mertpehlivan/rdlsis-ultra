-- Report centre: background jobs are QUEUED until a worker picks them up (then RUNNING → DONE / FAILED).
ALTER TABLE report_job DROP CONSTRAINT IF EXISTS report_job_status_check;
ALTER TABLE report_job ADD CONSTRAINT report_job_status_check CHECK (status IN ('QUEUED', 'RUNNING', 'DONE', 'FAILED'));
