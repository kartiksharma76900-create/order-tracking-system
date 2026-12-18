# Order Tracking System

A backend order-tracking API built with **Java, Spring Boot, PostgreSQL, Redis, Kafka and Docker**. Orders are stored in PostgreSQL, frequently read order details are cached in Redis, and every order status change is published as a Kafka event so other services (for example, notifications) can react asynchronously.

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

Interactive API documentation (Swagger UI) is available at `http://localhost:8080/swagger-ui.html` when the app is running.

## Run with Docker (recommended)

```bash
docker compose up --build
```

This starts PostgreSQL, Redis, Kafka and the API on `http://localhost:8080`.

## Try it

```bash
# Place an order
curl -X POST http://localhost:8080/api/orders \
  -H "Content-Type: application/json" \
  -d '{"customerName":"Kartik","productName":"Headphones","quantity":1,"totalAmount":2999.00}'

# Track it
curl http://localhost:8080/api/orders/1

# Update its status
curl -X PATCH http://localhost:8080/api/orders/1/status \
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

- [ ] JWT authentication and user accounts
- [ ] Pagination and filtering for the order list
- [ ] Notification service consuming Kafka events
- [ ] Integration tests with Testcontainers
