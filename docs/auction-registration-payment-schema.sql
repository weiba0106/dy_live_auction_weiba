-- Additive schema for a fresh installation after docs/init.sql.
ALTER TABLE auction_items ADD COLUMN deposit_rate DECIMAL(5,4) NOT NULL DEFAULT 0.1000,
    ADD COLUMN redis_version BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_auction_items_deposit_rate CHECK (deposit_rate = 0.1000);
ALTER TABLE bids ADD COLUMN request_id VARCHAR(64) NOT NULL,
    ADD COLUMN redis_version BIGINT NOT NULL DEFAULT 0,
    ADD UNIQUE KEY uk_bids_item_request_id (item_id, request_id),
    ADD INDEX idx_bids_item_redis_version (item_id, redis_version);
ALTER TABLE orders ADD COLUMN deposit_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
    ADD COLUMN payable_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
    ADD COLUMN pay_deadline DATETIME(3) NULL,
    ADD COLUMN protect_until DATETIME(3) NULL,
    ADD COLUMN closed_at DATETIME(3) NULL,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

CREATE TABLE IF NOT EXISTS auction_registrations (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, registration_no VARCHAR(64) NOT NULL,
    item_id BIGINT UNSIGNED NOT NULL, user_id BIGINT UNSIGNED NOT NULL,
    deposit_rate DECIMAL(5,4) NOT NULL, deposit_amount DECIMAL(12,2) NOT NULL,
    status TINYINT NOT NULL, registered_at DATETIME(3) NOT NULL, released_at DATETIME(3) NULL,
    offset_at DATETIME(3) NULL, forfeited_at DATETIME(3) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_auction_registrations_no (registration_no),
    UNIQUE KEY uk_auction_registrations_item_user (item_id, user_id),
    INDEX idx_auction_registrations_user_status (user_id, status),
    INDEX idx_auction_registrations_item_status (item_id, status),
    CONSTRAINT chk_auction_registrations_deposit_rate CHECK (deposit_rate = 0.1000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fund_flows (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, flow_no VARCHAR(64) NOT NULL,
    biz_no VARCHAR(64) NOT NULL, registration_id BIGINT UNSIGNED NULL, order_id BIGINT UNSIGNED NULL,
    item_id BIGINT UNSIGNED NULL, user_id BIGINT UNSIGNED NOT NULL, amount DECIMAL(12,2) NOT NULL,
    type TINYINT NOT NULL, status TINYINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_fund_flows_no (flow_no), UNIQUE KEY uk_fund_flows_biz_type (biz_no, type),
    INDEX idx_fund_flows_user_time (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS payment_records (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, pay_no VARCHAR(64) NOT NULL,
    order_id BIGINT UNSIGNED NOT NULL, user_id BIGINT UNSIGNED NOT NULL, amount DECIMAL(12,2) NOT NULL,
    channel VARCHAR(32) NOT NULL, channel_trade_no VARCHAR(128) NULL, status TINYINT NOT NULL,
    simulated_result VARCHAR(16) NOT NULL DEFAULT 'SUCCESS', requested_at DATETIME(3) NOT NULL,
    paid_at DATETIME(3) NULL, closed_at DATETIME(3) NULL, raw_notify TEXT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_payment_records_no (pay_no), UNIQUE KEY uk_payment_records_order_pay (order_id, pay_no),
    INDEX idx_payment_records_order_status (order_id, status),
    INDEX idx_payment_records_channel_trade (channel, channel_trade_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
