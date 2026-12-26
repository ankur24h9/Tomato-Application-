# Tomato Backend

This ZIP is a quick-start runnable API prototype for local evaluation and API exploration. It includes the required route shapes, Swagger, Docker Compose services, order status transitions, idempotency-key handling, SSE endpoint, actor generation, offers and support lookup.

## Run

1. Extract the ZIP.
2. Open the `tomato-backend` folder in IntelliJ IDEA.
3. Ensure Project SDK is Java 21.
4. Open the terminal in the project folder.
5. Run:

```powershell
docker compose up --build -d
```

6. Open:
   - Swagger: http://localhost:8080/docs
   - Health: http://localhost:8080/actuator/health
   - RabbitMQ UI: http://localhost:15672

Docker local credentials:
- PostgreSQL: database `tomato_db`, user `tomato`, password `tomato_local_password`
- RabbitMQ: user `tomato`, password `tomato_local_password`

## IntelliJ without containerizing the app

Run `docker compose up -d postgres redis rabbitmq` after adding those services to your compose file, or use the full compose stack and open the project for editing.

## Important limitations

This is a local runnable prototype, not a production-ready or evaluation-certified implementation. The current quick-start uses in-memory maps for API state, does not persist orders to PostgreSQL, does not perform JWT authentication, does not validate the payment HMAC signature, and does not provide durable queue-based dispatch. Do not submit it as satisfying the full brief without implementing and testing those requirements. The code files contain no explanatory code comments.
