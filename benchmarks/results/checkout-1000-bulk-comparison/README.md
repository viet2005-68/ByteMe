# Checkout: bulk order-item inserts

Each run starts 1,000 near-simultaneous checkout requests, with 10 distinct foods per cart, against 17 shared foods. Stock is sufficient; there are no client retries or idempotency keys. MySQL and Redis run locally. Each run resets the dataset.

The candidate writes order items in multi-row SQL chunks (up to 100 rows) in the same transaction, then reloads the managed order and items. Carts with fewer than four distinct items keep the existing JPA path.

Configuration for both versions: 32 concurrent checkout slots, queue of 1,000, 60 s maximum queue wait, 90 s client timeout, and database pool size 50. These are benchmark overrides, not the application defaults. Three candidate runs preceded three baseline runs on the same machine; the runs were not interleaved, so machine and warm-up variation can affect the comparison.

| Metric | Baseline | Candidate |
| --- | ---: | ---: |
| Checkout p95, run 1 | 25.10 s | 21.11 s |
| Checkout p95, run 2 | 18.99 s | 16.83 s |
| Checkout p95, run 3 | 21.65 s | 18.34 s |
| Median of run p95 values | 21.65 s | 18.34 s |
| Mean measured stock hold interval | 40.98 ms | 34.62 ms |
| Successful requests per run | 1,000 | 1,000 |
| 503 per run | 0 | 0 |

The median run p95 decreased approximately 15.3%. The stock hold interval is the time from the first stock decrement returning until transaction completion; it is an approximation, not a direct database lock duration measurement. Every run verified 10,000 order items and stock/cart consistency.

A separate exploratory test with application-default admission settings (32 slots, queue 500, 4 s queue wait, 30 s client timeout) still produced 782–891 HTTP 503 responses across three candidate runs. Batching alone does not eliminate overload or guarantee a response time; larger queues trade rejection for potentially longer waits.

Raw results: `../checkout-1000-bulk-before/`, `../checkout-1000-bulk-after/`, and `../checkout-1000-bulk-default/`.

A further confirmation run of the final build under the same expanded-queue settings produced 999 successful orders, zero 503 responses, and one client connection error (`server closed idle connection`). Its successful-request p95 was 25.61 s. Validation found 999 orders with 9,990 items, one intact cart, and no inventory mismatches; the threshold failed because of the connection error. This additional run demonstrates both environmental variability and that the earlier zero-error runs do not guarantee all requests will succeed.
