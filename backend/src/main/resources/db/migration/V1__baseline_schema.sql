CREATE TABLE IF NOT EXISTS app_store (
  store_key VARCHAR(191) PRIMARY KEY,
  store_value LONGTEXT NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL
);

CREATE TABLE IF NOT EXISTS asset_record (
  asset_id VARCHAR(191) PRIMARY KEY,
  status VARCHAR(32) NOT NULL,
  document LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL
);

CREATE TABLE IF NOT EXISTS asset_audit_log (
  audit_id VARCHAR(36) PRIMARY KEY,
  asset_id VARCHAR(191) NOT NULL,
  action VARCHAR(64) NOT NULL,
  before_status VARCHAR(32),
  after_status VARCHAR(32),
  changed_at TIMESTAMP(3) NOT NULL
);

CREATE TABLE IF NOT EXISTS asset_write_guard (
  guard_id INT PRIMARY KEY,
  version BIGINT NOT NULL
);
INSERT INTO asset_write_guard (guard_id, version)
SELECT 1, 0 WHERE NOT EXISTS (SELECT 1 FROM asset_write_guard WHERE guard_id = 1);

CREATE TABLE IF NOT EXISTS asset_operation_record (
  operation_id VARCHAR(191) PRIMARY KEY,
  asset_id VARCHAR(191) NOT NULL,
  operation_type VARCHAR(32) NOT NULL,
  operation_status VARCHAR(32) NOT NULL,
  party_subject VARCHAR(191) NOT NULL,
  previous_party_subject VARCHAR(191) NOT NULL,
  document LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  INDEX idx_asset_operation_asset (asset_id),
  INDEX idx_asset_operation_type (operation_type),
  INDEX idx_asset_operation_party (party_subject),
  INDEX idx_asset_operation_previous_party (previous_party_subject)
);

CREATE TABLE IF NOT EXISTS asset_stocktake_record (
  record_id VARCHAR(191) PRIMARY KEY,
  document LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  INDEX idx_asset_stocktake_record_updated (updated_at)
);
CREATE TABLE IF NOT EXISTS consumable_record (
  record_id VARCHAR(191) PRIMARY KEY,
  document LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  INDEX idx_consumable_record_updated (updated_at)
);
CREATE TABLE IF NOT EXISTS asset_repair_record (
  record_id VARCHAR(191) PRIMARY KEY,
  document LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  INDEX idx_asset_repair_record_updated (updated_at)
);
CREATE TABLE IF NOT EXISTS asset_contract_record (
  record_id VARCHAR(191) PRIMARY KEY,
  document LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  INDEX idx_asset_contract_record_updated (updated_at)
);
CREATE TABLE IF NOT EXISTS asset_disposal_record (
  record_id VARCHAR(191) PRIMARY KEY,
  document LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  INDEX idx_asset_disposal_record_updated (updated_at)
);

CREATE TABLE IF NOT EXISTS approval_request_record (
  request_id VARCHAR(191) PRIMARY KEY,
  request_type VARCHAR(64) NOT NULL,
  request_status VARCHAR(32) NOT NULL,
  applicant_subject VARCHAR(191) NOT NULL,
  applicant_directory_subject VARCHAR(191) NOT NULL,
  approval_no VARCHAR(191) NOT NULL,
  biz_no VARCHAR(191) NOT NULL,
  document LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  INDEX idx_approval_request_status (request_status),
  INDEX idx_approval_request_applicant (applicant_subject),
  INDEX idx_approval_request_approval_no (approval_no),
  INDEX idx_approval_request_biz_no (biz_no)
);

CREATE TABLE IF NOT EXISTS approval_callback_event (
  event_id VARCHAR(191) PRIMARY KEY,
  approval_no VARCHAR(191) NOT NULL,
  biz_no VARCHAR(191) NOT NULL,
  event_type VARCHAR(64) NOT NULL,
  payload LONGTEXT NOT NULL,
  processing_status VARCHAR(16) NOT NULL,
  attempts INT NOT NULL,
  next_attempt_at TIMESTAMP(3) NOT NULL,
  received_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  processed_at TIMESTAMP(3),
  last_error VARCHAR(1000) NOT NULL,
  INDEX idx_approval_callback_pending (processing_status, next_attempt_at),
  INDEX idx_approval_callback_approval (approval_no)
);

CREATE TABLE IF NOT EXISTS legacy_asset_sync_state (
  sync_code VARCHAR(64) PRIMARY KEY,
  cursor_time TIMESTAMP(3) NULL,
  updated_at TIMESTAMP(3) NOT NULL
);
CREATE TABLE IF NOT EXISTS legacy_asset_sync_run (
  run_id VARCHAR(36) PRIMARY KEY,
  sync_code VARCHAR(64) NOT NULL,
  window_start TIMESTAMP(3) NOT NULL,
  window_end TIMESTAMP(3) NOT NULL,
  status VARCHAR(16) NOT NULL,
  fetched_count INT NOT NULL,
  applied_count INT NOT NULL,
  failed_count INT NOT NULL,
  error_message VARCHAR(2048),
  started_at TIMESTAMP(3) NOT NULL,
  completed_at TIMESTAMP(3) NULL,
  INDEX idx_legacy_sync_run_started (sync_code, started_at)
);
CREATE TABLE IF NOT EXISTS legacy_asset_sync_event (
  event_key VARCHAR(191) PRIMARY KEY,
  source_asset_id VARCHAR(64) NOT NULL,
  change_type INT NOT NULL,
  payload_hash VARCHAR(64) NOT NULL,
  run_id VARCHAR(36) NOT NULL,
  processed_at TIMESTAMP(3) NOT NULL
);
CREATE TABLE IF NOT EXISTS legacy_asset_sync_run_item (
  run_item_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  run_id VARCHAR(36) NOT NULL,
  source_asset_id VARCHAR(64),
  asset_code VARCHAR(128),
  asset_name VARCHAR(512),
  owner_name VARCHAR(256),
  department_name VARCHAR(256),
  asset_category VARCHAR(256),
  brand VARCHAR(256),
  model VARCHAR(512),
  serial_no VARCHAR(512),
  company_name VARCHAR(256),
  owner_company_name VARCHAR(256),
  location_name VARCHAR(256),
  asset_status VARCHAR(512),
  operation VARCHAR(32) NOT NULL,
  result VARCHAR(16) NOT NULL,
  error_message VARCHAR(2048),
  source_payload LONGTEXT,
  historical_inferred BOOLEAN NOT NULL DEFAULT FALSE,
  recorded_at TIMESTAMP(3) NOT NULL,
  INDEX idx_legacy_sync_run_item_run (run_id, run_item_id)
);
CREATE TABLE IF NOT EXISTS legacy_asset_sync_dead_letter (
  dead_letter_id VARCHAR(36) PRIMARY KEY,
  event_key VARCHAR(191) NOT NULL,
  source_asset_id VARCHAR(64) NOT NULL,
  error_message VARCHAR(2048) NOT NULL,
  retry_count INT NOT NULL,
  status VARCHAR(16) NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL,
  INDEX idx_legacy_sync_dlq_status (status, updated_at)
);
CREATE TABLE IF NOT EXISTS legacy_asset_sync_lock (
  lock_id VARCHAR(64) PRIMARY KEY,
  owner_id VARCHAR(64) NOT NULL,
  locked_until TIMESTAMP(3) NOT NULL
);

CREATE TABLE IF NOT EXISTS system_form_definition (
  form_id VARCHAR(36) PRIMARY KEY,
  form_code VARCHAR(64) NOT NULL UNIQUE,
  form_name VARCHAR(100) NOT NULL,
  description VARCHAR(1000) NOT NULL,
  enabled BOOLEAN NOT NULL,
  schema_json LONGTEXT NOT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL
);
CREATE TABLE IF NOT EXISTS system_integration (
  integration_id VARCHAR(36) PRIMARY KEY,
  integration_code VARCHAR(64) NOT NULL UNIQUE,
  integration_name VARCHAR(100) NOT NULL,
  provider VARCHAR(40) NOT NULL,
  base_url VARCHAR(2048) NOT NULL,
  enabled BOOLEAN NOT NULL,
  config_json LONGTEXT NOT NULL,
  secret_ciphertext LONGTEXT NULL,
  version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL
);
