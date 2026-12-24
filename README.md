# Tomato Live backend (work in progress)

**Status: written but never compiled or run.**

## Verify this slice (Windows, no Docker)
Needs JDK 21, Maven, PostgreSQL, and a Redis 6.2+ compatible server (for GEOSEARCH).
Old native Windows Redis ports are too old; use Memurai, WSL or a managed Redis.

    createdb -U postgres tomato_live_test
    set DATABASE_URL=jdbc:postgresql://localhost:5432/tomato_live_test
    set DATABASE_PASSWORD=your-password
    mvn wrapper:wrapper
    mvnw.cmd clean test

The test truncates its tables: never point it at real data. Stop any running app first.

## Plan
1. **Dispatch core (this slice):** schema, rider locations, offers, accept, expiry, outbox relay, worker.
2. Auth, orders (state machine, idempotency, outbox insert with READY, releasing capacity on
   delivery or cancel), rider and offer endpoints.
3. Payment webhook, eval actors.
4. SSE tracking, ETA, AI support.
5. Full tests, load simulator, docs, deployment.

No HTTP endpoints exist yet.
