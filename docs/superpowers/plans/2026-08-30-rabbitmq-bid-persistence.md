# RabbitMQ Bid Persistence Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace Redis Stream bid persistence with a RabbitMQ pipeline that has confirmed persistent publishing, manual ACK, delayed retry, and a dead-letter queue without creating a Redis-to-RabbitMQ loss window.

**Architecture:** Redis Lua writes accepted bid state and a Redis outbox record atomically. A lease-based relay publishes persistent messages to a durable RabbitMQ topology and removes outbox entries only after correlated publisher confirmation. A manual-ACK listener persists idempotently and transfers failed deliveries through confirmed retry and DLQ publishes.

**Tech Stack:** Java 17, Spring Boot 2.7.18, Spring AMQP, Redisson 3.23.5, JUnit 5, Mockito, AssertJ

**Spec:** `docs/superpowers/specs/2026-08-30-rabbitmq-bid-persistence-design.md`

## Global Constraints

- Redis Lua remains the only live bid adjudicator.
- RabbitMQ endpoint is `124.222.245.166:5672`, user `admin`, vhost `/`; password comes from `RABBITMQ_PASSWORD`.
- Exchanges and queues are durable and messages use persistent delivery mode.
- Publisher success requires correlated ACK and no mandatory return.
- Consumer processing is at-least-once and ACK occurs only after persistence and sold-auction settlement succeed.
- Total delivery limit is five; unrecoverable or exhausted messages go to `auction.bid.dlq`.
- Existing uncommitted user changes must be preserved; this execution does not create broad commits.

---

### Task 1: Message contract and RabbitMQ topology

**Files:**
- Modify: `server/dy-service/pom.xml`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/mq/BidAcceptedMessage.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/mq/BidRabbitTopology.java`
- Test: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/mq/BidAcceptedMessageTest.java`
- Test: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/mq/BidRabbitTopologyTest.java`

**Interfaces:**
- Produces: `BidAcceptedMessage.fromPayload(String)` and `toPayload()`; bean names and routing constants in `BidRabbitTopology`.

- [ ] Write contract tests proving exact fields, cents/millis conversion, schema rejection, and `occurredAtMs`-based `bidTime`.
- [ ] Run `mvn -f server/pom.xml -pl dy-service -am -Dtest=BidAcceptedMessageTest test` and observe missing-type failure.
- [ ] Add Spring AMQP and implement the immutable JSON message contract.
- [ ] Write topology tests asserting durable exchanges/queues, retry TTL/DLX arguments, and final DLQ binding.
- [ ] Run both tests and make them pass.

### Task 2: Confirmed persistent publisher

**Files:**
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/mq/ConfirmedRabbitPublisher.java`
- Test: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/mq/ConfirmedRabbitPublisherTest.java`

**Interfaces:**
- Consumes: `RabbitTemplate`, exchange, routing key, payload, headers.
- Produces: `void publish(String exchange, String routingKey, BidAcceptedMessage message, Map<String,Object> headers)`; throws on NACK, return, timeout, or I/O failure.

- [ ] Write failing tests for persistent delivery mode, correlation ID, ACK, NACK, returned message, and timeout.
- [ ] Run the publisher test and observe the missing-type failure.
- [ ] Implement mandatory correlated publishing with a bounded confirm timeout.
- [ ] Run the publisher tests and the Task 1 tests.

### Task 3: Atomic Redis outbox and relay

**Files:**
- Modify: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/redis/RedisBidAdjudicator.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/mq/RedisBidOutbox.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/mq/BidOutboxRelay.java`
- Modify/Test: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/redis/RedisBidAdjudicatorTest.java`
- Create: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/mq/BidOutboxRelayTest.java`

**Interfaces:**
- Produces: `RedisBidOutbox.claim(...)`, `confirm(eventId, token)`, and `release(eventId, token, nextAttemptMs)`.
- Consumes: confirmed publisher from Task 2.

- [ ] Change Lua contract tests to require one outbox payload/index write and no Stream `XADD`.
- [ ] Run the Redis adjudicator test and observe the contract failure.
- [ ] Replace `XADD` with atomic `cjson.encode` payload plus outbox hash/ZSET writes.
- [ ] Write failing relay tests for ACK deletion, failed-publish retention, and expired-lease recovery.
- [ ] Implement claim/confirm/release Lua operations and the scheduled relay.
- [ ] Run Redis and relay unit tests.

### Task 4: Manual-ACK consumer, retry, and DLQ

**Files:**
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/mq/BidRabbitConsumer.java`
- Create: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/mq/BidFailureRouter.java`
- Test: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/mq/BidRabbitConsumerTest.java`
- Test: `server/dy-service/src/test/java/com/dy/liveauction/service/auction/mq/BidFailureRouterTest.java`

**Interfaces:**
- Consumer entry: `onMessage(Message message, Channel channel, long deliveryTag)`.
- Failure router: confirmed republish followed by source ACK; on republish failure source NACKs with requeue.

- [ ] Write failing tests proving persistence and sold settlement precede ACK.
- [ ] Implement listener parsing and manual ACK.
- [ ] Write failing tests for retry tiers, retry headers, fifth-failure DLQ, invalid-contract DLQ, and republish-failure requeue.
- [ ] Implement confirmed retry/DLQ transfer.
- [ ] Run all MQ consumer tests.

### Task 5: Runtime configuration and compatibility cleanup

**Files:**
- Modify: `server/dy-api/src/main/resources/application.yml`
- Modify: `server/dy-api/src/main/resources/application-example.yml`
- Modify: `deploy/compose.perf.yml`
- Modify: `README.md`
- Delete: `server/dy-service/src/main/java/com/dy/liveauction/service/auction/stream/BidStreamConsumer.java`

**Interfaces:**
- Produces: Spring properties for broker connection, confirms, manual ACK, relay lease/polling, retry delays, and transport selection.

- [ ] Add environment-backed RabbitMQ configuration without committing the password.
- [ ] Remove the old Stream consumer after documenting that the previous release must drain its PEL before cutover.
- [ ] Update deployment environment wiring and operational documentation.
- [ ] Run configuration context and service tests.

### Task 6: Verification and review

**Files:**
- Verify all changed production and test files.

**Interfaces:**
- Produces: build/test evidence and a requirements-to-code audit.

- [ ] Run targeted MQ, Redis adjudicator, persistence, and settlement tests.
- [ ] Run `mvn -f server/pom.xml test`.
- [ ] Run `mvn -f server/pom.xml verify -DskipTests` to verify packaging.
- [ ] Inspect `git diff --check` and the scoped diff for secrets, accidental generated files, Stream runtime references, ACK-before-commit, and outbox deletion-before-confirm.
- [ ] Report any environment-blocked RabbitMQ integration test separately; never mark it passed without execution evidence.
