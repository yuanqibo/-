ALTER TABLE approval_request_record
  ADD COLUMN approval_provider VARCHAR(16) NOT NULL DEFAULT 'ECP';

ALTER TABLE approval_request_record
  ADD COLUMN execution_status VARCHAR(32) NOT NULL DEFAULT '';

CREATE INDEX idx_approval_request_provider
  ON approval_request_record (approval_provider, request_status);
