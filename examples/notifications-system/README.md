# Notifications system

A small microservice system: an **orders** service publishes events, and a **notifications** service (run as many instances) stores them in PostgreSQL and streams them to browsers as server-sent events.

- A user **subscribes to a topic** (`POST /notifications/subscriptions`). When an event for that topic happens, every subscriber gets it, on whichever instance their browser is connected to.
- A **targeted** message goes to one user (`POST /orders/users/{userId}/messages` on the orders service). It does not need a subscription.
- A user who is **not connected** has the notification stored, and gets it when they reconnect (`Last-Event-ID`).

```
orders service ──NATS "notifications.events"──► notifications instance A ──SSE──► browsers
                         (every instance gets every event)   notifications instance B ──SSE──► browsers
                                                                     │
                                                                PostgreSQL: subscriptions, notifications
```

## Why it works across instances

- **Live delivery** is per instance. The NATS subscription has no queue group, so every instance receives every event. An instance wakes only the open streams of the event's recipients.
- **Storage** is idempotent. A notification has the key `eventId|userId` with a unique constraint, so when several instances store the same event only one row is written, and the rest reuse it.
- **Order.** Each stream reads its user's rows from PostgreSQL in id order, from its own cursor. Writes run under a PostgreSQL advisory lock, so a row with a higher id is never committed before a lower one. A stream therefore never skips a notification that was still being written.
- **Reconnects.** The `connected` event carries the stream's starting id. A browser that disconnects before its first notification resumes from that id, so nothing stored in between is lost.
- **No user lookup.** Nothing asks another service whether a user exists. A targeted message is stored under the user's id, whether or not that user has ever connected. There is no "user not found" failure.
- **Subscribing is idempotent**: subscribing twice, or from two instances at once, leaves one subscription.
- **Recipients are fixed once.** The first copy of an event to reach the database records its recipients. Later copies (each instance gets one) reuse them, so a subscription made in between does not change who gets the event.
- **Events are signed.** The broker has no credentials in this example, so the orders service signs each event with the service token (HMAC) and the notifications service drops any event whose signature does not match.
- **Topics are one path segment**: letters, digits, `.`, `_` and `-`. Anything else is refused with `400`, so every subscription can be removed.

## Run it

Needs Docker for the two dependencies. The ports are bound to `127.0.0.1` so they are not reachable from the network:

```sh
docker run -d --name kest-notify-pg -e POSTGRES_PASSWORD=kest -e POSTGRES_USER=kest -e POSTGRES_DB=kest -p 127.0.0.1:55440:5432 postgres:16-alpine
docker run -d --name kest-notify-nats -p 127.0.0.1:54240:4222 nats:2.10-alpine --user notify --pass notify
```

The broker takes a user and password: without them a connection is refused. The defaults are the development account `notify`/`notify`, set by `NATS_USER` and `NATS_PASSWORD`. That account is in this repository, so it stops an unauthenticated connection and nothing more. Give the broker a real account in production. The password is kept out of `NATS_URL`, so no log line built from the URL shows it.

Tables are created on start (`synchronize = true`), so this example is for development. Use migrations in production.

Both services need the same service token. Every request must send it in the `x-service-token` header; a request without a matching token gets `403`, and with `SERVICE_TOKEN` unset every request is refused. Pick any random value:

```sh
export SERVICE_TOKEN=$(openssl rand -hex 32)
```

```sh
./gradlew :examples:notifications-system:run                 # a notifications instance on PORT (default 8080)
PORT=8081 ./gradlew :examples:notifications-system:run       # a second instance
PORT=8082 ./gradlew :examples:notifications-system:run --args=orders   # the orders service
```

Environment: `SERVICE_TOKEN` (required), `HOST` (default `127.0.0.1`), `PORT` (default `8080`), `NATS_URL` (default `nats://localhost:54240`), `NATS_USER` and `NATS_PASSWORD` (default: the development account above), `PG_URL` (default `jdbc:postgresql://localhost:55440/kest`), `PG_USER`, `PG_PASSWORD`.

The services listen on `HOST`, which defaults to loopback. Set `HOST=0.0.0.0` only behind a gateway that terminates the public traffic.

## Try it

```sh
# alice subscribes (the gateway sets X-User-Id after authenticating her; it also holds the service token)
curl -X POST localhost:8080/notifications/subscriptions -H "x-service-token: $SERVICE_TOKEN" -H 'x-user-id: alice' -H 'content-type: application/json' -d '{"topic":"orders.shipped"}'

# alice's browser connects (EventSource cannot set headers, so a real gateway adds the token and X-User-Id)
curl -N -H "x-service-token: $SERVICE_TOKEN" -H 'x-user-id: alice' localhost:8081/notifications/stream

# an order ships: alice is told, on whichever instance she is connected to
curl -X POST -H "x-service-token: $SERVICE_TOKEN" localhost:8082/orders/42/ship            # the orders service, on PORT 8082

# a targeted message to one user
curl -X POST -H "x-service-token: $SERVICE_TOKEN" localhost:8082/orders/users/alice/messages -H 'content-type: application/json' -d '{"text":"Hi Alice"}'

# what alice missed while offline
curl -H "x-service-token: $SERVICE_TOKEN" -H 'x-user-id: alice' localhost:8080/notifications/history
```

## Test

```sh
./gradlew :examples:notifications-system:test
```

The tests start two notifications instances and an orders service against the containers above. They skip when PostgreSQL or NATS is not running. They set a fixed test token, so they need no `SERVICE_TOKEN`:

- a topic event reaches every subscriber, connected to either instance
- a targeted message reaches only its user, subscribed or not
- a user who is not connected gets the notification stored, and it is sent on connect
- a copy of an event handled before a subscription does not reach the new subscriber
- an event is trusted only with the signature the orders service made
- a topic with a slash is refused
- a tab that drops before any notification still gets what was stored while it was away
- notifications from several concurrent writers arrive in id order, none missing
- an event that arrives twice is stored once and sent once
- a new stream sends only what happens after it opens; a reconnect resumes after `Last-Event-ID`
- a message to a user nobody knows is accepted and stored
- a request without the service token is refused

## Production notes

- **Authentication.** Two layers. The service token (`x-service-token`) proves the caller is a trusted internal service, such as the gateway or the orders service; without it every request is refused. The gateway then sets `X-User-Id` for the user it authenticated. Clients must never be able to send either header. The example trusts `X-User-Id` once the token has been checked.
- **Secrets.** Load `SERVICE_TOKEN` from a secret store, rotate it, and never log it.
- **Durability.** NATS core does not keep messages: an event published while no notifications instance is listening is lost. Use JetStream, or switch to Kafka or RabbitMQ. The handlers are the same on every transport. Events published while the broker is restarting can also be lost: a shutdown drains what is queued, but core NATS gives the publisher no acknowledgement that a consumer has the message, and the example reproduces this loss intermittently.
- **Scale.** Writes are serialized by one advisory lock, so throughput is limited by a single transaction at a time. Each event wakes only the streams of its recipients, and each of those streams queries its own rows, so a broadcast to a topic with many subscribers costs one query per open stream.
- **Schema.** Replace `synchronize = true` with migrations.
