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

- **Live delivery** is per instance. The NATS subscription has no queue group, so every instance receives every event, and each pushes it to the streams it holds.
- **Storage** is idempotent. A notification has the key `eventId|userId` with a unique constraint, so when several instances store the same event only one row is written, and the rest reuse it.
- **No user lookup.** Nothing asks another service whether a user exists. A targeted message is stored under the user's id, whether or not that user has ever connected. There is no "user not found" failure.
- **Subscribing is idempotent**: subscribing twice, or from two instances at once, leaves one subscription.

## Run it

Needs Docker for the two dependencies:

```sh
docker run -d --name kest-notify-pg -e POSTGRES_PASSWORD=kest -e POSTGRES_USER=kest -e POSTGRES_DB=kest -p 55440:5432 postgres:16-alpine
docker run -d --name kest-notify-nats -p 54240:4222 nats:2.10-alpine
```

Tables are created on start (`synchronize = true`), so this example is for development. Use migrations in production.

```sh
./gradlew :examples:notifications-system:run                 # a notifications instance on PORT (default 8080)
PORT=8081 ./gradlew :examples:notifications-system:run       # a second instance
PORT=8082 ./gradlew :examples:notifications-system:run --args=orders   # the orders service
```

Environment: `PORT`, `NATS_URL` (default `nats://localhost:54240`), `PG_URL` (default `jdbc:postgresql://localhost:55440/kest`), `PG_USER`, `PG_PASSWORD`.

## Try it

```sh
# alice subscribes (the gateway sets X-User-Id after authenticating her)
curl -X POST localhost:8080/notifications/subscriptions -H 'x-user-id: alice' -H 'content-type: application/json' -d '{"topic":"orders.shipped"}'

# alice's browser connects (EventSource cannot set headers, so a real gateway sets X-User-Id from a cookie)
curl -N -H 'x-user-id: alice' localhost:8081/notifications/stream

# an order ships: alice is told, on whichever instance she is connected to
curl -X POST localhost:8082/orders/42/ship            # the orders service, on PORT 8082

# a targeted message to one user
curl -X POST localhost:8082/orders/users/alice/messages -H 'content-type: application/json' -d '{"text":"Hi Alice"}'

# what alice missed while offline
curl -H 'x-user-id: alice' localhost:8080/notifications/history
```

## Test

```sh
./gradlew :examples:notifications-system:test
```

The tests start two notifications instances and an orders service against the containers above:

- a topic event reaches every subscriber, connected to either instance
- a targeted message reaches only its user, subscribed or not
- a user who is not connected gets the notification stored, and it is sent on connect
- an event that arrives twice is stored once and sent once
- a message to a user nobody knows is accepted and stored

## Production notes

- **Authentication.** The gateway authenticates the caller and sets `X-User-Id`. Clients must not be able to set that header. The example trusts it.
- **Durability.** NATS core does not keep messages: an event published while no notifications instance is listening is lost. Use JetStream, or switch to Kafka or RabbitMQ. The handlers are the same on every transport.
- **Scale.** Each instance checks every event against its open streams with a linear scan. Keep that in mind for thousands of streams per instance.
- **Schema.** Replace `synchronize = true` with migrations.
