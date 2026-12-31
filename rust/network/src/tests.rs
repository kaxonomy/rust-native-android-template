use std::io;

use serde::Deserialize;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::oneshot;
use tokio::time::timeout;

use super::*;

type TestResult = Result<(), Box<dyn std::error::Error>>;
const FIXTURE_TIMEOUT: Duration = Duration::from_secs(5);

struct Fixture(TcpListener);

impl Fixture {
    async fn bind() -> io::Result<Self> {
        Ok(Self(TcpListener::bind("127.0.0.1:0").await?))
    }

    fn client(
        &self,
        mut config: ClientConfig,
    ) -> Result<NetworkClient, Box<dyn std::error::Error>> {
        config.allow_http_loopback = true;
        let base = format!("http://{}/api/v1", self.0.local_addr()?);
        Ok(NetworkClient::new(&base, config)?)
    }

    async fn accept(&self) -> io::Result<Peer> {
        let (stream, _) = timeout(FIXTURE_TIMEOUT, self.0.accept()).await??;
        Ok(Peer(BufReader::new(stream)))
    }
}

struct Peer(BufReader<TcpStream>);

impl Peer {
    async fn expect(&mut self, request_line: &str) -> io::Result<Vec<u8>> {
        timeout(FIXTURE_TIMEOUT, self.read_request(request_line)).await?
    }

    async fn read_request(&mut self, request_line: &str) -> io::Result<Vec<u8>> {
        let mut line = String::new();
        self.0.read_line(&mut line).await?;
        assert_eq!(line.trim_end(), request_line);
        let mut length = 0;
        loop {
            line.clear();
            if self.0.read_line(&mut line).await? == 0 {
                return Err(io::ErrorKind::UnexpectedEof.into());
            }
            if line == "\r\n" {
                break;
            }
            let lower = line.to_ascii_lowercase();
            assert!(!lower.starts_with("authorization:"));
            if let Some(value) = lower.strip_prefix("content-length:") {
                length = value.trim().parse().map_err(io::Error::other)?;
            }
        }
        let mut body = vec![0; length];
        self.0.read_exact(&mut body).await?;
        Ok(body)
    }

    async fn reply(&mut self, status: &str, headers: &str, body: &str) -> io::Result<()> {
        let message = format!(
            "HTTP/1.1 {status}\r\nContent-Length: {}\r\n{headers}\r\n{body}",
            body.len()
        );
        self.raw(&message).await
    }

    async fn raw(&mut self, message: &str) -> io::Result<()> {
        timeout(
            FIXTURE_TIMEOUT,
            self.0.get_mut().write_all(message.as_bytes()),
        )
        .await?
    }
}

#[derive(Debug, Deserialize, Eq, PartialEq)]
struct Record {
    id: u32,
}

#[test]
fn validates_base_paths_and_bearer_tokens_before_transport() -> TestResult {
    for base in [
        "http://127.0.0.1",
        "https://user:password@example.test",
        "https://@example.test",
        "https://example.test/?q=private",
        "https://example.test/#private",
        "https:///example.test",
        "https:example://other.test",
        "https://example.test\\other",
        "file:///some/path",
    ] {
        assert_eq!(parse_base(base, false), Err(NetworkError::InvalidBaseUrl));
    }
    for base in [
        "http://example.test",
        "http://localhost",
        "http://127.1",
        "http://2130706433",
    ] {
        assert_eq!(parse_base(base, true), Err(NetworkError::InvalidBaseUrl));
    }
    assert!(parse_base("http://[::1]:9876", true).is_ok());
    assert!(parse_base("http://127.0.0.1:9876", true).is_ok());
    let base = parse_base("https://example.test/prefix/", false)?;
    assert_eq!(
        Endpoint::new(&["# tag", "✨"])?.resolve(&base)?.as_str(),
        "https://example.test/prefix/%23%20tag/%E2%9C%A8"
    );
    for segment in [".", "..", "%2e%2e", "foo/bar", "foo\\bar", "", "hello\n"] {
        assert!(matches!(
            Endpoint::new(&[segment]),
            Err(NetworkError::InvalidEndpoint)
        ));
    }
    let bearer = BearerToken::new("abc.def-1==")?;
    assert!(bearer.0.is_sensitive());
    assert!(matches!(
        BearerToken::new("abc\r\nsecond"),
        Err(NetworkError::InvalidBearerToken)
    ));
    assert!(matches!(
        BearerToken::new("abc=def"),
        Err(NetworkError::InvalidBearerToken)
    ));
    let client = NetworkClient::new("https://example.test", ClientConfig::default())?;
    assert!(matches!(
        client.request(
            Method::GET,
            &Endpoint::new(&["records"])?,
            Authentication::Bearer
        ),
        Err(NetworkError::AuthenticationUnavailable)
    ));
    let client = client.with_bearer_token_provider(|| BearerToken::new("fixture-token").ok());
    let request = client
        .request(
            Method::GET,
            &Endpoint::new(&["records"])?,
            Authentication::Bearer,
        )?
        .build()?;
    assert!(request.headers()[AUTHORIZATION].is_sensitive());
    Ok(())
}

#[tokio::test]
async fn serializes_json_and_queries_and_reuses_a_connection() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig::default())?;
    let endpoint = Endpoint::new(&["records #"])?;
    let token = CancellationToken::new();
    let server = async {
        let mut peer = fixture.accept().await?;
        peer.expect("GET /api/v1/records%20%23?tag=a%2Bb HTTP/1.1")
            .await?;
        peer.reply("200 OK", "", r#"{"id":1}"#).await?;
        let body = peer.expect("POST /api/v1/records%20%23 HTTP/1.1").await?;
        assert_eq!(body, br#"{"title":"new"}"#);
        peer.reply("204 No Content", "", "").await
    };
    let requests = async {
        let record: Record = client
            .get_json(&endpoint, &[("tag", "a+b")], ReadOptions::default(), &token)
            .await?;
        assert_eq!(record, Record { id: 1 });
        client
            .clone()
            .write_json::<()>(
                WriteMethod::Post,
                &endpoint,
                &serde_json::json!({"title": "new"}),
                Authentication::Anonymous,
                &token,
            )
            .await?;
        Ok::<(), NetworkError>(())
    };
    let (served, sent) = tokio::join!(server, requests);
    sent?;
    served?;
    Ok(())
}

#[tokio::test]
async fn retries_opted_in_reads_and_never_replays_writes_or_redirects() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig {
        retry: RetryPolicy {
            initial_delay: Duration::from_millis(1),
            ..RetryPolicy::default()
        },
        ..ClientConfig::default()
    })?;
    let endpoint = Endpoint::new(&["records"])?;
    let token = CancellationToken::new();
    let server = async {
        let mut peer = fixture.accept().await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.reply("503 Service Unavailable", "Retry-After: 0\r\n", "")
            .await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.reply("200 OK", "", r#"{"id":2}"#).await?;
        peer.expect("POST /api/v1/records HTTP/1.1").await?;
        peer.reply("503 Service Unavailable", "", "").await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.reply("302 Found", "Location: /secret\r\n", "").await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.reply("429 Too Many Requests", "Retry-After: 60\r\n", "")
            .await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.reply("502 Bad Gateway", "", "").await
    };
    let requests = async {
        let retrying = ReadOptions {
            retry: true,
            ..ReadOptions::default()
        };
        let record: Record = client.get_json(&endpoint, &(), retrying, &token).await?;
        assert_eq!(record, Record { id: 2 });
        assert_eq!(
            client
                .write_json::<Record>(
                    WriteMethod::Post,
                    &endpoint,
                    &(),
                    Authentication::Anonymous,
                    &token
                )
                .await,
            Err(NetworkError::HttpStatus { status: 503 })
        );
        assert_eq!(
            client
                .get_json::<Record>(&endpoint, &(), retrying, &token)
                .await,
            Err(NetworkError::HttpStatus { status: 302 })
        );
        assert_eq!(
            client
                .get_json::<Record>(&endpoint, &(), retrying, &token)
                .await,
            Err(NetworkError::HttpStatus { status: 429 })
        );
        assert_eq!(
            client
                .get_json::<Record>(&endpoint, &(), ReadOptions::default(), &token)
                .await,
            Err(NetworkError::HttpStatus { status: 502 })
        );
        Ok::<(), NetworkError>(())
    };
    let (served, sent) = tokio::join!(server, requests);
    sent?;
    served?;
    Ok(())
}

#[tokio::test]
async fn offline_cache_only_serves_opted_in_fresh_public_responses() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig {
        cache: Some(CacheConfig {
            max_entries: 1,
            ..CacheConfig::default()
        }),
        ..ClientConfig::default()
    })?;
    let endpoint = Endpoint::new(&["records"])?;
    let token = CancellationToken::new();
    let public = ReadOptions {
        access: Access::PublicCache,
        retry: false,
    };
    let server = async {
        let mut peer = fixture.accept().await?;
        let checks = [
            ("1", "public, max-age=60", ""),
            ("2", "public, max-age=60", ""),
            ("3", "public, max-age=60, private", ""),
            ("4", "public, max-age=10", "Age: 10\r\n"),
            ("5", "public, max-age=60", "Set-Cookie: fixture=1\r\n"),
        ];
        for (id, control, headers) in checks {
            peer.expect(&format!("GET /api/v1/records?id={id} HTTP/1.1"))
                .await?;
            peer.reply(
                "200 OK",
                &format!("Cache-Control: {control}\r\n{headers}"),
                &format!(r#"{{"id":{id}}}"#),
            )
            .await?;
        }
        Ok::<(), io::Error>(())
    };
    let requests = async {
        for id in 1..=5 {
            client.set_connectivity(Connectivity::Online);
            let record: Record = client
                .get_json(&endpoint, &[("id", id)], public, &token)
                .await?;
            assert_eq!(record, Record { id });
            client.clone().set_connectivity(Connectivity::Offline);
            let cached = client
                .get_json::<Record>(&endpoint, &[("id", id)], public, &token)
                .await;
            assert_eq!(
                cached,
                if id <= 2 {
                    Ok(Record { id })
                } else {
                    Err(NetworkError::Offline)
                }
            );
        }
        assert_eq!(
            client
                .get_json::<Record>(&endpoint, &[("id", 2)], ReadOptions::default(), &token)
                .await,
            Err(NetworkError::Offline)
        );
        assert_eq!(
            client
                .get_json::<Record>(&endpoint, &[("id", 1)], public, &token)
                .await,
            Err(NetworkError::Offline)
        );
        assert_eq!(
            client
                .get_json::<Record>(
                    &endpoint,
                    &(),
                    ReadOptions {
                        access: Access::Bearer,
                        retry: false
                    },
                    &token
                )
                .await,
            Err(NetworkError::InsecureAuthentication)
        );
        token.cancel();
        assert_eq!(
            client
                .get_json::<Record>(&endpoint, &[("id", 2)], public, &token)
                .await,
            Err(NetworkError::Cancelled)
        );
        Ok::<(), NetworkError>(())
    };
    let (served, sent) = tokio::join!(server, requests);
    sent?;
    served?;
    Ok(())
}

#[tokio::test]
async fn successful_write_evicts_public_reads_across_clones_before_decoding() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig {
        cache: Some(CacheConfig::default()),
        ..ClientConfig::default()
    })?;
    let writer = client.clone();
    let endpoint = Endpoint::new(&["records"])?;
    let other = Endpoint::new(&["other"])?;
    let token = CancellationToken::new();
    let public = ReadOptions {
        access: Access::PublicCache,
        retry: false,
    };
    let query = [("detail", true)];
    let cache_control = "Cache-Control: public, max-age=60\r\n";
    let server = async {
        let mut peer = fixture.accept().await?;
        peer.expect("GET /api/v1/records?detail=true HTTP/1.1")
            .await?;
        peer.reply("200 OK", cache_control, r#"{"id":1}"#).await?;
        peer.expect("GET /api/v1/other HTTP/1.1").await?;
        peer.reply("200 OK", cache_control, r#"{"id":3}"#).await?;
        peer.expect("PATCH /api/v1/records HTTP/1.1").await?;
        peer.reply("200 OK", "", "invalid JSON").await?;
        peer.expect("GET /api/v1/records?detail=true HTTP/1.1")
            .await?;
        peer.reply("200 OK", cache_control, r#"{"id":2}"#).await
    };
    let requests = async {
        let read = || client.get_json::<Record>(&endpoint, &query, public, &token);
        let read_other = || client.get_json::<Record>(&other, &(), public, &token);
        assert_eq!(read().await?, Record { id: 1 });
        assert_eq!(read_other().await?, Record { id: 3 });
        writer.set_connectivity(Connectivity::Offline);
        assert_eq!(read().await?, Record { id: 1 });
        writer.set_connectivity(Connectivity::Online);
        assert_eq!(
            writer
                .write_json::<Record>(
                    WriteMethod::Patch,
                    &endpoint,
                    &(),
                    Authentication::Anonymous,
                    &token,
                )
                .await,
            Err(NetworkError::InvalidResponse)
        );
        writer.set_connectivity(Connectivity::Offline);
        assert_eq!(read().await, Err(NetworkError::Offline));
        assert_eq!(read_other().await?, Record { id: 3 });
        writer.set_connectivity(Connectivity::Online);
        assert_eq!(read().await?, Record { id: 2 });
        writer.set_connectivity(Connectivity::Offline);
        assert_eq!(read().await?, Record { id: 2 });
        Ok::<(), NetworkError>(())
    };
    let (server, requests) = tokio::join!(server, requests);
    server?;
    requests?;
    Ok(())
}

#[tokio::test]
async fn read_in_flight_during_write_cannot_repopulate_the_cache() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig {
        cache: Some(CacheConfig::default()),
        ..ClientConfig::default()
    })?;
    let endpoint = Endpoint::new(&["records"])?;
    let token = CancellationToken::new();
    let public = ReadOptions {
        access: Access::PublicCache,
        retry: false,
    };
    let (reading, read_started) = oneshot::channel();
    let (written, write_finished) = oneshot::channel();
    let server = async {
        let mut read = fixture.accept().await?;
        read.expect("GET /api/v1/records HTTP/1.1").await?;
        reading.send(()).unwrap();
        let mut write = fixture.accept().await?;
        write.expect("DELETE /api/v1/records HTTP/1.1").await?;
        write.reply("204 No Content", "", "").await?;
        timeout(FIXTURE_TIMEOUT, write_finished).await?.unwrap();
        read.reply(
            "200 OK",
            "Cache-Control: public, max-age=60\r\n",
            r#"{"id":1}"#,
        )
        .await
    };
    let read = || client.get_json::<Record>(&endpoint, &(), public, &token);
    let write = async {
        timeout(FIXTURE_TIMEOUT, read_started).await??;
        client
            .write_json::<()>(
                WriteMethod::Delete,
                &endpoint,
                &(),
                Authentication::Anonymous,
                &token,
            )
            .await?;
        written.send(()).unwrap();
        Ok::<(), Box<dyn std::error::Error>>(())
    };
    let (server, old, write) = tokio::join!(server, read(), write);
    server?;
    write?;
    assert_eq!(old?, Record { id: 1 });
    client.set_connectivity(Connectivity::Offline);
    assert_eq!(read().await, Err(NetworkError::Offline));
    Ok(())
}

#[tokio::test]
async fn bounds_local_json_and_chunked_transport_and_redacts_invalid_input() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig {
        max_request_bytes: 12,
        max_response_bytes: 8,
        ..ClientConfig::default()
    })?;
    let endpoint = Endpoint::new(&["records"])?;
    let token = CancellationToken::new();
    assert_eq!(
        client.decode_local_json::<Record>(br#"{"id":1}"#),
        Ok(Record { id: 1 })
    );
    assert_eq!(
        client.decode_local_json::<Record>(br#"{"id":10}"#),
        Err(NetworkError::ResponseTooLarge { limit: 8 })
    );
    assert_eq!(
        client.decode_local_json::<Record>(b"private"),
        Err(NetworkError::InvalidResponse)
    );
    assert_eq!(
        client
            .write_json::<Record>(
                WriteMethod::Post,
                &endpoint,
                &"private data beyond the limit",
                Authentication::Anonymous,
                &token
            )
            .await,
        Err(NetworkError::RequestTooLarge { limit: 12 })
    );
    assert_eq!(
        client
            .get_json::<Record>(
                &endpoint,
                &[("query", "a".repeat(MAX_URL_BYTES))],
                ReadOptions::default(),
                &token
            )
            .await,
        Err(NetworkError::InvalidQuery)
    );
    let server = async {
        let mut peer = fixture.accept().await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.raw("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\n1234\r\n5\r\n56789\r\n0\r\n\r\n").await
    };
    let requests = client.get_json::<Record>(&endpoint, &(), ReadOptions::default(), &token);
    let (served, sent) = tokio::join!(server, requests);
    served?;
    assert_eq!(sent, Err(NetworkError::ResponseTooLarge { limit: 8 }));
    Ok(())
}

#[tokio::test]
async fn cancellation_drops_pending_read_and_releases_in_flight_slot() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig {
        max_in_flight: 1,
        ..ClientConfig::default()
    })?;
    let endpoint = Endpoint::new(&["records"])?;
    let token = CancellationToken::new();
    let (observed_send, observed) = oneshot::channel();
    let server = async {
        let mut peer = fixture.accept().await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.raw("HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\n{")
            .await?;
        observed_send
            .send(())
            .map_err(|()| io::ErrorKind::BrokenPipe)?;
        let mut byte = [0];
        assert_eq!(timeout(FIXTURE_TIMEOUT, peer.0.read(&mut byte)).await??, 0);
        let mut peer = fixture.accept().await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.reply("200 OK", "", r#"{"id":1}"#).await
    };
    let cancel = async {
        timeout(FIXTURE_TIMEOUT, observed).await??;
        let busy = client
            .get_json::<Record>(
                &endpoint,
                &(),
                ReadOptions::default(),
                &CancellationToken::new(),
            )
            .await;
        assert_eq!(busy, Err(NetworkError::Busy));
        token.cancel();
        Ok::<(), Box<dyn std::error::Error>>(())
    };
    let requests = async {
        let result = client
            .get_json::<Record>(&endpoint, &(), ReadOptions::default(), &token)
            .await;
        assert_eq!(result, Err(NetworkError::Cancelled));
        client
            .get_json::<Record>(
                &endpoint,
                &(),
                ReadOptions::default(),
                &CancellationToken::new(),
            )
            .await
    };
    let (served, cancelled, sent) = tokio::join!(server, cancel, requests);
    served?;
    cancelled?;
    assert_eq!(sent?, Record { id: 1 });
    Ok(())
}

#[tokio::test]
async fn operation_timeout_bounds_attempts_and_backoff() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig {
        connect_timeout: Duration::from_millis(100),
        attempt_timeout: Duration::from_millis(100),
        operation_timeout: Duration::from_millis(200),
        retry: RetryPolicy {
            initial_delay: Duration::from_secs(1),
            ..RetryPolicy::default()
        },
        ..ClientConfig::default()
    })?;
    let endpoint = Endpoint::new(&["records"])?;
    let cancellation = CancellationToken::new();
    let server = async {
        let mut peer = fixture.accept().await?;
        peer.expect("GET /api/v1/records HTTP/1.1").await?;
        peer.reply("503 Service Unavailable", "", "").await
    };
    let parsed = client.get_json::<Record>(
        &endpoint,
        &(),
        ReadOptions {
            retry: true,
            ..ReadOptions::default()
        },
        &cancellation,
    );
    let (served, sent) = tokio::join!(server, parsed);
    served?;
    assert_eq!(sent, Err(NetworkError::Timeout));
    Ok(())
}

#[tokio::test]
async fn paginates_encoded_cursors_and_bounds_repeat_and_page_count() -> TestResult {
    let fixture = Fixture::bind().await?;
    let client = fixture.client(ClientConfig::default())?;
    let endpoint = Endpoint::new(&["records"])?;
    let cancellation = CancellationToken::new();
    let options = ReadOptions::default();
    let server = async {
        let mut peer = fixture.accept().await?;
        let responses = [
            ("", r#"{"items":[{"id":1}],"next_cursor":"item #2"}"#),
            (
                "?cursor=item+%232",
                r#"{"items":[{"id":2}],"next_cursor":"item #2"}"#,
            ),
            ("?cursor=item+%232", r#"{"items":[{"id":2}]}"#),
            ("", r#"{"items":[],"next_cursor":"next"}"#),
        ];
        for (query, body) in responses {
            peer.expect(&format!("GET /api/v1/records{query} HTTP/1.1"))
                .await?;
            peer.reply("200 OK", "", body).await?;
        }
        Ok::<(), io::Error>(())
    };
    let requests = async {
        let mut pagination = Pagination::new(3)?;
        let first = client
            .next_page::<Record>(&endpoint, &mut pagination, options, &cancellation)
            .await?;
        assert_eq!(first.map(|page| page.items), Some(vec![Record { id: 1 }]));
        assert!(matches!(
            client
                .next_page::<Record>(&endpoint, &mut pagination, options, &cancellation)
                .await,
            Err(NetworkError::InvalidCursor)
        ));
        let second = client
            .next_page::<Record>(&endpoint, &mut pagination, options, &cancellation)
            .await?;
        assert_eq!(second.map(|page| page.items), Some(vec![Record { id: 2 }]));
        assert!(
            client
                .next_page::<Record>(&endpoint, &mut pagination, options, &cancellation)
                .await?
                .is_none()
        );
        let mut limited = Pagination::new(1)?;
        assert!(
            client
                .next_page::<Record>(&endpoint, &mut limited, options, &cancellation)
                .await?
                .is_some()
        );
        assert!(matches!(
            client
                .next_page::<Record>(&endpoint, &mut limited, options, &cancellation)
                .await,
            Err(NetworkError::PaginationLimit)
        ));
        Ok::<(), NetworkError>(())
    };
    let (served, sent) = tokio::join!(server, requests);
    sent?;
    served?;
    Ok(())
}
