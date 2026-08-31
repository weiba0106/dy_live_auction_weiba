-- Repeatable MySQL 8+ migration. Each DDL is guarded by information_schema.
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_items' AND COLUMN_NAME='deposit_rate'),'SELECT 1','ALTER TABLE auction_items ADD COLUMN deposit_rate DECIMAL(5,4) NOT NULL DEFAULT 0.1000'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_items' AND COLUMN_NAME='redis_version'),'SELECT 1','ALTER TABLE auction_items ADD COLUMN redis_version BIGINT NOT NULL DEFAULT 0'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids' AND COLUMN_NAME='request_id'),'SELECT 1','ALTER TABLE bids ADD COLUMN request_id VARCHAR(64) NULL'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids' AND COLUMN_NAME='redis_version'),'SELECT 1','ALTER TABLE bids ADD COLUMN redis_version BIGINT NOT NULL DEFAULT 0'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
UPDATE bids SET request_id=CONCAT('legacy-',id) WHERE request_id IS NULL;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids' AND COLUMN_NAME='request_id' AND IS_NULLABLE='YES'),'ALTER TABLE bids MODIFY request_id VARCHAR(64) NOT NULL','SELECT 1'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
-- These fields are new metadata; normalize only the rate before enforcing it.
UPDATE auction_items SET deposit_rate = 0.1000
WHERE deposit_rate IS NULL OR deposit_rate <> 0.1000;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_items' AND CONSTRAINT_NAME='chk_auction_items_deposit_rate'),'SELECT 1','ALTER TABLE auction_items ADD CONSTRAINT chk_auction_items_deposit_rate CHECK (deposit_rate = 0.1000)'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids' AND INDEX_NAME='uk_bids_item_request_id'),'SELECT 1','CREATE UNIQUE INDEX uk_bids_item_request_id ON bids(item_id,request_id)'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids' AND INDEX_NAME='uk_bids_request_id'),'ALTER TABLE bids DROP INDEX uk_bids_request_id','SELECT 1'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids' AND INDEX_NAME='idx_bids_item_redis_version'),'SELECT 1','CREATE INDEX idx_bids_item_redis_version ON bids(item_id,redis_version)'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='deposit_amount'),'SELECT 1','ALTER TABLE orders ADD COLUMN deposit_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='payable_amount'),'SELECT 1','ALTER TABLE orders ADD COLUMN payable_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='pay_deadline'),'SELECT 1','ALTER TABLE orders ADD COLUMN pay_deadline DATETIME(3) NULL'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='protect_until'),'SELECT 1','ALTER TABLE orders ADD COLUMN protect_until DATETIME(3) NULL'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='closed_at'),'SELECT 1','ALTER TABLE orders ADD COLUMN closed_at DATETIME(3) NULL'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='version'),'SELECT 1','ALTER TABLE orders ADD COLUMN version BIGINT NOT NULL DEFAULT 0'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
UPDATE orders SET payable_amount=final_price WHERE payable_amount=0;

SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_registrations'),'SELECT 1','CREATE TABLE auction_registrations (id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,registration_no VARCHAR(64) NOT NULL,item_id BIGINT UNSIGNED NOT NULL,user_id BIGINT UNSIGNED NOT NULL,deposit_rate DECIMAL(5,4) NOT NULL,deposit_amount DECIMAL(12,2) NOT NULL,status TINYINT NOT NULL,registered_at DATETIME(3) NOT NULL,released_at DATETIME(3) NULL,offset_at DATETIME(3) NULL,forfeited_at DATETIME(3) NULL,created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,UNIQUE KEY uk_auction_registrations_no(registration_no),UNIQUE KEY uk_auction_registrations_item_user(item_id,user_id),INDEX idx_auction_registrations_user_status(user_id,status),INDEX idx_auction_registrations_item_status(item_id,status),CONSTRAINT chk_auction_registrations_deposit_rate CHECK (deposit_rate = 0.1000)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
-- Registration service is not yet deployed; normalize only this new rate metadata.
UPDATE auction_registrations SET deposit_rate = 0.1000
WHERE deposit_rate IS NULL OR deposit_rate <> 0.1000;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_registrations' AND CONSTRAINT_NAME='chk_auction_registrations_deposit_rate'),'SELECT 1','ALTER TABLE auction_registrations ADD CONSTRAINT chk_auction_registrations_deposit_rate CHECK (deposit_rate = 0.1000)'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fund_flows'),'SELECT 1','CREATE TABLE fund_flows (id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,flow_no VARCHAR(64) NOT NULL,biz_no VARCHAR(64) NOT NULL,registration_id BIGINT UNSIGNED NULL,order_id BIGINT UNSIGNED NULL,item_id BIGINT UNSIGNED NULL,user_id BIGINT UNSIGNED NOT NULL,amount DECIMAL(12,2) NOT NULL,type TINYINT NOT NULL,status TINYINT NOT NULL,created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,UNIQUE KEY uk_fund_flows_no(flow_no),UNIQUE KEY uk_fund_flows_biz_type(biz_no,type),INDEX idx_fund_flows_user_time(user_id,created_at)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='payment_records'),'SELECT 1','CREATE TABLE payment_records (id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,pay_no VARCHAR(64) NOT NULL,order_id BIGINT UNSIGNED NOT NULL,user_id BIGINT UNSIGNED NOT NULL,amount DECIMAL(12,2) NOT NULL,channel VARCHAR(32) NOT NULL,channel_trade_no VARCHAR(128) NULL,status TINYINT NOT NULL,simulated_result VARCHAR(16) NOT NULL DEFAULT ''SUCCESS'',requested_at DATETIME(3) NOT NULL,paid_at DATETIME(3) NULL,closed_at DATETIME(3) NULL,raw_notify TEXT NULL,created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,UNIQUE KEY uk_payment_records_no(pay_no),UNIQUE KEY uk_payment_records_order_pay(order_id,pay_no),INDEX idx_payment_records_order_status(order_id,status),INDEX idx_payment_records_channel_trade(channel,channel_trade_no)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
