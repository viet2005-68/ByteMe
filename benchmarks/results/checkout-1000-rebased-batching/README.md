# Checkout after rebasing onto order batching

One local run: 1,000 near-simultaneous checkout requests, each preloaded with 10 distinct items selected from 17 shared active foods. All requests omit `Idempotency-Key`, so they use `CheckoutCoordinator`. Stock is sufficient. Setup adds carts via SQL; the measured operation is checkout, not adding items to carts. No client retries.

Configuration: batching enabled, 4 workers, maximum batch 32, queue size 2,000, queue wait overridden to 60 s (default 5 s), client timeout overridden to 90 s (default 30 s). MySQL and Redis run locally. The previous standalone run used a different concurrency/queue mechanism and cannot isolate the effect of the rebase.

Results: 1,000 HTTP 201, zero 503 or other checkout errors, p95 11.02 s, average 7.91 s, maximum 11.83 s. Database verification: 1,000 orders, 10,000 items, no remaining carts, duplicate orders, or stock mismatches. Coordinator metrics: 34 successful batches comprising 999 orders, zero batch fallbacks. One run is insufficient to establish a stable performance change or production capacity.
