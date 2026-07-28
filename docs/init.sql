-- ============================================================
-- dy_live_auction database initialization
-- MySQL 5.7+ / MySQL 8.x / MariaDB 10.3+
--
-- This script is safe for both:
-- 1. a fresh database;
-- 2. an existing old database missing production-bidding columns/indexes.
-- ============================================================

CREATE DATABASE IF NOT EXISTS dy_live_auction
    DEFAULT CHARSET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE dy_live_auction;

-- ============================================================
-- 1. users
-- role: 1=merchant/streamer, 2=buyer
-- balance: available balance
-- frozen_balance: funds frozen for auction deposits
-- ============================================================
CREATE TABLE IF NOT EXISTS users (
    id              BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    username        VARCHAR(50)     NOT NULL UNIQUE,
    password_hash   VARCHAR(255)    NOT NULL,
    nickname        VARCHAR(50)     NOT NULL,
    avatar          VARCHAR(500)    DEFAULT '',
    role            TINYINT         NOT NULL DEFAULT 2 COMMENT '1=merchant, 2=buyer',
    balance         DECIMAL(12,2)   NOT NULL DEFAULT 0.00 COMMENT 'available balance',
    frozen_balance  DECIMAL(12,2)   NOT NULL DEFAULT 0.00 COMMENT 'frozen bid amount',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='users';

-- ============================================================
-- 2. live_rooms
-- status: 1=not live, 2=live, 3=stopped
-- ============================================================
CREATE TABLE IF NOT EXISTS live_rooms (
    id              BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    merchant_id     BIGINT UNSIGNED NOT NULL UNIQUE,
    title           VARCHAR(100)    NOT NULL COMMENT 'room title',
    cover_image     VARCHAR(500)    DEFAULT '' COMMENT 'cover image URL',
    status          TINYINT         NOT NULL DEFAULT 1 COMMENT '1=not live, 2=live, 3=stopped',
    video_url       VARCHAR(500)    DEFAULT '' COMMENT 'video/live URL',
    notice          VARCHAR(500)    DEFAULT '' COMMENT 'room notice',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_live_rooms_merchant FOREIGN KEY (merchant_id) REFERENCES users(id),
    INDEX idx_live_rooms_merchant (merchant_id),
    INDEX idx_live_rooms_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='live rooms';

-- ============================================================
-- 3. auction_items
-- status: 1=pending, 2=active, 3=ended/unsold, 4=sold, 5=cancelled
-- ============================================================
CREATE TABLE IF NOT EXISTS auction_items (
    id                  BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    room_id             BIGINT UNSIGNED NOT NULL,
    merchant_id         BIGINT UNSIGNED NOT NULL,
    name                VARCHAR(200)    NOT NULL COMMENT 'item name',
    description         TEXT            COMMENT 'item description',
    images              JSON            COMMENT 'image URL JSON array',
    start_price         DECIMAL(12,2)   NOT NULL DEFAULT 0.00 COMMENT 'start price',
    deposit_rate        DECIMAL(5,4)    NOT NULL DEFAULT 0.1000 COMMENT 'fixed registration deposit rate',
    increment_amount    DECIMAL(12,2)   NOT NULL COMMENT 'minimum increment',
    max_price           DECIMAL(12,2)   DEFAULT NULL COMMENT 'cap price, NULL means no cap',
    duration_minutes    INT             NOT NULL COMMENT 'auction duration in minutes',
    delay_seconds       INT             NOT NULL DEFAULT 10 COMMENT 'anti-sniping delay seconds',
    current_price       DECIMAL(12,2)   NOT NULL DEFAULT 0.00 COMMENT 'current highest price',
    current_bidder_id   BIGINT UNSIGNED DEFAULT NULL COMMENT 'current highest bidder',
    bid_count           INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT 'accepted bid count',
    redis_version       BIGINT          NOT NULL DEFAULT 0 COMMENT 'last persisted Redis auction version',
    start_time          DATETIME        DEFAULT NULL COMMENT 'start time',
    planned_end_time    DATETIME        DEFAULT NULL COMMENT 'planned end time',
    actual_end_time     DATETIME        DEFAULT NULL COMMENT 'actual end time after delay',
    status              TINYINT         NOT NULL DEFAULT 1 COMMENT '1=pending,2=active,3=ended,4=sold,5=cancelled',
    winner_id           BIGINT UNSIGNED DEFAULT NULL COMMENT 'winner user id',
    cancel_reason       VARCHAR(500)    DEFAULT NULL COMMENT 'cancel reason',
    created_at          DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_auction_items_room FOREIGN KEY (room_id) REFERENCES live_rooms(id),
    CONSTRAINT fk_auction_items_merchant FOREIGN KEY (merchant_id) REFERENCES users(id),
    CONSTRAINT chk_auction_items_deposit_rate CHECK (deposit_rate = 0.1000),
    INDEX idx_auction_items_room (room_id),
    INDEX idx_auction_items_merchant (merchant_id),
    INDEX idx_auction_items_status (status),
    INDEX idx_auction_items_room_status (room_id, status),
    INDEX idx_status_end_time (status, actual_end_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='auction items';

-- ============================================================
-- 4. bids
-- is_valid: 1=current valid highest bid, 0=outbid/history
-- ============================================================
CREATE TABLE IF NOT EXISTS bids (
    id              BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    item_id         BIGINT UNSIGNED NOT NULL,
    user_id         BIGINT UNSIGNED NOT NULL,
    request_id      VARCHAR(64)     NOT NULL COMMENT 'idempotency key scoped to one auction item',
    bid_amount      DECIMAL(12,2)   NOT NULL COMMENT 'bid amount',
    redis_version   BIGINT          NOT NULL DEFAULT 0 COMMENT 'accepted Redis auction version',
    bid_time        DATETIME(3)     NOT NULL COMMENT 'bid time with millisecond precision',
    is_valid        TINYINT         NOT NULL DEFAULT 1 COMMENT '1=valid, 0=outbid',
    client_ip       VARCHAR(45)     DEFAULT NULL,
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_bids_item FOREIGN KEY (item_id) REFERENCES auction_items(id),
    CONSTRAINT fk_bids_user FOREIGN KEY (user_id) REFERENCES users(id),
    UNIQUE KEY uk_bids_item_request_id (item_id, request_id),
    INDEX idx_bids_item (item_id),
    INDEX idx_bids_item_user (item_id, user_id),
    INDEX idx_bids_item_time (item_id, bid_time DESC),
    INDEX idx_bids_item_redis_version (item_id, redis_version),
    INDEX idx_bids_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='bids';

-- ============================================================
-- 5. orders
-- status: 1=wait pay, 2=paid, 3=closed, 4=paying,
--         5=pay confirming, 6=close pending, 7=refunding, 8=refunded
-- uk_item prevents duplicate orders for one auction item.
-- ============================================================
CREATE TABLE IF NOT EXISTS orders (
    id              BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    item_id         BIGINT UNSIGNED NOT NULL,
    buyer_id        BIGINT UNSIGNED NOT NULL COMMENT 'buyer user id',
    seller_id       BIGINT UNSIGNED NOT NULL COMMENT 'seller user id',
    final_price     DECIMAL(12,2)   NOT NULL COMMENT 'final price',
    deposit_amount  DECIMAL(12,2)   NOT NULL DEFAULT 0.00 COMMENT 'winner deposit offset or forfeiture amount',
    payable_amount  DECIMAL(12,2)   NOT NULL DEFAULT 0.00 COMMENT 'remaining amount payable after deposit offset',
    status          TINYINT         NOT NULL DEFAULT 1 COMMENT '1=wait pay,2=paid,3=closed,4=paying,5=confirming,6=close pending,7=refunding,8=refunded',
    pay_deadline    DATETIME(3)     DEFAULT NULL COMMENT 'payment deadline',
    protect_until   DATETIME(3)     DEFAULT NULL COMMENT 'payment confirmation protection deadline',
    paid_at         DATETIME(3)     DEFAULT NULL COMMENT 'paid time',
    closed_at       DATETIME(3)     DEFAULT NULL COMMENT 'closed time',
    version         BIGINT          NOT NULL DEFAULT 0 COMMENT 'optimistic-lock version',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_orders_item FOREIGN KEY (item_id) REFERENCES auction_items(id),
    CONSTRAINT fk_orders_buyer FOREIGN KEY (buyer_id) REFERENCES users(id),
    CONSTRAINT fk_orders_seller FOREIGN KEY (seller_id) REFERENCES users(id),
    UNIQUE KEY uk_item (item_id),
    INDEX idx_orders_buyer (buyer_id),
    INDEX idx_orders_seller (seller_id),
    INDEX idx_orders_item (item_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='orders';

-- ============================================================
-- 6. auction_registrations
-- status: 1=frozen, 2=released, 3=offset, 4=forfeited,
--         5=refunding, 6=refunded
-- ============================================================
CREATE TABLE IF NOT EXISTS auction_registrations (
    id               BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    registration_no  VARCHAR(64)     NOT NULL,
    item_id           BIGINT UNSIGNED NOT NULL,
    user_id           BIGINT UNSIGNED NOT NULL,
    deposit_rate      DECIMAL(5,4)    NOT NULL DEFAULT 0.1000,
    deposit_amount    DECIMAL(12,2)   NOT NULL,
    status            TINYINT         NOT NULL COMMENT '1=frozen,2=released,3=offset,4=forfeited,5=refunding,6=refunded',
    registered_at     DATETIME(3)     NOT NULL,
    released_at       DATETIME(3)     DEFAULT NULL,
    offset_at         DATETIME(3)     DEFAULT NULL,
    forfeited_at      DATETIME(3)     DEFAULT NULL,
    created_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_auction_registrations_no (registration_no),
    UNIQUE KEY uk_auction_registrations_item_user (item_id, user_id),
    INDEX idx_auction_registrations_user_status (user_id, status),
    INDEX idx_auction_registrations_item_status (item_id, status),
    CONSTRAINT chk_auction_registrations_deposit_rate CHECK (deposit_rate = 0.1000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='auction registrations and deposits';

-- ============================================================
-- 7. fund_flows
-- type: 1=deposit freeze, 2=deposit release, 3=deposit offset,
--       4=deposit forfeit, 5=refund, 6=payment
-- ============================================================
CREATE TABLE IF NOT EXISTS fund_flows (
    id               BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    flow_no          VARCHAR(64)     NOT NULL,
    biz_no           VARCHAR(64)     NOT NULL,
    registration_id  BIGINT UNSIGNED DEFAULT NULL,
    order_id         BIGINT UNSIGNED DEFAULT NULL,
    item_id          BIGINT UNSIGNED DEFAULT NULL,
    user_id          BIGINT UNSIGNED NOT NULL,
    amount           DECIMAL(12,2)   NOT NULL,
    type             TINYINT         NOT NULL COMMENT '1=freeze,2=release,3=offset,4=forfeit,5=refund,6=payment',
    status           TINYINT         NOT NULL,
    created_at       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_fund_flows_no (flow_no),
    UNIQUE KEY uk_fund_flows_biz_type (biz_no, type),
    INDEX idx_fund_flows_user_time (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='immutable fund ledger';

-- ============================================================
-- 8. payment_records
-- status: 1=init, 2=processing, 3=success, 4=failed,
--         5=closed, 6=late success, 7=refunding, 8=refunded
-- ============================================================
CREATE TABLE IF NOT EXISTS payment_records (
    id                BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    pay_no            VARCHAR(64)     NOT NULL,
    order_id          BIGINT UNSIGNED NOT NULL,
    user_id           BIGINT UNSIGNED NOT NULL,
    amount            DECIMAL(12,2)   NOT NULL,
    channel           VARCHAR(32)     NOT NULL,
    channel_trade_no  VARCHAR(128)    DEFAULT NULL,
    status            TINYINT         NOT NULL COMMENT '1=init,2=processing,3=success,4=failed,5=closed,6=late success,7=refunding,8=refunded',
    simulated_result  VARCHAR(16)     NOT NULL DEFAULT 'SUCCESS',
    requested_at      DATETIME(3)     NOT NULL,
    paid_at           DATETIME(3)     DEFAULT NULL,
    closed_at         DATETIME(3)     DEFAULT NULL,
    raw_notify        TEXT            DEFAULT NULL,
    created_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_payment_records_no (pay_no),
    UNIQUE KEY uk_payment_records_order_pay (order_id, pay_no),
    INDEX idx_payment_records_order_status (order_id, status),
    INDEX idx_payment_records_channel_trade (channel, channel_trade_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='payment attempts';

-- ============================================================
-- 9. notifications
-- type: 1=outbid, 2=delay, 3=auction ended, 4=won, 5=item reminder
-- ============================================================
CREATE TABLE IF NOT EXISTS notifications (
    id              BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    user_id         BIGINT UNSIGNED NOT NULL,
    item_id         BIGINT UNSIGNED NOT NULL,
    type            TINYINT         NOT NULL COMMENT '1=outbid,2=delay,3=end,4=won,5=reminder',
    content         VARCHAR(500)    NOT NULL COMMENT 'notification content',
    is_read         TINYINT         NOT NULL DEFAULT 0,
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_notifications_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_notifications_item FOREIGN KEY (item_id) REFERENCES auction_items(id),
    INDEX idx_notifications_user_read (user_id, is_read, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='notifications';

-- ============================================================
-- 10. Backward-compatible migration for existing old databases.
-- No DELIMITER/procedure is used, so this can run in DataGrip/Navicat/etc.
-- ============================================================

SET @ddl = (
    SELECT IF(
        EXISTS (
            SELECT 1
            FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE()
              AND TABLE_NAME = 'users'
              AND COLUMN_NAME = 'frozen_balance'
        ),
        'SELECT ''users.frozen_balance already exists''',
        'ALTER TABLE users ADD COLUMN frozen_balance DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT ''frozen bid amount'' AFTER balance'
    )
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
    SELECT IF(
        EXISTS (
            SELECT 1
            FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE()
              AND TABLE_NAME = 'auction_items'
              AND INDEX_NAME = 'idx_status_end_time'
        ),
        'SELECT ''auction_items.idx_status_end_time already exists''',
        'ALTER TABLE auction_items ADD INDEX idx_status_end_time (status, actual_end_time)'
    )
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
    SELECT IF(
        EXISTS (
            SELECT 1
            FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE()
              AND TABLE_NAME = 'orders'
              AND INDEX_NAME = 'uk_item'
        ),
        'SELECT ''orders.uk_item already exists''',
        'ALTER TABLE orders ADD UNIQUE KEY uk_item (item_id)'
    )
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ============================================================
-- 11. Registration, Redis persistence, and protected payment
--     migration for an existing pre-registration database.
-- Each DDL is guarded and can be safely re-run.
-- ============================================================

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_items' AND COLUMN_NAME='deposit_rate'),
    'SELECT 1',
    'ALTER TABLE auction_items ADD COLUMN deposit_rate DECIMAL(5,4) NOT NULL DEFAULT 0.1000'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_items' AND COLUMN_NAME='redis_version'),
    'SELECT 1',
    'ALTER TABLE auction_items ADD COLUMN redis_version BIGINT NOT NULL DEFAULT 0'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

UPDATE auction_items
SET deposit_rate = 0.1000
WHERE deposit_rate IS NULL OR deposit_rate <> 0.1000;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_items'
             AND CONSTRAINT_NAME='chk_auction_items_deposit_rate'),
    'SELECT 1',
    'ALTER TABLE auction_items ADD CONSTRAINT chk_auction_items_deposit_rate CHECK (deposit_rate = 0.1000)'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids' AND COLUMN_NAME='request_id'),
    'SELECT 1',
    'ALTER TABLE bids ADD COLUMN request_id VARCHAR(64) NULL'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids' AND COLUMN_NAME='redis_version'),
    'SELECT 1',
    'ALTER TABLE bids ADD COLUMN redis_version BIGINT NOT NULL DEFAULT 0'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

UPDATE bids
SET request_id = CONCAT('legacy-', id)
WHERE request_id IS NULL;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids'
             AND COLUMN_NAME='request_id' AND IS_NULLABLE='YES'),
    'ALTER TABLE bids MODIFY request_id VARCHAR(64) NOT NULL',
    'SELECT 1'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- Create the new composite unique key before removing the old global key.
-- MySQL DDL auto-commits, so this order never leaves an unprotected window.
SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.STATISTICS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids'
             AND INDEX_NAME='uk_bids_item_request_id'),
    'SELECT 1',
    'CREATE UNIQUE INDEX uk_bids_item_request_id ON bids(item_id, request_id)'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.STATISTICS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids'
             AND INDEX_NAME='uk_bids_request_id'),
    'ALTER TABLE bids DROP INDEX uk_bids_request_id',
    'SELECT 1'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.STATISTICS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='bids'
             AND INDEX_NAME='idx_bids_item_redis_version'),
    'SELECT 1',
    'CREATE INDEX idx_bids_item_redis_version ON bids(item_id, redis_version)'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='deposit_amount'),
    'SELECT 1',
    'ALTER TABLE orders ADD COLUMN deposit_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='payable_amount'),
    'SELECT 1',
    'ALTER TABLE orders ADD COLUMN payable_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='pay_deadline'),
    'SELECT 1',
    'ALTER TABLE orders ADD COLUMN pay_deadline DATETIME(3) NULL'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='protect_until'),
    'SELECT 1',
    'ALTER TABLE orders ADD COLUMN protect_until DATETIME(3) NULL'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='closed_at'),
    'SELECT 1',
    'ALTER TABLE orders ADD COLUMN closed_at DATETIME(3) NULL'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='version'),
    'SELECT 1',
    'ALTER TABLE orders ADD COLUMN version BIGINT NOT NULL DEFAULT 0'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

UPDATE orders
SET payable_amount = final_price
WHERE payable_amount = 0;

CREATE TABLE IF NOT EXISTS auction_registrations (
    id               BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    registration_no  VARCHAR(64)     NOT NULL,
    item_id           BIGINT UNSIGNED NOT NULL,
    user_id           BIGINT UNSIGNED NOT NULL,
    deposit_rate      DECIMAL(5,4)    NOT NULL DEFAULT 0.1000,
    deposit_amount    DECIMAL(12,2)   NOT NULL,
    status            TINYINT         NOT NULL,
    registered_at     DATETIME(3)     NOT NULL,
    released_at       DATETIME(3)     DEFAULT NULL,
    offset_at         DATETIME(3)     DEFAULT NULL,
    forfeited_at      DATETIME(3)     DEFAULT NULL,
    created_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_auction_registrations_no (registration_no),
    UNIQUE KEY uk_auction_registrations_item_user (item_id, user_id),
    INDEX idx_auction_registrations_user_status (user_id, status),
    INDEX idx_auction_registrations_item_status (item_id, status),
    CONSTRAINT chk_auction_registrations_deposit_rate CHECK (deposit_rate = 0.1000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='auction registrations and deposits';

UPDATE auction_registrations
SET deposit_rate = 0.1000
WHERE deposit_rate IS NULL OR deposit_rate <> 0.1000;

SET @ddl = (SELECT IF(
    EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
           WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='auction_registrations'
             AND CONSTRAINT_NAME='chk_auction_registrations_deposit_rate'),
    'SELECT 1',
    'ALTER TABLE auction_registrations ADD CONSTRAINT chk_auction_registrations_deposit_rate CHECK (deposit_rate = 0.1000)'
));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS fund_flows (
    id               BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    flow_no          VARCHAR(64)     NOT NULL,
    biz_no           VARCHAR(64)     NOT NULL,
    registration_id  BIGINT UNSIGNED DEFAULT NULL,
    order_id         BIGINT UNSIGNED DEFAULT NULL,
    item_id          BIGINT UNSIGNED DEFAULT NULL,
    user_id          BIGINT UNSIGNED NOT NULL,
    amount           DECIMAL(12,2)   NOT NULL,
    type             TINYINT         NOT NULL,
    status           TINYINT         NOT NULL,
    created_at       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_fund_flows_no (flow_no),
    UNIQUE KEY uk_fund_flows_biz_type (biz_no, type),
    INDEX idx_fund_flows_user_time (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='immutable fund ledger';

CREATE TABLE IF NOT EXISTS payment_records (
    id                BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    pay_no            VARCHAR(64)     NOT NULL,
    order_id          BIGINT UNSIGNED NOT NULL,
    user_id           BIGINT UNSIGNED NOT NULL,
    amount            DECIMAL(12,2)   NOT NULL,
    channel           VARCHAR(32)     NOT NULL,
    channel_trade_no  VARCHAR(128)    DEFAULT NULL,
    status            TINYINT         NOT NULL,
    simulated_result  VARCHAR(16)     NOT NULL DEFAULT 'SUCCESS',
    requested_at      DATETIME(3)     NOT NULL,
    paid_at           DATETIME(3)     DEFAULT NULL,
    closed_at         DATETIME(3)     DEFAULT NULL,
    raw_notify        TEXT            DEFAULT NULL,
    created_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_payment_records_no (pay_no),
    UNIQUE KEY uk_payment_records_order_pay (order_id, pay_no),
    INDEX idx_payment_records_order_status (order_id, status),
    INDEX idx_payment_records_channel_trade (channel, channel_trade_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='payment attempts';
