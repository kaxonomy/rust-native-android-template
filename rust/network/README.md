# Native network

`native-network` provides a reusable Tokio HTTP client for typed JSON APIs. Construct one client per API base and clone it across tasks to share the connection pool. The existing template can load local JSON fixtures with the same decoder and response-size limit as live requests.

```rust
use native_network::{
    CancellationToken, ClientConfig, Endpoint, NetworkClient, NetworkError, ReadOptions,
};
use serde::Deserialize;

#[derive(Deserialize)]
struct Item {
    name: String,
}

async fn get_item() -> Result<String, NetworkError> {
    let client = NetworkClient::new("https://api.example.test/v1", ClientConfig::default())?;
    let endpoint = Endpoint::new(&["items", "example-item"])?;
    let cancellation = CancellationToken::new();
    let item: Item = client.get_json(&endpoint, &(), ReadOptions::default(), &cancellation).await?;
    Ok(item.name)
}

fn fixture_item() -> Result<String, NetworkError> {
    let client = NetworkClient::new("https://api.example.test/v1", ClientConfig::default())?;
    let item: Item = client.decode_local_json(br#"{"name":"Fixture item"}"#)?;
    Ok(item.name)
}

assert_eq!(fixture_item().ok().as_deref(), Some("Fixture item"));
```

- Pass a Serde struct or key-value sequence as the query. Use `&()` for an empty query. Pass raw path segments separately to `Endpoint::new` so dynamic values stay within their segment.
- Use `write_json` with an explicit `WriteMethod` and `Authentication` policy. Use `()` as the response type for HTTP 204 or 205.
- Supply an already available `BearerToken` through `with_bearer_token_provider` and opt in with `Access::Bearer` or `Authentication::Bearer`. Load and refresh credentials in application-owned secure storage before the request. The client requires HTTPS by default, authenticates servers against Mozilla roots, and disables redirects and proxy discovery. Set `allow_http_loopback` only for local fixtures using a literal loopback IP.
- Use `next_page` with a bounded `Pagination` value for responses shaped like `{"items":[...],"next_cursor":"..."}`. A missing or null cursor ends the sequence. Keep the same endpoint and access policy across a pagination session.
- Set `ReadOptions::retry` for reads that are safe to repeat. Timeouts and HTTP 408, 429, 502, 503, and 504 can trigger bounded exponential backoff. A `Retry-After` in seconds sets the minimum delay when it fits the backoff limit. Other `Retry-After` values leave the status as the result. The total operation deadline covers all attempts and backoff. Writes use one attempt.
- Use `set_connectivity` to share the host's connectivity hint across client clones. Offline mode can serve fresh public cache hits and returns `Offline` for requests that need transport. A request checks connectivity before each attempt. Cancel a pending request or backoff with `CancellationToken::cancel`. An interrupted write can still have taken effect on the server.
- Configure `CacheConfig` and use `Access::PublicCache` only when the URL, query values, and response are public. The in-memory cache requires `Cache-Control: public, max-age=<seconds>`, honors `Age` and its own TTL, and skips private, variant, and cookie-bearing responses. Cached data disappears with the client.
- When a write receives a successful HTTP status, all client clones lose cached responses for that endpoint, including its query variants. This happens before reading or decoding the response body. The write also prevents cache insertion from reads already in flight. Related endpoints have independent cache entries.

The tests run an HTTP fixture bound to an ephemeral loopback port and use synthetic data.

```sh
cargo test -p native-network --locked
```
