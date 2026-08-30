# RabbitMQ Bid Persistence Design

## Goal

Replace the Redis Stream bid-persistence transport with RabbitMQ while preserving Redis Lua as the only live-auction adjudicator and MySQL as the durable business store.

## Reliability boundary

The current Lua script changes the accepted bid state and appends the persistence event to Redis Stream atomically. Publishing to RabbitMQ after Lua returns would introduce a crash window in which the bid is accepted but no event is published. The replacement therefore uses a small Redis outbox written by the same Lua invocation as the adjudication state.

The outbox is not a second business queue. It is the cross-system handoff record between Redis and RabbitMQ. A relay claims records with a lease, publishes persistent RabbitMQ messages, and deletes a record only after a correlated publisher confirm ACK and no mandatory-return failure. A crash after broker acceptance but before outbox deletion may duplicate a message; downstream database uniqueness and version guards make that delivery idempotent.

## Event contract

Every accepted bid produces one `BidAcceptedMessage` with schema version `1` and these business fields: `eventId`, `requestId`, `itemId`, `roomId`, `itemName`, `userId`, `amountCents`, `oldPriceCents`, optional `oldBidderId`, `bidCount`, `actualEndTimeMs`, `delayed`, `sold`, `version`, and `occurredAtMs`.

`eventId` is `<itemId>:<requestId>`. `occurredAtMs` comes from the server timestamp already passed to the adjudication Lua script; consumer time and RabbitMQ timestamps must not define bid time.

## Redis outbox

All keys retain the `{auction}` hash tag so Lua remains Redis Cluster compatible:

- `auction:{auction}:bid:outbox:payloads`: hash from `eventId` to JSON payload.
- `auction:{auction}:bid:outbox:pending`: sorted set scored by next eligible publish time.
- `auction:{auction}:bid:outbox:leases`: sorted set scored by lease expiry.
- `auction:{auction}:bid:outbox:owners`: hash from `eventId` to lease token.

The bid Lua script writes the payload and pending index atomically with price, bidder, version, request-id result, and terminal state. Duplicate `requestId` calls do not create a second outbox record.

The relay periodically claims due records through Lua. Confirm ACK removes payload, lease, owner, and pending state only when the lease token still matches. Confirm NACK, returned messages, timeouts, and publish exceptions release the record back to pending with bounded backoff. Expired leases are recoverable after process death.

## RabbitMQ topology

All exchanges and queues are durable. All application messages are published with persistent delivery mode.

| Resource | Name | Purpose |
| --- | --- | --- |
| Direct exchange | `auction.bid.exchange` | Accepted bid traffic |
| Main queue | `auction.bid.persistence.queue` | Persistence consumers |
| Direct exchange | `auction.bid.retry.exchange` | Delayed retries |
| Retry queues | `auction.bid.retry.1s.queue`, `auction.bid.retry.5s.queue`, `auction.bid.retry.30s.queue`, `auction.bid.retry.120s.queue` | TTL queues dead-lettering back to the main exchange |
| Direct exchange | `auction.bid.dlx` | Terminal failures |
| Dead-letter queue | `auction.bid.dlq` | Operator inspection and replay |

Publisher confirms use correlated mode. Mandatory publishing and publisher returns detect unroutable messages. A publish is successful only when the correlation future is ACKed and the correlation has no returned message.

## Consumer semantics

The listener uses manual acknowledgement and a configurable prefetch. It validates the message, calls the existing transactional `BidPersistenceService`, and for a sold bid calls the existing idempotent settlement service. It ACKs only after all required work returns successfully.

Transient failures are republished to the configured retry tier with an incremented `x-retry-count`. The retry publish must itself receive a successful publisher confirm before the source delivery is ACKed. Failure to publish the retry causes `basicNack(requeue=true)` on the source. The fifth failed delivery is published to the DLX with diagnostic headers; after a confirmed DLX publish the source is ACKed. Invalid contracts go directly to the DLX. DLQ messages are never automatically consumed.

## Configuration and credentials

The runtime connects to `124.222.245.166:5672`, username `admin`, virtual host `/`. The password is supplied through `RABBITMQ_PASSWORD` and is not committed in plaintext. Spring AMQP settings enable correlated confirms, returns, mandatory publishing, manual ACK, and disable implicit requeue of rejected listener exceptions.

## Migration

A safe production cutover pauses bidding, drains the old Stream consumer group and PEL with the previous release, deploys the RabbitMQ release, verifies an accepted bid and a sold bid end to end, and resumes bidding. The new release no longer starts a Redis Stream consumer or writes new Stream entries.

## Verification

Unit tests cover event validation, topology durability, persistent delivery mode, correlated confirm outcomes, outbox claim/confirm/release, manual ACK ordering, confirmed retry transfer, final DLQ transfer, and requeue when republishing fails. The opt-in isolated Redis integration test proves accepted bids create exactly one outbox record and concurrent versions remain monotonic. A live RabbitMQ end-to-end check must use an approved isolated vhost because it declares durable topology and publishes messages; it is reported separately when the environment is unavailable.
