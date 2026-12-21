# Order Tracking System

A backend order-tracking API built with **Java, Spring Boot, PostgreSQL, Redis, Kafka and Docker**. Orders are stored in PostgreSQL, frequently read order details are cached in Redis, and every order status change is published as a Kafka event so other services (for example, notifications) can react asynchronously.

## Sign in and roles

Open / to create a customer account. Customer accounts only see their own orders and can cancel while PLACED. The reserved admin login can manage all orders, including legacy orders without an owner. Supply ADMIN_PASSWORD (16–72 ASCII characters) privately to the Java process. Render generates this secret and JWT_SECRET. Never put their values in Git. Without ADMIN_PASSWORD admin login is disabled. Without JWT_SECRET tokens expire on restart. Bearer tokens expire in 30 minutes and the browser forgets them on refresh.

POST JSON with username and password to /api/auth/signup or /api/auth/login. Include Authorization: Bearer <token> for the order API. Swagger requires an admin bearer token. The HTML dashboard is the simplest way to try it. Use fictional demo details only.

## Cloud integrations

Render uses PostgreSQL and private Key Value for Redis caching. APP_DATABASE_ONLY=true suppresses Kafka publishing. Set CACHE_ENABLED=false to bypass Redis. For a configured Kafka service set APP_DATABASE_ONLY=false, SPRING_KAFKA_LISTENER_AUTO_STARTUP=true and KAFKA_BOOTSTRAP_SERVERS with the broker's Spring Kafka TLS/SASL settings via private environment variables. Never use plaintext transport to public brokers. The Kafka consumer logs events.

Optional operator email alerts use HTTPS after successful commits. Set RESEND_API_KEY, ALERT_FROM (verified sender) and ALERT_TO (approved operator mailbox) privately. Omit any one to disable alerts. These are best effort, without a durable retry queue.

For Docker Compose, pass the same private variables into the app container via a local override. The unit and H2 integration suite runs with mvn test. The Docker build skips tests. The suite exercises account isolation, bearer authentication and all 36 order state pairs.

## Architecture

```text
Client
  |
  v
Spring Boot REST API ----> PostgreSQL (source of truth for orders)
  |   \
  |    ----> Redis (cache for order lookups, 10-minute TTL)
  |
  ----> Kafka topic "order-events" ----> Event consumer (notifications)
```

### Why each technology?
- **PostgreSQL** keeps order data safe and consistent.
- **Redis** makes repeated order-status lookups fast and reduces database load. If Redis is unavailable, the API falls back to PostgreSQL.
- **Kafka** decouples order updates from downstream work such as sending notifications, so a slow notification service never blocks the API.
- **Docker Compose** runs the app, database, cache and Kafka together with one command.

## API endpoints

| Method | Endpoint | Description |
|---|---|---|
| POST | `/api/orders` | Place a new order |
| GET | `/api/orders/{id}` | Get one order (Redis cache first, then PostgreSQL) |
| GET | `/api/orders` | List orders, optionally `?status=SHIPPED` |
| PATCH | `/api/orders/{id}/status` | Update an order's status |

Order statuses: `PLACED`, `CONFIRMED`, `SHIPPED`, `OUT_FOR_DELIVERY`, `DELIVERED`, `CANCELLED`.

With an admin bearer token, interactive API documentation (Swagger UI) is available at `http://localhost:8080/swagger-ui.html` when the app is running.

## Run with Docker (recommended)

```bash
docker compose up --build
```

This starts PostgreSQL, Redis, Kafka and the API on `http://localhost:8080`.

## Try it (add your bearer header to each request)

```bash
# Place an order
curl -H "Authorization: Bearer $TOKEN" -X POST http://localhost:8080/api/orders \
  -H "Content-Type: application/json" \
  -d '{"customerName":"Kartik","productName":"Headphones","quantity":1,"totalAmount":2999.00}'

# Track it
curl -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/orders/1

# Update its status
curl -H "Authorization: Bearer $TOKEN" -X PATCH http://localhost:8080/api/orders/1/status \
  -H "Content-Type: application/json" \
  -d '{"status":"SHIPPED"}'
```

## Run locally without Docker for the app

Start only the infrastructure, then run the app with Maven (Java 17+):

```bash
docker compose up postgres redis kafka
mvn spring-boot:run
```

## Tests

```bash
mvn test
```

## Project structure

```text
src/main/java/com/kartik/ordertracking/
  controller/   REST endpoints
  service/      Business logic, Redis caching, event publishing
  repository/   Spring Data JPA repository
  model/        Order entity and status enum
  dto/          Request/response records with validation
  event/        Kafka producer and consumer
  exception/    Error handling
```

## Roadmap

- [x] JWT authentication and user accounts
- [x] Client-side pagination and filtering for the order list
- [ ] Notification service consuming Kafka events
- [ ] Integration tests with Testcontainers
