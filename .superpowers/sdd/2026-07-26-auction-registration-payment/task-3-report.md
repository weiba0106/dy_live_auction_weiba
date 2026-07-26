# Task 3 Report: Redis Preheat and Idempotent Bid Adjudication

## Status

Implemented Redis-only bid adjudication, registration gating, request idempotency,
atomic preheat, unified HTTP/WebSocket entry points, and active-read Redis overlay.

## RED

Command:

```powershell
mvn -f server/pom.xml -pl dy-service -am -DfailIfNoTests=false '-Dtest=RedisBidAdjudicatorTest,RedisBidServiceTest' test
```

The first valid RED run failed in `dy-service:testCompile` because
`BidResultVO` did not exist. This was the expected missing public contract. The
PowerShell form without quoting `-Dtest=...,...` was rejected by the shell before
Maven ran and is not counted as RED evidence.

During self-review, a second focused RED showed that an item name containing `|`
caused `Redis 出价裁决结果格式错误`. Java parsing was then limited to the first nine
separators so the item name remains intact.

## GREEN

Focused result:

```text
RedisBidServiceTest:      5 passed
RedisBidAdjudicatorTest:  4 passed
Total:                    9 passed, 0 failed, 0 errors
```

Full reactor command:

```powershell
mvn -f server/pom.xml -DfailIfNoTests=false test
```

Final full reactor result was 26 tests passed, 0 failures/errors, with `dy-api`
compiling successfully. The final focused suite passed 9/9.

## Lua Contract

- Bid adjudication uses exactly six keys in this order: state, ranking,
  registrants, global bid stream, global end ZSet, and per-item request results.
- The original per-item tag proposal conflicted with the required global
  Stream/ZSet under Redis Cluster. The corrected contract uses the constant hash
  tag `{auction}` for every key:
  `auction:{auction}:{itemId}:state|ranking|registrants|requests`,
  `auction:{auction}:bid:stream`, and `auction:{auction}:end:zset`.
- Request result lookup is the first decision after argument loading. A saved
  result returns `DUPLICATE` before registration validation or mutation.
- Registration membership is checked before status checks and every mutation.
- Accepted bids update state, ranking and the end ZSet where applicable, append
  `BID_ACCEPTED` to the Stream, and save the request result in one Lua execution.
- Amounts are passed as Java `long` cents and exposed as scale-2 `BigDecimal`.
- `OK` and `DUPLICATE` parse to the same accepted result; only the duplicate flag
  differs. `NOT_REGISTERED` maps to `未报名或报名已失效，无法出价`.

`RedisBidAdjudicatorTest` tests the Java/Redis boundary rather than grepping Lua
source: it verifies the six key/argument contract and observable parse/error
behavior while isolating only Redisson/RScript.

## Preheat Atomicity

`initializeAuction(item, registrantIds)` runs one initialization Lua script.
Within that script, state, registrants, and ranking are deleted and rebuilt
atomically. The state contains item/room/name/status, start/current/increment/max
price cents, bidder, count, end time, delay, and version. The shared end ZSet is
added only for active items and removed otherwise.

`createAuction` schedules an empty-registration preheat after commit.
`startAuction` captures all frozen registration user IDs and schedules the full
replacement after commit. Registration after-commit additions use the renamed
registrants set.

## Redis-only Request Path and No DB Fallback

`AuctionService.placeBid(itemId, userId, amount, requestId)` validates request ID,
rejects a disabled engine with HTTP-style business code 503, calls the
adjudicator, suppresses duplicate broadcasts, and returns `BidResultVO`.

The obsolete MySQL fallback, synchronous bid insert/invalidation/snapshot update,
full-bid fund freezing/releasing, and request-thread auto-close path were removed.
The service test observes that accepted, duplicate, disabled-engine, and Redis
failure branches do not interact with auction item, bid, or user mappers.

HTTP now accepts `BidRequest { amount, requestId }`; WebSocket reads the same two
fields and both call the same four-argument service method.

## Active Read Overlay

Active `getDetail`, authenticated detail, and `listByRoom` responses overlay
current price, current bidder ID, bid count, actual end time, status, and Redis
version from `RedisAuctionSnapshot`. Missing/unavailable snapshots fall back only
for read display to the MySQL snapshot; they are never used as a bid fallback.

## Environment Limitation

No real Redis execution environment was available, so the Lua script itself was
not executed against Redis in Task 3. The tests exercise the real Java boundary
with a mocked external Redisson/RScript client. Real Redis execution remains the
Task 10 opt-in integration step.

## Self-review

- Confirmed no `contains/indexOf` Lua source test or `RedisBidScriptContractTest`
  was created.
- Confirmed all six bid keys share `{auction}` and the global Stream remains
  consumable by a single Task 4 consumer.
- Confirmed request lookup precedes registration and mutation.
- Confirmed no three-argument bid entry point or MySQL bid fallback remains.
- Confirmed unrelated dirty files, generated `target/` files, `.gitignore`,
  `docs/init.sql`, and documentation files are excluded from staging.
- Expected Redis-failure test logs one error stack trace while asserting the 503
  mapping; it does not represent a test failure.
