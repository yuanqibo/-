-- Performance indexes for list and workflow queries.
-- The Flyway version is the idempotency guard: each index is created exactly once.

CREATE INDEX idx_asset_stocktake_record_created
  ON asset_stocktake_record (created_at, record_id);

CREATE INDEX idx_consumable_record_created
  ON consumable_record (created_at, record_id);

CREATE INDEX idx_asset_repair_record_created
  ON asset_repair_record (created_at, record_id);

CREATE INDEX idx_asset_contract_record_created
  ON asset_contract_record (created_at, record_id);

CREATE INDEX idx_asset_disposal_record_created
  ON asset_disposal_record (created_at, record_id);

CREATE INDEX idx_asset_operation_created
  ON asset_operation_record (created_at, operation_id);

CREATE INDEX idx_approval_request_created
  ON approval_request_record (created_at, request_id);

CREATE INDEX idx_approval_request_status_updated
  ON approval_request_record (request_status, updated_at);
