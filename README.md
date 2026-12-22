# Parcel · Order Tracking System

[Open the live dashboard](https://parcel-kartik-769.onrender.com/) · [Run locally](#run-locally) · [API reference](#api-reference) · [Deployment](#deployment)

Parcel is a full-stack order tracker built with **Java 17, Spring Boot 3.3.5 and PostgreSQL**. Customers follow their own orders from placement to delivery. Administrators manage fulfillment across accounts. The server checks both order ownership and the requested status change on every update.

## Try the demo

1. Open the [dashboard](https://parcel-kartik-769.onrender.com/) and select **Create a customer account**. Use a fictional username and a unique demo password. The free host may take a moment to wake up.
2. Select **New order** and enter `Aditi`, `Wireless mouse`, quantity `2` and total `1298`. Enter the full amount in INR. Parcel does not calculate a unit price or process payments.
3. Select the new order to inspect its timeline. Cancel it while it is still **Placed**, or refresh the list after an administrator advances it.

The demo stores submitted orders and can trigger operator alerts. Use fictional data only. Delivery progress reflects manual updates. There is no GPS tracking.

## Dashboard

The screenshots use the repository's [HTML, CSS and JavaScript frontend](src/main/resources/static/index.html) with fictional local data.

### Customer view

Search by order ID, customer or product, filter by status and select a row to see its details. Pagination runs in the browser.

![Customer dashboard showing a placed wireless mouse order and its cancellation control](docs/screenshots/customer.png)

### Administrator view

The selected order is shipped. The next action moves it out for delivery.

![Admin dashboard showing all customers and the next action for a shipped order](docs/screenshots/admin.png)

## How an order travels through Parcel

Spring Boot serves the dashboard and REST API from one application. PostgreSQL holds the authoritative order records. The cache, event stream and email alerts serve separate purposes.

```mermaid
sequenceDiagram
    actor Customer
    participant UI as Dashboard
    participant API as Spring Security and Controller
    participant Service as OrderService
    participant DB as PostgreSQL
    participant Cache as Valkey
    participant Kafka as Kafka
    participant Mail as Resend
    Customer->>UI: Place order
    UI->>API: POST /api/orders with bearer token and JSON
    API->>API: Verify JWT and validate fields
    API->>Service: Create order for authenticated account
    Service->>DB: Save PLACED order via JPA
    DB-->>Service: Generated ID and successful commit
    opt Cache enabled
        Service->>Cache: Store order by ID for 10 minutes
    end
    opt Kafka enabled
        Service-)Kafka: Publish ORDER_PLACED to order-events
    end
    opt Operator alerts configured
        Service-)Mail: Request email after commit
    end
    Service-->>API: Order details
    API-->>UI: 201 Created
    UI-->>Customer: Show order ID and timeline
```

- **Ownership** comes from the authenticated username. Editing the customer name cannot transfer an order to another account.
- **Caching** speeds up administrator lookups by ID. Customer reads and order lists query PostgreSQL. A cache miss falls back to the database.
- **Events** use the order ID as the Kafka key. The consumer in `order-tracking-group` logs events. Resend alerts run separately after commit and go to the configured operator.
- **Reliability** depends on the database commit. Event and email delivery are best effort. There is no durable outbox. If a request times out, check the order list before resubmitting.

### Order lifecycle

```mermaid
stateDiagram-v2
    [*] --> PLACED
    PLACED --> CONFIRMED
    CONFIRMED --> SHIPPED
    SHIPPED --> OUT_FOR_DELIVERY
    OUT_FOR_DELIVERY --> DELIVERED
    PLACED --> CANCELLED
    CONFIRMED --> CANCELLED
    SHIPPED --> CANCELLED
    OUT_FOR_DELIVERY --> CANCELLED
```

Customers can cancel their own placed orders. Administrators can advance one step at a time or cancel any active order. Delivered and cancelled orders are final. Repeating the current status leaves the record unchanged.

## Run locally

Install Docker with Compose and start Docker. Cloud accounts are optional for local development.

```bash
git clone https://github.com/kartiksharma76900-create/order-tracking-system.git
cd order-tracking-system
docker compose up --build
```

Open [localhost:8080](http://localhost:8080/) and create a customer account. Compose starts the application, PostgreSQL, Redis and Kafka. Run `docker compose down` to stop the stack and keep the PostgreSQL volume.

### Local admin demo

For a two-role demo, use Java 17 and Maven with the infrastructure containers. Stop the Compose app first to free port 8080. In Bash or Zsh, enter a private 16–72 character ASCII password at the hidden prompt.

```bash
docker compose stop app
docker compose up -d postgres redis kafka
printf 'Local admin password: '
read -rs ADMIN_PASSWORD
echo
export ADMIN_PASSWORD
mvn spring-boot:run
```

Sign in as `admin` in a second browser window. Advance the customer's order, then refresh the customer dashboard. Admin login is disabled without a configured password. Clear the shell variable with `unset ADMIN_PASSWORD` after stopping the app.

## API reference

Sign up or sign in with JSON fields `username` and `password`. Usernames accept 3–32 letters, digits, dots, underscores or hyphens. Use 10–72 ASCII characters for customer demo passwords. Customer passwords are hashed with BCrypt.

Send `Authorization: Bearer <token>` on order requests. Tokens expire after 30 minutes. Reloading the dashboard clears its in-memory session.

| Method | Path | Purpose |
| --- | --- | --- |
| POST | `/api/auth/signup` | Register a customer |
| POST | `/api/auth/login` | Obtain a signed JWT |
| POST | `/api/orders` | Create an order with status `PLACED` |
| GET | `/api/orders?status=SHIPPED` | List visible orders, optionally filtered by status |
| GET | `/api/orders/{id}` | Read one visible order |
| PATCH | `/api/orders/{id}/status` | Advance or cancel an order |

### Example requests

With the app running locally, use Bash or Zsh and [jq](https://jqlang.org/) to create a disposable local account and track the ID returned by the API.

```bash
BASE=http://localhost:8080/api
TOKEN=$(curl -fsS "$BASE/auth/signup" -H 'Content-Type: application/json' \
  -d "{\"username\":\"demo_$(date +%s)\",\"password\":\"local-demo-only-123\"}" | jq -er '.token')
ID=$(curl -fsS "$BASE/orders" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"customerName":"Aditi","productName":"Wireless mouse","quantity":2,"totalAmount":1298}' \
  | jq -er '.id')
curl -fsS "$BASE/orders/$ID" -H "Authorization: Bearer $TOKEN" | jq
```

To confirm this order, an administrator sends `{"status":"CONFIRMED"}` to the status endpoint using PATCH and their own token. A direct jump from placed to shipped returns `409 Conflict`.

| Response | What to check |
| --- | --- |
| 400 | Both names are required, quantity must be at least 1 and total must be at least 0.01 |
| 401 | Sign in again and supply a valid bearer token |
| 403 | Check the account's role and permitted actions |
| 404 | Verify the order ID and account visibility |
| 409 | Check the current status or choose an available signup name |

[Swagger UI](http://localhost:8080/swagger-ui.html) requires admin authorization.

## Deployment

The hosted demo uses Render, Neon, Render Key Value, Aiven and Resend. The checked-in [Render blueprint](render.yaml) starts with Render PostgreSQL and Kafka disabled. The hosted configuration uses additional private environment settings.

| Component | Configuration |
| --- | --- |
| Render web service | Builds the [Dockerfile](Dockerfile). Set `ADMIN_PASSWORD` and a stable `JWT_SECRET` of at least 32 bytes. |
| PostgreSQL | Set `DB_URL`, `DB_USERNAME` and `DB_PASSWORD` for a standard installation. |
| Neon | `NEON_DATABASE_URL` enables the project's [one-time migration](src/main/java/com/kartik/ordertracking/service/NeonDatabase.java) to a Neon database named `orderdb`. |
| Render Key Value | Configure private `REDIS_HOST` and `REDIS_PORT`. Set `CACHE_ENABLED=false` to bypass caching. |
| Aiven Kafka | Configure `KAFKA_BOOTSTRAP_SERVERS` and the broker's TLS/SASL settings privately. Enable publishing with `APP_DATABASE_ONLY=false` and consumption with `SPRING_KAFKA_LISTENER_AUTO_STARTUP=true`. Use topic `order-events`. |
| Resend | Set `RESEND_API_KEY`, `ALERT_FROM` and `ALERT_TO` for operator alerts. Leave them unset to disable email. |

> **Migration caution**
> Leave `NEON_DATABASE_URL` unset for a fresh local installation. Its first run expects an existing source database, copies accounts and orders, verifies the import and protects the source against writes. Back up the source before migrating. Later startups check a migration receipt.

Keep real credentials in the host's secret settings. The local Compose credentials are for development only.

## Tests and code guide

Run `mvn test` with Java 17 and Maven. The suite covers the order transition matrix, account isolation and authentication. H2-backed tests do not verify live cloud connectivity.

| Area | Entry point |
| --- | --- |
| Authentication and roles | [AccessController.java](src/main/java/com/kartik/ordertracking/service/AccessController.java) |
| HTTP requests | [OrderController.java](src/main/java/com/kartik/ordertracking/controller/OrderController.java) |
| Ownership, transitions and cache | [OrderService.java](src/main/java/com/kartik/ordertracking/service/OrderService.java) |
| Persistence | [Order.java](src/main/java/com/kartik/ordertracking/model/Order.java) · [OrderRepository.java](src/main/java/com/kartik/ordertracking/repository/OrderRepository.java) |
| Kafka and email | [Event handlers](src/main/java/com/kartik/ordertracking/event) · [OrderAlerts.java](src/main/java/com/kartik/ordertracking/service/OrderAlerts.java) |
| Test suite | [Java tests](src/test/java/com/kartik/ordertracking) |

## Portfolio summary

Built a full-stack order tracker with Java 17, Spring Boot and PostgreSQL. Implemented JWT-based access control, validated fulfillment transitions, Redis-compatible caching and Kafka event publishing. Deployed the Dockerized application on Render with a Neon database and optional Resend email alerts.
