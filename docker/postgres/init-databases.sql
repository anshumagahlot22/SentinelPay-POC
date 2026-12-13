-- ============================================================================
-- SentinelPay: Database Initialization Script
-- Executed on fresh container startup by postgres docker-entrypoint
-- 'sentinelpay_auth' is created automatically via POSTGRES_DB env var.
-- This script creates the databases for payment-service and ledger-service.
-- ============================================================================

CREATE DATABASE sentinelpay_payment;
CREATE DATABASE sentinelpay_ledger;

GRANT ALL PRIVILEGES ON DATABASE sentinelpay_payment TO sentinelpay;
GRANT ALL PRIVILEGES ON DATABASE sentinelpay_ledger TO sentinelpay;
