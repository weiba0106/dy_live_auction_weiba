# Auction Registration, Redis Stream Persistence, and Payment Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build an end-to-end auction flow where users register with a 10% deposit, Redis Lua adjudicates bids and responds immediately, Redis Stream persists accepted bids asynchronously, and winners complete a simulated payment with timeout protection.

**Architecture:** MySQL remains authoritative for balances, deposits, registrations, orders, payments, and durable bid history. Redis remains authoritative for live auction state; Lua validates registration and bids, updates the live snapshot, and appends one idempotent event to a Stream. Stream consumers persist events with version checks, while settlement and payment services use MySQL transactions and compare-and-set state transitions.

**Tech Stack:** Java 17, Spring Boot 2.7.18, MyBatis-Plus 3.5.5, Redisson 3.23.5, MySQL 8, JUnit 5/Mockito, React 19, TypeScript 6, Vite 8, Ant Design 6, Vitest.

## Global Constraints

- Implement on branch `codex/auction-registration-payment`, based on `codex/redis-lua-bid-adjudication`.
- Preserve all pre-existing unstaged and untracked user files; never use `git add .`, `git reset --hard`, or a checkout that discards changes.
- Deposit rate is exactly `0.1000`; calculate `startPrice × depositRate` with `RoundingMode.HALF_UP` to two decimal places.
- Require `startPrice >= 0.10`; require `incrementAmount > 0`; if present, `maxPrice >= startPrice + incrementAmount`.
- Once the first registration exists, lock `startPrice`, `incrementAmount`, `maxPrice`, `durationMinutes`, `delaySeconds`, and `depositRate`; only descriptive fields remain editable.
- Payment deadline is exactly 15 minutes after settlement; protection ends exactly 3 minutes after the deadline.
- Redis is the only live-bid adjudicator. Redis failure rejects bids and never falls back to MySQL bidding.
- A successful Lua result is not rolled back because MySQL persistence is temporarily unavailable.
- Stream persistence retries at most 5 deliveries before moving the event to `auction:bid:dlq`.
- Do not add RabbitMQ, Kafka, or another message broker.
- Keep existing HTTP and WebSocket bidding entry points, but route both through one service method and one Lua script.
- Use integer cents in Redis and `BigDecimal` with scale 2 in Java/MySQL.

---

## File Structure

### Common domain

- Modify `server/dy-common/src/main/java/com/dy/liveauction/common/enums/OrderStatus.java`: preserve legacy numeric codes while adding payment intermediate states.
- Create `server/dy-common/src/main/java/com/dy/liveauction/common/enums/RegistrationStatus.java`: registration/deposit lifecycle.
- Create `server/dy-common/src/main/java/com/dy/liveauction/common/enums/FundFlowType.java`: idempotent fund actions.
- Create `server/dy-common/src/main/java/com/dy/liveauction/common/enums/FundFlowStatus.java`: ledger processing result.
- Create `server/dy-common/src/main/java/com/dy/liveauction/common/enums/PaymentStatus.java`: simulated payment lifecycle.

### Persistence

- Create `docs/auction-registration-payment-schema.sql`: fresh-install add-on schema that can be applied after the existing base schema without staging the user's current `docs/init.sql` edits.
- Create `docs/auction-registration-payment-migration.sql`: repeatable MySQL 8 migration for existing databases.
- Modify `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/AuctionItem.java`: deposit rate and Redis version.
- Modify `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/Bid.java`: request ID and Redis version.
- Modify `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/Order.java`: payable/deposit amounts, deadlines, close time, version.
- Create `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/AuctionRegistration.java`: one registration per user/item.
- Create `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/FundFlow.java`: immutable idempotent money ledger.
- Create `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/PaymentRecord.java`: simulated channel record.
- Create matching `AuctionRegistrationMapper`, `FundFlowMapper`, and `PaymentRecordMapper`.
- Modify `AuctionItemMapper`, `BidMapper`, `OrderMapper`, and `UserMapper` with lock, CAS, versioned snapshot, and money updates.

### Services

- Create `service/fund/DepositCalculator.java`: the only deposit rounding implementation.
- Create `service/auction/AuctionRuleValidator.java`: shared create/update validation for start, increment, and cap prices.
- Create `service/registration/AuctionRegistrationService.java` and `impl/AuctionRegistrationServiceImpl.java`: registration transaction and queries.
- Create `service/registration/dto/RegistrationVO.java`: user-facing registration state.
- Create `service/fund/DepositSettlementService.java` and implementation: release, offset, and forfeit with fund flows.
- Modify `service/auction/redis/RedisBidAdjudicator.java`: preheat, registrant set, request idempotency, live snapshot, bid Lua, close Lua.
- Create `service/auction/redis/RedisAuctionSnapshot.java`: typed Redis state.
- Modify `RedisBidAdjudicationResult.java`: response fields needed without a MySQL read.
- Create `service/auction/dto/BidResultVO.java`: stable API/WS bid response.
- Create `service/auction/stream/BidAcceptedEvent.java`: parsed Stream payload.
- Create `service/auction/stream/BidPersistenceService.java`: one transactional durable write.
- Create `service/auction/stream/BidStreamConsumer.java`: group read, ACK, pending recovery, DLQ.
- Create `service/auction/settlement/AuctionSettlementService.java`: final Redis snapshot, deposits, and order creation.
- Create `service/payment/PaymentService.java` and implementation: pay, refresh, timeout, and confirmation.
- Create `service/payment/gateway/SimulatedPaymentGateway.java`: deterministic simulated channel.
- Create payment DTOs under `service/payment/dto`.
- Create `service/payment/scheduler/PaymentTimeoutScheduler.java`: ZSet processing plus DB fallback.
- Create `service/auction/redis/AuctionRedisRecovery.java`: startup recovery without overwriting an existing live Redis state.

### API

- Modify `AuctionUserController`, `AuctionAdminController`, and `WebSocketBidController`.
- Add registration and payment endpoints to `AuctionUserController`.
- Keep route names compatible and change the bid request to JSON with `amount` and `requestId`.

### Frontends

- Modify `frontend-user/src/api/business.ts`, `types.ts`, `pages/RoomDetail/index.tsx`, and `pages/Orders/index.tsx`.
- Create `frontend-user/src/features/auction/model.ts` and tests for deposit, CTA, and countdown view models.
- Create `frontend-user/src/features/order/model.ts` and tests for order status/payment amount display.
- Modify `frontend-admin/src/types.ts`, `api/business.ts`, `pages/Auction/Create.tsx`, `Edit.tsx`, `List.tsx`, `Detail.tsx`, and `pages/Order/index.tsx`.
- Create `frontend-admin/src/features/auction/model.ts` and tests for rule locking and zero-registration warnings.

---

### Task 1: Database Schema, Enums, Entities, and Deposit Calculation

**Files:**
- Modify: `server/dy-service/pom.xml`
- Modify: `server/dy-common/src/main/java/com/dy/liveauction/common/enums/OrderStatus.java`
- Create: `server/dy-common/src/main/java/com/dy/liveauction/common/enums/RegistrationStatus.java`
- Create: `server/dy-common/src/main/java/com/dy/liveauction/common/enums/FundFlowType.java`
- Create: `server/dy-common/src/main/java/com/dy/liveauction/common/enums/FundFlowStatus.java`
- Create: `server/dy-common/src/main/java/com/dy/liveauction/common/enums/PaymentStatus.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/AuctionItem.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/Bid.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/Order.java`
- Create: `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/AuctionRegistration.java`
- Create: `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/FundFlow.java`
- Create: `server/dy-dao/src/main/java/com/dy/liveauction/dao/entity/PaymentRecord.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/fund/DepositCalculator.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/AuctionRuleValidator.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/fund/DepositCalculatorTest.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/AuctionRuleValidatorTest.java`
- Create: `docs/auction-registration-payment-migration.sql`
- Create: `docs/auction-registration-payment-schema.sql`

**Interfaces:**
- Produces: `BigDecimal DepositCalculator.calculate(BigDecimal startPrice, BigDecimal depositRate)`
- Produces: `void AuctionRuleValidator.validate(BigDecimal startPrice, BigDecimal incrementAmount, BigDecimal maxPrice)`
- Produces: numeric status enums used by all later mapper and service tasks.
- Produces: schema columns and entity properties used by Tasks 2–7.

- [ ] **Step 1: Add backend test dependencies**

Add this test-scoped dependency to `server/dy-service/pom.xml`:

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-test</artifactId>
    <scope>test</scope>
</dependency>
```

- [ ] **Step 2: Write the failing deposit calculation test**

```java
class DepositCalculatorTest {
    private final DepositCalculator calculator = new DepositCalculator();

    @Test
    void calculatesTenPercentUsingCurrencyRounding() {
        assertThat(calculator.calculate(new BigDecimal("800.00"), new BigDecimal("0.1000")))
                .isEqualByComparingTo("80.00");
        assertThat(calculator.calculate(new BigDecimal("10.05"), new BigDecimal("0.1000")))
                .isEqualByComparingTo("1.01");
    }

    @Test
    void rejectsStartPriceBelowTenCents() {
        assertThatThrownBy(() -> calculator.calculate(new BigDecimal("0.09"), new BigDecimal("0.1000")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("起拍价");
    }
}
```

Add rule-validation coverage:

```java
class AuctionRuleValidatorTest {
    private final AuctionRuleValidator validator = new AuctionRuleValidator();

    @Test
    void rejectsNonPositiveIncrement() {
        assertThatThrownBy(() -> validator.validate(money("100"), money("0"), null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("加价幅度");
    }

    @Test
    void rejectsCapBelowFirstLegalBid() {
        assertThatThrownBy(() -> validator.validate(money("100"), money("10"), money("109")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("封顶价");
    }
}
```

- [ ] **Step 3: Run the test and verify failure**

Run:

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=DepositCalculatorTest,AuctionRuleValidatorTest test
```

Expected: compilation fails because `DepositCalculator` does not exist.

- [ ] **Step 4: Implement the calculator and status enums**

```java
@Component
public class DepositCalculator {
    public static final BigDecimal DEFAULT_RATE = new BigDecimal("0.1000");
    private static final BigDecimal MIN_START_PRICE = new BigDecimal("0.10");

    public BigDecimal calculate(BigDecimal startPrice, BigDecimal depositRate) {
        if (startPrice == null || startPrice.compareTo(MIN_START_PRICE) < 0) {
            throw new BizException(400, "起拍价不得低于 0.10 元");
        }
        BigDecimal rate = depositRate == null ? DEFAULT_RATE : depositRate;
        return startPrice.multiply(rate).setScale(2, RoundingMode.HALF_UP);
    }
}
```

```java
@Component
public class AuctionRuleValidator {
    public void validate(BigDecimal startPrice, BigDecimal incrementAmount, BigDecimal maxPrice) {
        if (startPrice == null || startPrice.compareTo(new BigDecimal("0.10")) < 0) {
            throw new BizException(400, "起拍价不得低于 0.10 元");
        }
        if (incrementAmount == null || incrementAmount.signum() <= 0) {
            throw new BizException(400, "加价幅度必须大于 0");
        }
        if (maxPrice != null && maxPrice.compareTo(startPrice.add(incrementAmount)) < 0) {
            throw new BizException(400, "封顶价不得低于首次合法出价");
        }
    }
}
```

Use these stable enum codes:

```java
// OrderStatus keeps existing meanings for legacy rows.
WAIT_PAY(1), PAID(2), CLOSED(3), PAYING(4),
PAY_CONFIRMING(5), CLOSE_PENDING(6), REFUNDING(7), REFUNDED(8);

// RegistrationStatus
FROZEN(1), RELEASED(2), OFFSET(3), FORFEITED(4),
REFUNDING(5), REFUNDED(6);

// PaymentStatus
INIT(1), PROCESSING(2), SUCCESS(3), FAILED(4),
CLOSED(5), SUCCESS_LATE(6), REFUNDING(7), REFUNDED(8);

// FundFlowType
DEPOSIT_FREEZE(1), DEPOSIT_RELEASE(2), DEPOSIT_OFFSET(3),
DEPOSIT_FORFEIT(4), REFUND(5), PAYMENT(6);

// FundFlowStatus
PROCESSING(1), SUCCESS(2), FAILED(3);
```

- [ ] **Step 5: Add entities and the repeatable migration**

Use Lombok `@Data`, `@TableName`, and the existing `BaseEntity` pattern. Add these exact financial fields:

```java
// AuctionRegistration
private String registrationNo;
private Long itemId;
private Long userId;
private BigDecimal depositRate;
private BigDecimal depositAmount;
private Integer status;
private LocalDateTime registeredAt;
private LocalDateTime releasedAt;
private LocalDateTime offsetAt;
private LocalDateTime forfeitedAt;

// FundFlow
private String flowNo;
private String bizNo;
private Long registrationId;
private Long orderId;
private Long itemId;
private Long userId;
private BigDecimal amount;
private Integer type;
private Integer status;

// PaymentRecord
private String payNo;
private Long orderId;
private Long userId;
private BigDecimal amount;
private String channel;
private String channelTradeNo;
private Integer status;
private String simulatedResult;
private LocalDateTime requestedAt;
private LocalDateTime paidAt;
private LocalDateTime closedAt;
private String rawNotify;
```

The migration must:

```sql
ALTER TABLE auction_items
    ADD COLUMN deposit_rate DECIMAL(5,4) NOT NULL DEFAULT 0.1000,
    ADD COLUMN redis_version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE bids
    ADD COLUMN request_id VARCHAR(64) NULL,
    ADD COLUMN redis_version BIGINT NOT NULL DEFAULT 0;
UPDATE bids SET request_id = CONCAT('legacy-', id) WHERE request_id IS NULL;
ALTER TABLE bids MODIFY request_id VARCHAR(64) NOT NULL;
CREATE UNIQUE INDEX uk_bids_item_request_id ON bids(item_id, request_id);

ALTER TABLE orders
    ADD COLUMN deposit_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
    ADD COLUMN payable_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00,
    ADD COLUMN pay_deadline DATETIME(3) NULL,
    ADD COLUMN protect_until DATETIME(3) NULL,
    ADD COLUMN closed_at DATETIME(3) NULL,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
UPDATE orders SET payable_amount = final_price WHERE payable_amount = 0;
```

Wrap each column/table/index creation in the repository's existing `information_schema` plus prepared-statement pattern so rerunning the migration is safe. Create `auction_registrations`, `fund_flows`, and `payment_records` with the unique keys defined in the design spec. Put the same new tables and columns in `docs/auction-registration-payment-schema.sql` as an additive fresh-install script; leave the user's existing unstaged `docs/init.sql` unchanged.

- [ ] **Step 6: Run tests and compile all backend modules**

Run:

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=DepositCalculatorTest,AuctionRuleValidatorTest test
mvn -f server/pom.xml -DskipTests package
```

Expected: the calculator tests pass and all four modules compile.

- [ ] **Step 7: Commit Task 1 only**

```powershell
git add -- docs/auction-registration-payment-migration.sql docs/auction-registration-payment-schema.sql server/dy-common/src/main/java/com/dy/liveauction/common/enums server/dy-dao/src/main/java/com/dy/liveauction/dao/entity server/dy-service/pom.xml server/dy-service/src/main/java/com/dy/liveauction/service/fund/DepositCalculator.java server/dy-service/src/main/java/com/dy/liveauction/service/auction/AuctionRuleValidator.java server/dy-service/src/test/java/com/dy/liveauction/service/fund/DepositCalculatorTest.java server/dy-service/src/test/java/com/dy/liveauction/service/auction/AuctionRuleValidatorTest.java
git diff --cached --check
git commit -m "feat: add registration payment domain model"
```

### Task 2: Registration Transaction, Deposit Freeze, and Rule Locking

**Files:**
- Create: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/AuctionRegistrationMapper.java`
- Create: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/FundFlowMapper.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/AuctionItemMapper.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/UserMapper.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/registration/AuctionRegistrationService.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/registration/impl/AuctionRegistrationServiceImpl.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/registration/dto/RegistrationVO.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/impl/AuctionServiceImpl.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/dto/AuctionDetailVO.java`
- Modify: `server/dy-api/src/main/java/com/dy/liveauction/api/controller/AuctionUserController.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/registration/AuctionRegistrationServiceImplTest.java`

**Interfaces:**
- Consumes: `DepositCalculator.calculate`.
- Consumes: `AuctionRuleValidator.validate` in both create and update paths.
- Produces: `RegistrationVO register(Long itemId, Long userId)`.
- Produces: `RegistrationVO get(Long itemId, Long userId)`.
- Produces: `List<RegistrationVO> listByUser(Long userId)`.
- Produces: `List<Long> listFrozenUserIds(Long itemId)`, `long count(Long itemId)`, and `BigDecimal sumFrozen(Long itemId)` for Redis preheat and admin views.

- [ ] **Step 1: Write failing registration tests**

Cover the exact invariants:

```java
@Test
void freezesTenPercentAndCreatesOneLedgerEntry() {
    when(itemMapper.selectByIdForUpdate(7L)).thenReturn(pendingItem("800.00"));
    when(registrationMapper.selectByItemAndUser(7L, 9L)).thenReturn(null);
    when(userMapper.freezeDeposit(9L, new BigDecimal("80.00"))).thenReturn(1);

    RegistrationVO result = service.register(7L, 9L);

    assertThat(result.getDepositAmount()).isEqualByComparingTo("80.00");
    verify(registrationMapper).insert(argThat(r -> r.getStatus() == RegistrationStatus.FROZEN.getCode()));
    verify(fundFlowMapper).insert(argThat(f -> f.getBizNo().equals("DEPOSIT_FREEZE:7:9")));
}

@Test
void repeatedRegistrationReturnsExistingRecordWithoutFreezingAgain() {
    when(itemMapper.selectByIdForUpdate(7L)).thenReturn(pendingItem("800.00"));
    when(registrationMapper.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration("80.00"));

    service.register(7L, 9L);

    verify(userMapper, never()).freezeDeposit(anyLong(), any());
    verify(fundFlowMapper, never()).insert(any());
}

@Test
void activeAuctionRejectsRegistration() {
    AuctionItem item = pendingItem("800.00");
    item.setStatus(2);
    when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item);
    assertThatThrownBy(() -> service.register(7L, 9L))
            .isInstanceOf(BizException.class)
            .hasMessageContaining("报名已截止");
}
```

- [ ] **Step 2: Run tests and verify failure**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=AuctionRegistrationServiceImplTest test
```

Expected: compilation fails because the registration service and mapper methods do not exist.

- [ ] **Step 3: Add locking and money mapper methods**

```java
@Select("SELECT * FROM auction_items WHERE id = #{itemId} FOR UPDATE")
AuctionItem selectByIdForUpdate(@Param("itemId") Long itemId);

@Update("""
    UPDATE users
    SET balance = balance - #{amount},
        frozen_balance = frozen_balance + #{amount}
    WHERE id = #{userId}
      AND balance >= #{amount}
    """)
int freezeDeposit(Long userId, BigDecimal amount);
```

`AuctionRegistrationMapper` must expose exact-item queries and conditional status transitions:

```java
AuctionRegistration selectByItemAndUser(Long itemId, Long userId);
List<AuctionRegistration> selectFrozenByItem(Long itemId);
long countByItem(Long itemId);
BigDecimal sumFrozenByItem(Long itemId);
int transitionStatus(Long id, Integer fromStatus, Integer toStatus, LocalDateTime changedAt);
```

- [ ] **Step 4: Implement the transactional registration service**

```java
@Transactional
public RegistrationVO register(Long itemId, Long userId) {
    AuctionItem item = requirePendingForUpdate(itemId);
    AuctionRegistration existing = registrationMapper.selectByItemAndUser(itemId, userId);
    if (existing != null) return RegistrationVO.from(existing);

    BigDecimal deposit = calculator.calculate(item.getStartPrice(), item.getDepositRate());
    if (userMapper.freezeDeposit(userId, deposit) != 1) {
        throw new BizException(ErrorCode.BALANCE_INSUFFICIENT);
    }

    AuctionRegistration registration = newRegistration(item, userId, deposit);
    registrationMapper.insert(registration);
    fundFlowMapper.insert(freezeFlow(registration));
    runAfterCommit(() -> redisBidAdjudicator.addRegistrant(itemId, userId));
    return RegistrationVO.from(registration);
}
```

Generate stable business identifiers:

```text
registrationNo = REG:{itemId}:{userId}
flowNo         = UUID without dashes
bizNo          = DEPOSIT_FREEZE:{itemId}:{userId}
```

- [ ] **Step 5: Add registration endpoints and auction detail fields**

```java
@PostMapping("/auction/{id}/register")
public Result<RegistrationVO> register(@PathVariable Long id, HttpServletRequest request)

@GetMapping("/auction/{id}/registration")
public Result<RegistrationVO> registration(@PathVariable Long id, HttpServletRequest request)

@GetMapping("/user/registrations")
public Result<List<RegistrationVO>> myRegistrations(HttpServletRequest request)
```

Add `depositRate`, `depositAmount`, `registrationCount`, `registered`, and `registrationStatus` to `AuctionDetailVO`.

- [ ] **Step 6: Lock bidding rules after the first registration**

Call `auctionRuleValidator.validate` before both creating and updating an auction item. In `AuctionServiceImpl.updateAuction`, if registrations exist, compare the persisted financial/rule fields to the request. Reject a change with:

```java
throw new BizException(409, "已有用户报名，起拍价和竞拍规则不可修改");
```

Allow `name`, `description`, and `images` to remain editable.

- [ ] **Step 7: Run registration and auction service tests**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=AuctionRegistrationServiceImplTest test
```

Expected: all registration tests pass.

- [ ] **Step 8: Commit Task 2 only**

```powershell
git add -- server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/AuctionRegistrationMapper.java server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/FundFlowMapper.java server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/AuctionItemMapper.java server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/UserMapper.java server/dy-service/src/main/java/com/dy/liveauction/service/registration server/dy-service/src/main/java/com/dy/liveauction/service/auction/impl/AuctionServiceImpl.java server/dy-service/src/main/java/com/dy/liveauction/service/auction/dto/AuctionDetailVO.java server/dy-api/src/main/java/com/dy/liveauction/api/controller/AuctionUserController.java server/dy-service/src/test/java/com/dy/liveauction/service/registration
git diff --cached --check
git commit -m "feat: add auction registration deposits"
```

### Task 3: Redis Preheat, Idempotent Lua Adjudication, and Redis-Only Bid Response

**Files:**
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/redis/RedisBidAdjudicator.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/redis/RedisBidAdjudicationResult.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/redis/RedisAuctionSnapshot.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/dto/BidResultVO.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/dto/BidRequest.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/AuctionService.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/impl/AuctionServiceImpl.java`
- Modify: `server/dy-api/src/main/java/com/dy/liveauction/api/controller/AuctionUserController.java`
- Modify: `server/dy-api/src/main/java/com/dy/liveauction/api/websocket/WebSocketBidController.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/redis/RedisBidScriptContractTest.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/impl/RedisBidServiceTest.java`

**Interfaces:**
- Consumes: frozen registration IDs from Task 2.
- Produces: `initializeAuction(AuctionItem item, Collection<Long> registrantIds)`.
- Produces: `RedisAuctionSnapshot getSnapshot(Long itemId)`.
- Produces: `RedisBidAdjudicationResult adjudicate(Long itemId, Long userId, BigDecimal amount, LocalDateTime now, String requestId)`.
- Produces: `BidResultVO AuctionService.placeBid(Long itemId, Long userId, BigDecimal amount, String requestId)`.

- [ ] **Step 1: Write failing Lua contract and service tests**

```java
@Test
void scriptChecksIdempotencyAndRegistrationBeforeMutation() {
    String script = RedisBidAdjudicator.bidScript();
    assertThat(script).contains("HGET', requestKey, requestId");
    assertThat(script).contains("SISMEMBER', registrantsKey, userId");
    assertThat(script.indexOf("SISMEMBER")).isLessThan(script.indexOf("HINCRBY"));
    assertThat(script).contains("'XADD', streamKey");
}

@Test
void redisBidPathDoesNotCallBidOrUserMappers() {
    when(adjudicator.adjudicate(7L, 9L, new BigDecimal("850.00"), now, "req-1"))
            .thenReturn(acceptedResult());
    service.placeBid(7L, 9L, new BigDecimal("850.00"), "req-1");
    verifyNoInteractions(bidMapper);
    verify(userMapper, never()).freezeBidFunds(anyLong(), any());
}
```

- [ ] **Step 2: Run tests and verify failure**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=RedisBidScriptContractTest,RedisBidServiceTest test
```

Expected: compilation fails because the new signatures and script accessor do not exist.

- [ ] **Step 3: Expand the preheated Redis state**

Store these fields in `auction:{itemId}:state`:

```text
itemId, roomId, name, status, startPriceCents, currentPriceCents,
currentBidderId, bidCount, incrementCents, maxPriceCents,
actualEndTimeMs, delaySeconds, version
```

`initializeAuction` must atomically replace:

```text
auction:{itemId}:state
auction:{itemId}:registrants
auction:{itemId}:ranking
```

and update `auction:end:zset` only for active items. `createAuction` invokes it after commit with an empty registrant list; `startAuction` invokes it after commit with all frozen registrations.

- [ ] **Step 4: Replace the bid Lua script**

Use six keys in one Redis slot-compatible order:

```text
stateKey
rankingKey
registrantsKey
streamKey
endZSetKey
requestKey
```

The script must:

```lua
local saved = redis.call('HGET', requestKey, requestId)
if saved then
    return {'DUPLICATE', saved}
end

if redis.call('SISMEMBER', registrantsKey, userId) ~= 1 then
    return {'NOT_REGISTERED'}
end

-- existing status, time, max price, winner and increment checks
-- update state/ranking/end ZSet
-- XADD BID_ACCEPTED

local serialized = table.concat({
    tostring(amount), tostring(currentPrice), oldBidder,
    tostring(bidCount), tostring(newEndTime), tostring(delayed),
    tostring(sold), tostring(version), roomId, itemName
}, '|')
redis.call('HSET', requestKey, requestId, serialized)
local ttl = math.max(86400, math.ceil((newEndTime - nowMs) / 1000) + 86400)
redis.call('EXPIRE', requestKey, ttl)
return {'OK', serialized}
```

Parse both `OK` and `DUPLICATE` into the same result and set `duplicate=true` for the latter. Add the explicit business error `"未报名或报名已失效，无法出价"` for `NOT_REGISTERED`.

- [ ] **Step 5: Remove synchronous persistence and full-bid fund freezing from the Redis path**

Change the public method:

```java
public BidResultVO placeBid(Long itemId, Long userId, BigDecimal amount, String requestId) {
    validateRequestId(requestId);
    RedisBidAdjudicationResult result =
            redisBidAdjudicator.adjudicate(itemId, userId, amount, LocalDateTime.now(), requestId);
    if (!result.isDuplicate()) {
        broadcastAcceptedBid(result);
    }
    return BidResultVO.from(result);
}
```

Delete the database fallback and the obsolete `freezeBidFunds`, `releaseFrozenFunds`, and synchronous bid insert logic. If the configured Lua engine is disabled, return a service-unavailable business error instead of using MySQL bidding.

- [ ] **Step 6: Update HTTP and WebSocket payloads**

```java
@Data
public class BidRequest {
    private BigDecimal amount;
    private String requestId;
}
```

HTTP:

```java
@PostMapping("/auction/{id}/bid")
public Result<BidResultVO> bid(@PathVariable Long id,
                               @RequestBody BidRequest request,
                               HttpServletRequest servletRequest)
```

WebSocket reads the same `amount` and `requestId` fields and calls the same four-argument service method.

- [ ] **Step 7: Overlay active auction reads with Redis state**

When an auction is active, `getDetail` and `listByRoom` overlay `currentPrice`, `currentBidderId`, `bidCount`, `actualEndTime`, `status`, and `redisVersion` from `RedisAuctionSnapshot`. MySQL remains the fallback only for read display when no live state exists; it is not a bidding fallback.

```java
private AuctionDetailVO overlayLiveState(AuctionDetailVO vo) {
    RedisAuctionSnapshot snapshot = redisBidAdjudicator.getSnapshot(vo.getId());
    if (snapshot == null) return vo;
    vo.setCurrentPrice(snapshot.currentPrice());
    vo.setCurrentBidderId(snapshot.currentBidderId());
    vo.setBidCount(snapshot.bidCount());
    vo.setActualEndTime(snapshot.actualEndTime());
    vo.setStatus(snapshot.status());
    vo.setRedisVersion(snapshot.version());
    return vo;
}
```

- [ ] **Step 8: Run Redis bid tests**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=RedisBidScriptContractTest,RedisBidServiceTest test
```

Expected: both test classes pass and no synchronous mapper interaction occurs.

- [ ] **Step 9: Commit Task 3 only**

```powershell
git add -- server/dy-service/src/main/java/com/dy/liveauction/service/auction server/dy-api/src/main/java/com/dy/liveauction/api/controller/AuctionUserController.java server/dy-api/src/main/java/com/dy/liveauction/api/websocket/WebSocketBidController.java server/dy-service/src/test/java/com/dy/liveauction/service/auction
git diff --cached --check
git commit -m "feat: adjudicate registered bids with redis lua"
```

### Task 4: Redis Stream Consumer, Versioned Persistence, Retry, and DLQ

**Files:**
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/BidMapper.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/AuctionItemMapper.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/stream/BidAcceptedEvent.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/stream/BidPersistenceService.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/stream/BidStreamConsumer.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/stream/BidPersistenceServiceTest.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/stream/BidStreamConsumerTest.java`
- Modify: `server/dy-api/src/main/resources/application.yml`

**Interfaces:**
- Consumes: `BID_ACCEPTED` fields from Task 3.
- Produces: `void BidPersistenceService.persist(BidAcceptedEvent event)`.
- Produces: consumer group `auction-bid-persistence` and configurable consumer name.

- [ ] **Step 1: Write failing persistence and ACK tests**

```java
@Test
void persistsOneBidAndOnlyAdvancesHigherSnapshotVersion() {
    when(bidMapper.existsByRequestId("req-1")).thenReturn(false);
    when(itemMapper.updateSnapshotIfNewer(eq(7L), eq(3L), any(), eq(9L), eq(1), any())).thenReturn(1);

    service.persist(event("req-1", 3L));

    verify(bidMapper).insert(argThat(b -> b.getRequestId().equals("req-1")));
    verify(itemMapper).updateSnapshotIfNewer(eq(7L), eq(3L), any(), eq(9L), eq(1), any());
}

@Test
void acknowledgesOnlyAfterPersistenceSucceeds() {
    consumer.process(messageId, payload());
    verify(persistenceService).persist(any());
    verify(stream).ack("auction-bid-persistence", messageId);
}

@Test
void failedPersistenceLeavesMessagePending() {
    doThrow(new RuntimeException("mysql unavailable")).when(persistenceService).persist(any());
    consumer.process(messageId, payload());
    verify(stream, never()).ack(anyString(), any());
}
```

- [ ] **Step 2: Run tests and verify failure**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=BidPersistenceServiceTest,BidStreamConsumerTest test
```

Expected: compilation fails because Stream persistence classes do not exist.

- [ ] **Step 3: Implement idempotent transactional persistence**

```java
@Transactional
public void persist(BidAcceptedEvent event) {
    if (bidMapper.existsByRequestId(event.requestId())) return;

    AuctionItem item = auctionItemMapper.selectByIdForUpdate(event.itemId());
    if (item == null) throw new BizException(ErrorCode.AUCTION_NOT_FOUND);

    Bid bid = event.toBid();
    bid.setIsValid(0);
    bidMapper.insert(bid);

    if (item.getStatus() == 2 && event.version() > item.getRedisVersion()) {
        auctionItemMapper.updateSnapshotIfNewer(
                event.itemId(), event.version(), event.amount(),
                event.userId(), event.bidCount(), event.actualEndTime());
        item.setRedisVersion(event.version());
        item.setCurrentBidderId(event.userId());
    }

    if (event.version().equals(item.getRedisVersion())
            && event.userId().equals(item.getCurrentBidderId())) {
        bidMapper.invalidateActiveBids(event.itemId());
        bidMapper.markValidByRequestId(event.requestId());
    }
}
```

`updateSnapshotIfNewer` must include:

```sql
WHERE id = #{itemId}
  AND redis_version < #{redisVersion}
  AND status IN (1, 2)
```

This permits lagging active snapshots to advance but prevents late events from overwriting a sold, ended, or cancelled terminal row. If settlement has already written the same final version, the matching winning event can still become the one valid bid record without changing the terminal snapshot.

- [ ] **Step 4: Implement Redisson 3.23.5 consumer-group operations**

Use the verified APIs:

```java
RStream<String, String> stream =
        redissonClient.getStream("auction:bid:stream", StringCodec.INSTANCE);
stream.createGroup(StreamCreateGroupArgs.name(GROUP).makeStream());
Map<StreamMessageId, Map<String, String>> messages =
        stream.readGroup(GROUP, consumerName,
                StreamReadGroupArgs.neverDelivered().count(batchSize).timeout(Duration.ofMillis(100)));
stream.ack(GROUP, messageId);
```

Ignore only Redis `BUSYGROUP` when creating the group; rethrow other initialization failures.

- [ ] **Step 5: Implement pending recovery and DLQ**

Use:

```java
AutoClaimResult<String, String> claimed =
        stream.autoClaim(GROUP, consumerName, pendingIdleMs,
                TimeUnit.MILLISECONDS, StreamMessageId.MIN, batchSize);
```

For each claimed entry, read `PendingEntry.getLastTimeDelivered()` through `listPending`. If delivery count exceeds 5:

```java
Map<String, String> dead = new LinkedHashMap<>(payload);
dead.put("originalStreamId", messageId.toString());
dead.put("failedAtMs", String.valueOf(System.currentTimeMillis()));
dead.put("reason", failure.getClass().getSimpleName());
dlq.addAll(dead);
stream.ack(GROUP, messageId);
```

Otherwise call `process` again and leave it pending on failure.

- [ ] **Step 6: Add configuration**

```yaml
auction:
  bid:
    redis-lua-enabled: true
    stream:
      group: auction-bid-persistence
      consumer-name: ${HOSTNAME:local}-${random.uuid}
      batch-size: 50
      pending-idle-ms: 30000
      max-deliveries: 5
```

- [ ] **Step 7: Run Stream tests and backend package**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=BidPersistenceServiceTest,BidStreamConsumerTest test
mvn -f server/pom.xml -DskipTests package
```

Expected: tests pass and Redisson 3.23.5 method signatures compile.

- [ ] **Step 8: Commit Task 4 only**

```powershell
git add -- server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/BidMapper.java server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/AuctionItemMapper.java server/dy-service/src/main/java/com/dy/liveauction/service/auction/stream server/dy-service/src/test/java/com/dy/liveauction/service/auction/stream server/dy-api/src/main/resources/application.yml
git diff --cached --check
git commit -m "feat: persist accepted bids from redis stream"
```

### Task 5: Atomic Auction Close, Deposit Settlement, and Order Creation

**Files:**
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/fund/DepositSettlementService.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/fund/impl/DepositSettlementServiceImpl.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/settlement/AuctionSettlementService.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/settlement/impl/AuctionSettlementServiceImpl.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/redis/RedisBidAdjudicator.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/scheduler/AuctionScheduler.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/impl/AuctionServiceImpl.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/order/OrderService.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/order/impl/OrderServiceImpl.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/OrderMapper.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/UserMapper.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/settlement/AuctionSettlementServiceImplTest.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/fund/DepositSettlementServiceImplTest.java`

**Interfaces:**
- Consumes: final `RedisAuctionSnapshot`.
- Produces: `RedisAuctionSnapshot closeIfDue(Long itemId, long nowMs)`.
- Produces: `Order createSettlementOrder(AuctionItem item, AuctionRegistration winnerRegistration, LocalDateTime settledAt)`.
- Produces: release-all, release-losers, offset-winner, and forfeit-winner idempotent fund operations.

- [ ] **Step 1: Write failing sold, unsold, and cancellation tests**

```java
@Test
void soldAuctionReleasesLosersAndCreatesDiscountedOrder() {
    when(redis.closeIfDue(7L, nowMs)).thenReturn(soldSnapshot(9L, "1260.00"));
    when(registrations.selectFrozenByItem(7L)).thenReturn(List.of(winner(9L, "80.00"), loser(10L, "80.00")));

    settlement.settleDueAuction(7L, now);

    verify(deposits).release(7L, 10L, "AUCTION_LOST");
    verify(orderService).createSettlementOrder(argThat(o ->
            o.getDepositAmount().compareTo(new BigDecimal("80.00")) == 0
            && o.getPayableAmount().compareTo(new BigDecimal("1180.00")) == 0));
}

@Test
void unsoldAuctionReleasesEveryFrozenDeposit() {
    when(redis.closeIfDue(7L, nowMs)).thenReturn(endedSnapshot());
    settlement.settleDueAuction(7L, now);
    verify(deposits).releaseAll(7L, "AUCTION_UNSOLD");
    verifyNoInteractions(orderService);
}
```

- [ ] **Step 2: Run tests and verify failure**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=AuctionSettlementServiceImplTest,DepositSettlementServiceImplTest test
```

Expected: compilation fails because settlement services do not exist.

- [ ] **Step 3: Add an atomic close Lua script**

The close script must:

```lua
local status = redis.call('HGET', stateKey, 'status')
if status == '3' or status == '4' or status == '5' then
    return {'ALREADY_CLOSED'}
end
local endTime = tonumber(redis.call('HGET', stateKey, 'actualEndTimeMs') or '0')
if status ~= '2' or endTime > nowMs then
    return {'NOT_DUE'}
end
local winner = redis.call('HGET', stateKey, 'currentBidderId') or ''
local finalStatus = winner == '' and '3' or '4'
redis.call('HSET', stateKey, 'status', finalStatus)
redis.call('ZREM', endZSetKey, itemId)
return {'OK', finalStatus, winner, currentPrice, bidCount, endTime, version}
```

Redis serialization prevents a bid from being accepted after the close script wins.

- [ ] **Step 4: Implement idempotent deposit release**

For each frozen registration:

```java
if (registrationMapper.transitionStatus(id, FROZEN, RELEASED, now) == 1) {
    if (userMapper.releaseDeposit(userId, amount) != 1) {
        throw new BizException(500, "释放保证金失败");
    }
    fundFlowMapper.insert(releaseFlow(registration, reason));
}
```

Use `DEPOSIT_RELEASE:{itemId}:{userId}` as the unique business number. Offset and forfeiture use `DEPOSIT_OFFSET:{orderId}` and `DEPOSIT_FORFEIT:{orderId}`.

`offsetWinner(orderId)` only transitions the winner registration and writes the offset ledger entry. Task 6's single `settleDepositAndTail` user update is the operation that removes the frozen deposit and charges the tail, so the frozen balance is never decremented twice. `forfeitWinner(orderId)` performs both the frozen-balance decrement and the registration/ledger transition.

- [ ] **Step 5: Create the order from the final snapshot**

```java
order.setFinalPrice(snapshot.currentPrice());
order.setDepositAmount(winnerRegistration.getDepositAmount());
order.setPayableAmount(snapshot.currentPrice().subtract(winnerRegistration.getDepositAmount()));
order.setStatus(OrderStatus.WAIT_PAY.getCode());
order.setPayDeadline(settledAt.plusMinutes(15));
order.setProtectUntil(settledAt.plusMinutes(18));
order.setVersion(0L);
```

Keep the existing unique `orders.item_id` protection so duplicate settlement returns the existing order.

- [ ] **Step 6: Replace the MySQL full-table auction scheduler**

Read due IDs from `auction:end:zset`, remove one ID to claim it, then call `settlement.settleDueAuction`. Keep a slower MySQL scan as a recovery fallback only; it must call the same settlement service and final Redis close script.

For a max-price bid, the Stream consumer invokes settlement after persisting the `sold=1` event. The HTTP bid response remains independent of settlement latency.

```java
for (String itemId : redisBidAdjudicator.dueAuctionIds(System.currentTimeMillis(), 100)) {
    if (redisBidAdjudicator.claimDueAuction(itemId)) {
        settlementService.settleDueAuction(Long.valueOf(itemId), LocalDateTime.now());
    }
}
```

- [ ] **Step 7: Route cancellation through live Redis state and release deposits**

For active auctions, atomically mark Redis state `CANCELLED` before the MySQL transaction. Persist the cancellation and release all frozen registrations in MySQL. For pending auctions, lock the item row, mark it cancelled, and release all frozen registrations. Repeated cancellation returns the existing terminal result without repeating fund flows.

```java
public void cancelAuction(Long itemId, String reason) {
    RedisAuctionSnapshot live = redisBidAdjudicator.cancelIfOpen(itemId);
    cancellationPersistenceService.persist(itemId, reason, live);
}
```

`cancelIfOpen` returns the already-cancelled snapshot on a repeated call. `persist` uses a row lock and invokes `depositSettlementService.releaseAll(itemId, "AUCTION_CANCELLED")` in one MySQL transaction.

- [ ] **Step 8: Run settlement tests**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=AuctionSettlementServiceImplTest,DepositSettlementServiceImplTest test
```

Expected: sold, unsold, repeated settlement, and cancellation money tests pass.

- [ ] **Step 9: Commit Task 5 only**

```powershell
git add -- server/dy-service/src/main/java/com/dy/liveauction/service/fund server/dy-service/src/main/java/com/dy/liveauction/service/auction/settlement server/dy-service/src/main/java/com/dy/liveauction/service/auction/redis/RedisBidAdjudicator.java server/dy-service/src/main/java/com/dy/liveauction/service/auction/scheduler/AuctionScheduler.java server/dy-service/src/main/java/com/dy/liveauction/service/auction/impl/AuctionServiceImpl.java server/dy-service/src/main/java/com/dy/liveauction/service/order server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/OrderMapper.java server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/UserMapper.java server/dy-service/src/test/java/com/dy/liveauction/service/auction/settlement server/dy-service/src/test/java/com/dy/liveauction/service/fund
git diff --cached --check
git commit -m "feat: settle auctions and registration deposits"
```

### Task 6: Simulated Payment, CAS Transitions, Timeout Protection, and Late Refund

**Files:**
- Create: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/PaymentRecordMapper.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/OrderMapper.java`
- Modify: `server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/UserMapper.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/payment/PaymentService.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/payment/impl/PaymentServiceImpl.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/payment/gateway/SimulatedPaymentGateway.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/payment/dto/PaymentRequest.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/payment/dto/PaymentResultVO.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/payment/scheduler/PaymentTimeoutScheduler.java`
- Modify: `server/dy-api/src/main/java/com/dy/liveauction/api/controller/AuctionUserController.java`
- Modify: `server/dy-api/src/main/resources/application.yml`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/payment/PaymentServiceImplTest.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/payment/PaymentTimeoutSchedulerTest.java`

**Interfaces:**
- Produces: `PaymentResultVO pay(Long orderId, Long buyerId, PaymentRequest request)`.
- Produces: `PaymentResultVO refresh(Long orderId, Long buyerId)`.
- Produces: `void handleDeadline(Long orderId, LocalDateTime now)`.
- Produces: `void handleProtectionEnd(Long orderId, LocalDateTime now)`.
- Produces: `PaymentResultVO simulateResult(Long orderId, Long buyerId, String result)` when development simulation control is enabled.
- Produces: `int OrderMapper.transition(Long orderId, int fromStatus, int toStatus, long expectedVersion)`.

- [ ] **Step 1: Write failing normal, timeout, protection, and CAS tests**

```java
@Test
void successfulPaymentOffsetsDepositAndChargesOnlyTail() {
    when(gateway.pay(any())).thenReturn(GatewayResult.SUCCESS);
    when(orderMapper.transition(11L, WAIT_PAY.getCode(), PAYING.getCode(), 0L)).thenReturn(1);
    when(orderMapper.transition(11L, PAYING.getCode(), PAID.getCode(), 1L)).thenReturn(1);
    when(userMapper.settleDepositAndTail(9L, money("80.00"), money("1180.00"))).thenReturn(1);

    PaymentResultVO result = service.pay(11L, 9L, successRequest());

    assertThat(result.getOrderStatus()).isEqualTo(PAID.getCode());
    verify(deposits).offsetWinner(11L);
}

@Test
void deadlineMovesProcessingPaymentIntoProtectionInsteadOfClosing() {
    Order order = order(PAYING, 2L);
    when(orderMapper.selectById(11L)).thenReturn(order);
    service.handleDeadline(11L, deadline);
    verify(orderMapper).transition(11L, PAYING.getCode(), PAY_CONFIRMING.getCode(), 2L);
    verify(deposits, never()).forfeitWinner(anyLong());
}

@Test
void casLoserNeverTouchesDeposit() {
    when(orderMapper.transition(11L, PAY_CONFIRMING.getCode(), CLOSED.getCode(), 3L)).thenReturn(0);
    service.handleProtectionEnd(11L, protectUntil);
    verify(deposits, never()).forfeitWinner(anyLong());
}
```

- [ ] **Step 2: Run tests and verify failure**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=PaymentServiceImplTest,PaymentTimeoutSchedulerTest test
```

Expected: compilation fails because payment services and CAS mapper methods do not exist.

- [ ] **Step 3: Implement exact-status plus version CAS**

```sql
UPDATE orders
SET status = #{toStatus},
    version = version + 1,
    paid_at = CASE WHEN #{toStatus} = 2 THEN NOW(3) ELSE paid_at END,
    closed_at = CASE WHEN #{toStatus} = 3 THEN NOW(3) ELSE closed_at END
WHERE id = #{orderId}
  AND status = #{fromStatus}
  AND version = #{expectedVersion};
```

The service reloads the order when this update returns zero and performs no fund action.

- [ ] **Step 4: Implement the simulated gateway**

`PaymentRequest.mode` accepts only in development configuration:

```text
SUCCESS     -> immediate channel success
PROCESSING  -> channel remains processing until refreshed or test state changes
FAILED      -> immediate channel failure
```

Default missing mode to `SUCCESS`. Persist the chosen result on `payment_records.simulated_result`; querying the gateway derives its result from that record so repeated refreshes are deterministic.

Add `auction.payment.simulation-control-enabled` and a buyer-owned development control method. When disabled, return `403`; when enabled, update only the active payment record for that buyer/order:

```java
public PaymentResultVO simulateResult(Long orderId, Long buyerId, String result) {
    requireSimulationControlEnabled();
    PaymentRecord record = requireBuyerPayment(orderId, buyerId);
    gateway.setResult(record.getPayNo(), GatewayResult.valueOf(result));
    return refresh(orderId, buyerId);
}
```

- [ ] **Step 5: Implement successful payment in one transaction**

```java
if (orderMapper.transition(id, currentStatus, PAID, version) != 1) {
    return resultFromReload(id);
}
if (userMapper.settleDepositAndTail(buyerId, depositAmount, payableAmount) != 1) {
    throw new BizException(ErrorCode.BALANCE_INSUFFICIENT);
}
depositSettlementService.offsetWinner(order.getId());
paymentRecordMapper.markSuccess(payNo, now);
fundFlowMapper.insert(paymentFlow(order, payNo));
```

`settleDepositAndTail` atomically checks both available tail balance and frozen deposit:

```sql
UPDATE users
SET balance = balance - #{payableAmount},
    frozen_balance = frozen_balance - #{depositAmount}
WHERE id = #{userId}
  AND balance >= #{payableAmount}
  AND frozen_balance >= #{depositAmount};
```

- [ ] **Step 6: Implement deadline and protection processing**

At the 15-minute deadline:

```text
WAIT_PAY + no processing payment -> CLOSED + FORFEITED
PAYING or processing record       -> PAY_CONFIRMING + confirm ZSet
```

At the 3-minute protection end:

```text
gateway SUCCESS    -> PAID + OFFSET
gateway FAILED     -> CLOSED + FORFEITED
gateway PROCESSING -> CLOSED + FORFEITED
```

On a success result after `CLOSED`, set payment `SUCCESS_LATE`, transition the order through `REFUNDING` to `REFUNDED`, and write paired `PAYMENT` and `REFUND` ledger entries for the late tail. The simulated gateway has not changed the internal user balance while processing, so the late-refund path leaves the internal balance unchanged and cannot enrich the user. The already-forfeited guarantee remains forfeited.

- [ ] **Step 7: Add payment API**

```java
@PostMapping("/order/{id}/pay")
public Result<PaymentResultVO> pay(@PathVariable Long id,
                                   @RequestBody(required = false) PaymentRequest request,
                                   HttpServletRequest servletRequest)

@GetMapping("/order/{id}/payment-status")
public Result<PaymentResultVO> paymentStatus(@PathVariable Long id,
                                             HttpServletRequest request)

@PostMapping("/order/{id}/payment-simulation-result")
public Result<PaymentResultVO> simulatePaymentResult(@PathVariable Long id,
                                                     @RequestParam String result,
                                                     HttpServletRequest request)
```

- [ ] **Step 8: Add Redis ZSet scheduler and DB fallback**

Process:

```text
order:pay:timeout:zset  -> handleDeadline
order:pay:confirm:zset  -> handleProtectionEnd
```

Every minute, query at most 100 MySQL orders whose deadline/protection time has passed and whose status remains actionable. Route them through the same service methods.

Configure the fixed approved values:

```yaml
auction:
  payment:
    deadline-minutes: 15
    protection-minutes: 3
    simulation-control-enabled: true
    scheduler-batch-size: 100
```

Deployment documentation must instruct operators to set `simulation-control-enabled: false` outside the demo environment.

- [ ] **Step 9: Run payment tests**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=PaymentServiceImplTest,PaymentTimeoutSchedulerTest test
```

Expected: normal payment, duplicate click, processing protection, CAS loser, timeout forfeiture, and late refund tests pass.

- [ ] **Step 10: Commit Task 6 only**

```powershell
git add -- server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/PaymentRecordMapper.java server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/OrderMapper.java server/dy-dao/src/main/java/com/dy/liveauction/dao/mapper/UserMapper.java server/dy-service/src/main/java/com/dy/liveauction/service/payment server/dy-api/src/main/java/com/dy/liveauction/api/controller/AuctionUserController.java server/dy-api/src/main/resources/application.yml server/dy-service/src/test/java/com/dy/liveauction/service/payment
git diff --cached --check
git commit -m "feat: add protected simulated payment flow"
```

### Task 7: Startup Recovery, Preheat Reconciliation, and Operational Configuration

**Files:**
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/redis/AuctionRedisRecovery.java`
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/impl/AuctionServiceImpl.java`
- Modify: `server/dy-api/src/main/resources/application.yml`
- Modify: `docs/deploy/docker-compose.yml`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/redis/AuctionRedisRecoveryTest.java`

**Interfaces:**
- Consumes: active/pending MySQL auctions and frozen registrations.
- Produces: startup repair that never overwrites an existing live state key.

- [ ] **Step 1: Write failing recovery tests**

```java
@Test
void restoresMissingActiveStateWithRegistrants() {
    when(redis.hasState(7L)).thenReturn(false);
    when(itemMapper.selectOpenAuctions()).thenReturn(List.of(activeItem()));
    when(registrations.listFrozenUserIds(7L)).thenReturn(List.of(9L, 10L));
    recovery.run();
    verify(redis).initializeAuction(activeItem(), List.of(9L, 10L));
}

@Test
void doesNotOverwriteExistingLiveState() {
    when(redis.hasState(7L)).thenReturn(true);
    when(itemMapper.selectOpenAuctions()).thenReturn(List.of(activeItem()));
    recovery.run();
    verify(redis, never()).initializeAuction(any(), any());
}
```

- [ ] **Step 2: Run tests and verify failure**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=AuctionRedisRecoveryTest test
```

Expected: compilation fails because recovery does not exist.

- [ ] **Step 3: Implement startup recovery**

Implement `ApplicationRunner`:

```java
for (AuctionItem item : auctionItemMapper.selectOpenAuctions()) {
    if (!redisBidAdjudicator.hasState(item.getId())) {
        redisBidAdjudicator.initializeAuction(
                item, registrationService.listFrozenUserIds(item.getId()));
    }
}
```

Log recovered item count, registration count, pending Stream count, and DLQ length. Do not include user balances or credentials in logs.

- [ ] **Step 4: Configure Redis persistence for local deployment**

Add to the Redis service in `docs/deploy/docker-compose.yml`:

```yaml
command: redis-server --appendonly yes --appendfsync everysec
volumes:
  - redis-data:/data
```

Add named volume `redis-data`.

- [ ] **Step 5: Run recovery tests and backend package**

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dtest=AuctionRedisRecoveryTest test
mvn -f server/pom.xml -DskipTests package
```

Expected: recovery tests pass and all modules package.

- [ ] **Step 6: Commit Task 7 only**

```powershell
git add -- server/dy-service/src/main/java/com/dy/liveauction/service/auction/redis/AuctionRedisRecovery.java server/dy-service/src/main/java/com/dy/liveauction/service/auction/impl/AuctionServiceImpl.java server/dy-api/src/main/resources/application.yml docs/deploy/docker-compose.yml server/dy-service/src/test/java/com/dy/liveauction/service/auction/redis/AuctionRedisRecoveryTest.java
git diff --cached --check
git commit -m "feat: recover live auction redis state"
```

### Task 8: User Frontend Registration and Live Bidding Experience

**Files:**
- Modify: `frontend-user/package.json`
- Modify: `frontend-user/package-lock.json`
- Modify: `frontend-user/src/api/business.ts`
- Modify: `frontend-user/src/types.ts`
- Create: `frontend-user/src/features/auction/model.ts`
- Create: `frontend-user/src/features/auction/model.test.ts`
- Modify: `frontend-user/src/pages/RoomDetail/index.tsx`

**Interfaces:**
- Consumes: registration endpoints, enriched `AuctionDetailVO`, and JSON bid API.
- Produces: stable client `requestId` reused for retries.

- [ ] **Step 1: Add Vitest and write failing view-model tests**

Add scripts and dev dependency:

```json
"test": "vitest run"
```

```ts
import { describe, expect, it } from 'vitest'
import { auctionAction, calculateDeposit } from './model'

describe('auction view model', () => {
  it('shows an 80 yuan deposit for an 800 yuan start price', () => {
    expect(calculateDeposit(800, 0.1)).toBe(80)
  })

  it('requires registration while pending', () => {
    expect(auctionAction({ status: 1, registered: false })).toEqual({
      label: '支付 ¥80 保证金并报名',
      action: 'register',
      disabled: false,
    })
  })

  it('blocks an unregistered user after bidding starts', () => {
    expect(auctionAction({ status: 2, registered: false }).disabled).toBe(true)
  })
})
```

- [ ] **Step 2: Run tests and verify failure**

```powershell
npm --prefix frontend-user test -- --run src/features/auction/model.test.ts
```

Expected: module resolution fails because `model.ts` does not exist.

- [ ] **Step 3: Implement API and types**

```ts
register: (id: number) => api.post(`/auction/${id}/register`),
registration: (id: number) => api.get(`/auction/${id}/registration`),
bid: (id: number, amount: number, requestId: string) =>
  api.post(`/auction/${id}/bid`, { amount, requestId }),
```

Extend `AuctionItem` with:

```ts
depositRate: number
depositAmount: number
registrationCount: number
registered: boolean
registrationStatus: number | null
redisVersion: number
```

- [ ] **Step 4: Implement the pending registration card**

In `RoomDetail`, show:

```text
报名中
起拍价
保证金 = 起拍价 × 10%
报名人数
未中标退回 / 中标抵扣 / 超时罚没
```

The primary button calls `auctionApi.register`. On success, update local item state to `registered=true` and show `"已报名 · ¥xx 保证金冻结中"`.

- [ ] **Step 5: Update the live bid control**

Disable bidding when `registered=false`. Generate one UUID per click:

```ts
const requestId = crypto.randomUUID()
await auctionApi.bid(item.id, amount, requestId)
```

If Axios retries the same click, reuse the stored request ID until the request resolves. On success, apply the returned price, bid count, and end time immediately; WebSocket remains the cross-client update channel.

- [ ] **Step 6: Run tests, lint, and build**

```powershell
npm --prefix frontend-user test
npm --prefix frontend-user run lint
npm --prefix frontend-user run build
```

Expected: view-model tests pass and the user frontend builds.

- [ ] **Step 7: Commit Task 8 only**

```powershell
git add -- frontend-user/package.json frontend-user/package-lock.json frontend-user/src/api/business.ts frontend-user/src/types.ts frontend-user/src/features/auction frontend-user/src/pages/RoomDetail/index.tsx
git diff --cached --check
git commit -m "feat: add user auction registration experience"
```

### Task 9: User Payment UI and Admin Auction Controls

**Files:**
- Create: `frontend-user/src/features/order/model.ts`
- Create: `frontend-user/src/features/order/model.test.ts`
- Modify: `frontend-user/src/pages/Orders/index.tsx`
- Modify: `frontend-user/src/api/business.ts`
- Modify: `frontend-user/src/types.ts`
- Modify: `frontend-admin/package.json`
- Modify: `frontend-admin/package-lock.json`
- Create: `frontend-admin/src/features/auction/model.ts`
- Create: `frontend-admin/src/features/auction/model.test.ts`
- Modify: `frontend-admin/src/types.ts`
- Modify: `frontend-admin/src/pages/Auction/Create.tsx`
- Modify: `frontend-admin/src/pages/Auction/Edit.tsx`
- Modify: `frontend-admin/src/pages/Auction/List.tsx`
- Modify: `frontend-admin/src/pages/Auction/Detail.tsx`
- Modify: `frontend-admin/src/pages/Order/index.tsx`

**Interfaces:**
- Consumes: payment status API and admin registration summary fields.
- Produces: countdown/status display for every payment state and rule-lock UI.

- [ ] **Step 1: Write failing user order view-model tests**

Add `"test": "vitest run"` and the same Vitest dev dependency used by the user frontend to `frontend-admin/package.json`, then update its lockfile before writing the admin test in Step 2.

```ts
describe('order view model', () => {
  it('shows the deposit offset and remaining tail', () => {
    expect(paymentBreakdown({ finalPrice: 1260, depositAmount: 80, payableAmount: 1180 }))
      .toEqual({ finalPrice: 1260, depositOffset: 80, payable: 1180 })
  })

  it('disables duplicate payment during confirmation', () => {
    expect(orderAction(5)).toEqual({
      label: '支付确认中',
      disabled: true,
      canRefresh: true,
    })
  })
})
```

- [ ] **Step 2: Write failing admin rule-lock tests**

```ts
describe('admin auction rules', () => {
  it('locks bidding rules after the first registration', () => {
    expect(canEditRules({ registrationCount: 1, status: 1 })).toBe(false)
  })

  it('requires confirmation but allows zero-registration start', () => {
    expect(startWarning(0)).toContain('暂无用户报名')
  })
})
```

- [ ] **Step 3: Run tests and verify failure**

```powershell
npm --prefix frontend-user test -- --run src/features/order/model.test.ts
npm --prefix frontend-admin test -- --run src/features/auction/model.test.ts
```

Expected: both missing model modules fail.

- [ ] **Step 4: Implement the user payment page**

Display:

```text
成交价
保证金抵扣
应付尾款
支付截止倒计时
WAIT_PAY / PAYING / PAY_CONFIRMING / PAID / CLOSED / REFUNDING / REFUNDED
```

Actions:

```text
WAIT_PAY        -> 模拟支付
PAYING          -> disable pay, allow refresh
PAY_CONFIRMING  -> show 1–3 minute confirmation copy, allow refresh
PAID            -> success state
CLOSED          -> explain guarantee forfeiture
REFUNDING       -> late payment refund in progress
REFUNDED        -> refunded
```

Do not display “支付失败” during `PAYING` or `PAY_CONFIRMING`.

- [ ] **Step 5: Implement admin deposit and registration controls**

- Creation/edit forms show a live read-only `startPrice × 10%` preview.
- Edit form disables rule fields when `registrationCount > 0`.
- List and detail pages show registration count and frozen total.
- Start action opens a confirmation modal. With zero registrations, use warning styling and text but keep the confirm button enabled.
- Order list shows payment deadline, current status, deposit amount, payable amount, and close/refund result.

Use the shared view-model decisions directly:

```tsx
const rulesLocked = !canEditRules(item)
<InputNumber disabled={rulesLocked} value={item.startPrice} />
<Statistic title="报名人数" value={item.registrationCount} suffix="人" />
<Statistic title="冻结保证金" value={item.frozenDepositTotal} prefix="¥" />

Modal.confirm({
  title: item.registrationCount === 0 ? '暂无用户报名，仍要开始吗？' : '确认开始竞拍？',
  content: '开始后报名立即关闭，并重建 Redis 实时状态。',
  onOk: () => auctionApi.start(item.id),
})
```

- [ ] **Step 6: Run both frontend suites**

```powershell
npm --prefix frontend-user test
npm --prefix frontend-user run lint
npm --prefix frontend-user run build
npm --prefix frontend-admin test
npm --prefix frontend-admin run lint
npm --prefix frontend-admin run build
```

Expected: both test suites, linters, and production builds pass.

- [ ] **Step 7: Commit Task 9 only**

```powershell
git add -- frontend-user/src/features/order frontend-user/src/pages/Orders/index.tsx frontend-user/src/api/business.ts frontend-user/src/types.ts frontend-admin/package.json frontend-admin/package-lock.json frontend-admin/src/features/auction frontend-admin/src/types.ts frontend-admin/src/pages/Auction frontend-admin/src/pages/Order/index.tsx
git diff --cached --check
git commit -m "feat: add protected payment and admin auction ui"
```

### Task 10: Integration Coverage, Documentation, and Final Verification

**Files:**
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/redis/RedisBidAdjudicatorIT.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/payment/PaymentRaceIT.java`
- Modify: `README.md`
- Create: `docs/auction-registration-payment-test-checklist.md`
- Modify: `docs/superpowers/specs/2026-07-26-auction-registration-payment-design.md`
- Modify: `docs/superpowers/plans/2026-07-26-auction-registration-payment.md`

**Interfaces:**
- Verifies the full contract; produces no new production API.

- [ ] **Step 1: Add opt-in Redis integration coverage**

Guard the test with:

```java
@EnabledIfSystemProperty(named = "redis.it", matches = "true")
```

Against an isolated Redis database or Testcontainers Redis, verify:

```text
unregistered bid rejected
registered bid accepted
same requestId produces one Stream entry
50 concurrent bids preserve monotonic price/version
close script rejects later bids
```

- [ ] **Step 2: Add payment race integration coverage**

Run payment success and protection-end close from two executor threads with a barrier. Assert:

```java
assertThat(reloaded.getStatus()).isIn(PAID.getCode(), CLOSED.getCode());
assertThat(fundFlowsForOrder(orderId))
        .extracting(FundFlow::getType)
        .doesNotContainSequence(DEPOSIT_OFFSET.getCode(), DEPOSIT_FORFEIT.getCode());
assertThat(countTerminalDepositFlows(orderId)).isEqualTo(1);
```

- [ ] **Step 3: Run complete backend verification**

```powershell
mvn -f server/pom.xml test
mvn -f server/pom.xml package
```

If Docker or an isolated Redis is available:

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false -Dredis.it=true -Dtest=RedisBidAdjudicatorIT test
```

Expected: unit/integration tests pass. If the opt-in Redis test cannot run because Docker/Redis is unavailable, record that exact environmental limitation without marking it passed.

- [ ] **Step 4: Run complete frontend verification**

```powershell
npm --prefix frontend-user test
npm --prefix frontend-user run lint
npm --prefix frontend-user run build
npm --prefix frontend-admin test
npm --prefix frontend-admin run lint
npm --prefix frontend-admin run build
```

Expected: all commands exit zero.

- [ ] **Step 5: Update operator and API documentation**

Document:

```text
migration execution order
Redis AOF requirement
Stream group, pending recovery, and DLQ inspection
registration endpoints
JSON bid request with requestId
simulated payment modes
15-minute deadline and 3-minute protection
manual API acceptance sequence
```

Update the design spec's implementation-status section with the actual tests executed and any environment-limited test.

- [ ] **Step 6: Verify the final diff excludes user artifacts and build outputs**

```powershell
git status --short
git diff --check
git diff --name-only codex/redis-lua-bid-adjudication...HEAD
```

Confirm no `.class`, `target/`, `.idea/`, media, temporary Word files, `.superpowers/`, or unrelated user documents are staged.

- [ ] **Step 7: Commit final tests and documentation**

```powershell
git add -- server/dy-service/src/test/java/com/dy/liveauction/service/auction/redis/RedisBidAdjudicatorIT.java server/dy-service/src/test/java/com/dy/liveauction/service/payment/PaymentRaceIT.java README.md docs/auction-registration-payment-test-checklist.md docs/superpowers/specs/2026-07-26-auction-registration-payment-design.md docs/superpowers/plans/2026-07-26-auction-registration-payment.md
git diff --cached --check
git commit -m "test: verify auction registration and payment flow"
```

---

## Completion Criteria

- All ten tasks have passing task-local tests.
- Full backend `mvn test` and `mvn package` pass.
- Both frontends pass `npm test`, `npm run lint`, and `npm run build`.
- Optional Redis integration test is either passing or explicitly reported as environment-blocked.
- The final branch contains no unrelated user files or generated build outputs.
- Registration, Lua adjudication, Stream persistence, settlement, payment protection, and both frontend experiences match the approved design.

---

## Execution Status (2026-07-28)

| Task | Status | Commit / evidence |
|---|---|---|
| 1. Schema, domain, calculation | COMPLETE | `e015af3`, `e8ce796`, `982eb75` |
| 2. Registration and deposit freeze | COMPLETE | `4dea676`, `b362d83` |
| 3. Redis preheat and Lua bid path | COMPLETE | `cc0d1ea`, `b4a7585` |
| 4. Stream persistence and DLQ | COMPLETE | `361f397`, `58b6cfe` |
| 5. Atomic close and deposit settlement | COMPLETE | `96198a3`, `72b2f6c`, `9c66c6d` |
| 6. Protected simulated payment | COMPLETE | `41e6e09` |
| 7. Redis recovery and AOF | COMPLETE | `c652e16` |
| 8. User registration/bidding UI | COMPLETE | `9a111f9` |
| 9. Payment/admin UI | COMPLETE | `b408af0` |
| 10. Integration contracts and docs | COMPLETE | `PaymentRaceIT`, opt-in `RedisBidAdjudicatorIT`, README and acceptance checklist in this commit |

### Fresh final-task verification

- Explicit `PaymentRaceIT`: 1 passed, 0 failed/errors/skipped; the test performs 25 two-thread races through the real payment and deposit-settlement services and asserts exactly one real terminal deposit ledger type.
- Default backend test and package gates: 126 service + 2 API tests passed in each command.
- User frontend: 26 tests passed; lint and build passed.
- Admin frontend: 7 tests passed; lint and build passed.
- `RedisBidAdjudicatorIT`: compiled and default-skipped as designed; its concurrent case reads the real Stream in ID order and checks all 50 versions, amounts, and unique request IDs. Real execution is environment-blocked because Docker/Redis and an isolated external Redis database are unavailable.
- Real MySQL transaction/migration execution remains environment-blocked because no approved isolated database exists.
- Interactive browser visual QA remains unavailable; automated frontend gates passed. The admin frozen-deposit aggregate is intentionally labelled as an estimate because the backend has no `frozenDepositTotal` field.

### Plan deviations recorded

- The proposed source-text Lua contract test was not implemented because it would only test source text. Behavioral Java boundary tests plus the opt-in real Redis test cover the contract instead.
- `PaymentRaceIT` is explicitly a service concurrency contract with an atomic in-memory mapper boundary; it does not claim to prove actual MySQL transaction isolation.
- PowerShell blocked `npm.ps1` under the machine execution policy, so the identical npm CLI was executed through `npm.cmd`; no policy was changed.
