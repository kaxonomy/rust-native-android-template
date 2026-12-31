#![doc = include_str!("../README.md")]

mod cache;
mod pagination;
#[cfg(test)]
mod tests;

use std::io::{self, Write};
use std::sync::Arc;
use std::sync::atomic::{AtomicU8, Ordering};
use std::time::{Duration, Instant};

pub use cache::CacheConfig;
use cache::ResponseCache;
pub use pagination::{Page, Pagination};
use reqwest::header::{ACCEPT, AUTHORIZATION, CONTENT_TYPE, HeaderValue, RETRY_AFTER};
use reqwest::{Method, Request, Response, StatusCode, Url};
use serde::{Serialize, de::DeserializeOwned};
use thiserror::Error;
use tokio::sync::Semaphore;
pub use tokio_util::sync::CancellationToken;

const MAX_URL_BYTES: usize = 4096;
const MAX_SEGMENT_BYTES: usize = 255;
const MAX_SEGMENTS: usize = 16;
const MAX_BODY_BYTES: usize = 8 * 1024 * 1024;
const MAX_IN_FLIGHT: usize = 32;

/// Errors expose no URL, headers, server body, or serialized input.
#[derive(Clone, Copy, Debug, Error, Eq, PartialEq)]
pub enum NetworkError {
    #[error("invalid API base URL")]
    InvalidBaseUrl,
    #[error("invalid endpoint path")]
    InvalidEndpoint,
    #[error("invalid network client configuration")]
    InvalidConfiguration,
    #[error("could not initialize HTTP client")]
    Initialization,
    #[error("invalid request query")]
    InvalidQuery,
    #[error("could not serialize request body")]
    RequestEncoding,
    #[error("request body exceeds {limit} bytes")]
    RequestTooLarge { limit: usize },
    #[error("response body exceeds {limit} bytes")]
    ResponseTooLarge { limit: usize },
    #[error("response JSON does not match the expected type")]
    InvalidResponse,
    #[error("bearer authentication requires HTTPS")]
    InsecureAuthentication,
    #[error("bearer token is unavailable")]
    AuthenticationUnavailable,
    #[error("invalid bearer token")]
    InvalidBearerToken,
    #[error("network is offline")]
    Offline,
    #[error("request cancelled")]
    Cancelled,
    #[error("request timed out")]
    Timeout,
    #[error("network client is at its concurrency limit")]
    Busy,
    #[error("HTTP transport failed")]
    Transport,
    #[error("server returned HTTP {status}")]
    HttpStatus { status: u16 },
    #[error("invalid or repeated pagination cursor")]
    InvalidCursor,
    #[error("pagination limit reached")]
    PaginationLimit,
}

/// Complete client limits. Timeouts include the reading of response bodies.
#[derive(Clone, Debug)]
pub struct ClientConfig {
    pub connect_timeout: Duration,
    pub attempt_timeout: Duration,
    pub operation_timeout: Duration,
    pub max_request_bytes: usize,
    pub max_response_bytes: usize,
    pub max_in_flight: usize,
    pub retry: RetryPolicy,
    pub cache: Option<CacheConfig>,
    /// Enables fixture requests to a literal loopback IP over HTTP.
    pub allow_http_loopback: bool,
}

impl Default for ClientConfig {
    fn default() -> Self {
        Self {
            connect_timeout: Duration::from_secs(4),
            attempt_timeout: Duration::from_secs(10),
            operation_timeout: Duration::from_secs(20),
            max_request_bytes: 256 * 1024,
            max_response_bytes: 1024 * 1024,
            max_in_flight: 8,
            retry: RetryPolicy::default(),
            cache: None,
            allow_http_loopback: false,
        }
    }
}

impl ClientConfig {
    fn validate(&self) -> Result<(), NetworkError> {
        if self.connect_timeout.is_zero()
            || self.connect_timeout > self.attempt_timeout
            || self.attempt_timeout > self.operation_timeout
            || self.operation_timeout > Duration::from_secs(120)
            || !(1..=MAX_BODY_BYTES).contains(&self.max_request_bytes)
            || !(1..=MAX_BODY_BYTES).contains(&self.max_response_bytes)
            || !(1..=MAX_IN_FLIGHT).contains(&self.max_in_flight)
        {
            return Err(NetworkError::InvalidConfiguration);
        }
        self.retry.validate()?;
        if let Some(cache) = self.cache {
            cache.validate()?;
        }
        Ok(())
    }
}

/// Exponential backoff for reads that explicitly opt in.
#[derive(Clone, Copy, Debug)]
pub struct RetryPolicy {
    /// Total requests, including the initial attempt.
    pub max_attempts: u8,
    pub initial_delay: Duration,
    pub max_delay: Duration,
}

impl Default for RetryPolicy {
    fn default() -> Self {
        Self {
            max_attempts: 3,
            initial_delay: Duration::from_millis(200),
            max_delay: Duration::from_secs(2),
        }
    }
}

impl RetryPolicy {
    fn validate(self) -> Result<(), NetworkError> {
        if !(1..=5).contains(&self.max_attempts)
            || self.initial_delay.is_zero()
            || self.initial_delay > self.max_delay
            || self.max_delay > Duration::from_secs(30)
        {
            return Err(NetworkError::InvalidConfiguration);
        }
        Ok(())
    }

    fn delay(self, attempt: u8, minimum: Duration) -> Option<Duration> {
        let backoff = (self.initial_delay * (1 << (attempt - 1))).min(self.max_delay);
        (minimum <= self.max_delay).then(|| backoff.max(minimum))
    }
}

/// Host-provided connectivity hint. Only `Offline` prevents new attempts.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
#[repr(u8)]
pub enum Connectivity {
    #[default]
    Unknown,
    Online,
    Offline,
}

/// Authentication policy for a write operation.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum Authentication {
    #[default]
    Anonymous,
    Bearer,
}

/// Cache eligibility and authentication for a read operation.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum Access {
    #[default]
    Anonymous,
    Bearer,
    /// Use only for URL, query, and response data that are all public.
    PublicCache,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct ReadOptions {
    pub access: Access,
    pub retry: bool,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum WriteMethod {
    Post,
    Put,
    Patch,
    Delete,
}

impl From<WriteMethod> for Method {
    fn from(method: WriteMethod) -> Self {
        match method {
            WriteMethod::Post => Self::POST,
            WriteMethod::Put => Self::PUT,
            WriteMethod::Patch => Self::PATCH,
            WriteMethod::Delete => Self::DELETE,
        }
    }
}

/// A relative path made of individual, unescaped URL segments.
pub struct Endpoint(Vec<String>);

impl Endpoint {
    pub fn new(segments: &[&str]) -> Result<Self, NetworkError> {
        if segments.len() > MAX_SEGMENTS || segments.iter().any(|segment| !valid_segment(segment)) {
            return Err(NetworkError::InvalidEndpoint);
        }
        Ok(Self(
            segments
                .iter()
                .map(|segment| (*segment).to_owned())
                .collect(),
        ))
    }

    fn resolve(&self, base: &Url) -> Result<Url, NetworkError> {
        let mut url = base.clone();
        if !self.0.is_empty() {
            url.path_segments_mut()
                .map_err(|()| NetworkError::InvalidEndpoint)?
                .pop_if_empty()
                .extend(&self.0);
        }
        if url.as_str().len() > MAX_URL_BYTES {
            return Err(NetworkError::InvalidEndpoint);
        }
        Ok(url)
    }
}

fn valid_segment(segment: &str) -> bool {
    !segment.is_empty()
        && segment.len() <= MAX_SEGMENT_BYTES
        && !matches!(segment, "." | "..")
        && !segment.contains(['/', '\\', '%'])
        && !segment.chars().any(char::is_control)
}

fn parse_base(base: &str, allow_http_loopback: bool) -> Result<Url, NetworkError> {
    if base.len() > MAX_URL_BYTES
        || base
            .chars()
            .any(|character| character.is_control() || character == '\\')
        || base.trim() != base
    {
        return Err(NetworkError::InvalidBaseUrl);
    }
    let url = Url::parse(base).map_err(|_| NetworkError::InvalidBaseUrl)?;
    let Some((scheme, authority)) = base.split_once("://") else {
        return Err(NetworkError::InvalidBaseUrl);
    };
    if !scheme.eq_ignore_ascii_case(url.scheme())
        || url.host().is_none()
        || authority
            .split('/')
            .next()
            .is_some_and(|host| host.is_empty() || host.contains('@'))
        || !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(NetworkError::InvalidBaseUrl);
    }
    match url.scheme() {
        "https" => Ok(url),
        "http" if allow_http_loopback && loopback_authority(authority) => Ok(url),
        _ => Err(NetworkError::InvalidBaseUrl),
    }
}

fn loopback_authority(authority: &str) -> bool {
    let host_and_port = authority.split('/').next().unwrap_or_default();
    if host_and_port.starts_with('[') {
        return host_and_port
            .split_once(']')
            .and_then(|(host, _)| host[1..].parse::<std::net::Ipv6Addr>().ok())
            .is_some_and(|host| host.is_loopback());
    }
    host_and_port
        .split(':')
        .next()
        .and_then(|host| host.parse::<std::net::Ipv4Addr>().ok())
        .is_some_and(|host| host.is_loopback())
}

/// An opaque credential. The backing HTTP header is marked sensitive.
pub struct BearerToken(HeaderValue);

impl BearerToken {
    pub fn new(token: &str) -> Result<Self, NetworkError> {
        let (value, padding) = token.split_once('=').unwrap_or((token, ""));
        if token.len() > MAX_URL_BYTES
            || value.is_empty()
            || !value
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || b"-._~+/".contains(&byte))
            || !padding.bytes().all(|byte| byte == b'=')
        {
            return Err(NetworkError::InvalidBearerToken);
        }
        let mut header = HeaderValue::from_str(&format!("Bearer {token}"))
            .map_err(|_| NetworkError::InvalidBearerToken)?;
        header.set_sensitive(true);
        Ok(Self(header))
    }
}

/// Cheap to clone. Clones share connection pooling, limits, connectivity and cache.
#[derive(Clone)]
pub struct NetworkClient {
    inner: Arc<ClientInner>,
    bearer_token: Option<Arc<dyn Fn() -> Option<BearerToken> + Send + Sync>>,
}

struct ClientInner {
    http: reqwest::Client,
    base: Url,
    config: ClientConfig,
    connectivity: AtomicU8,
    in_flight: Semaphore,
    cache: Option<ResponseCache>,
}

impl NetworkClient {
    pub fn new(base_url: &str, config: ClientConfig) -> Result<Self, NetworkError> {
        let base = parse_base(base_url, config.allow_http_loopback)?;
        config.validate()?;
        let roots =
            rustls::RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
        let tls = rustls::ClientConfig::builder_with_provider(Arc::new(
            rustls::crypto::aws_lc_rs::default_provider(),
        ))
        .with_safe_default_protocol_versions()
        .map_err(|_| NetworkError::Initialization)?
        .with_root_certificates(roots)
        .with_no_client_auth();
        let http = reqwest::Client::builder()
            .tls_backend_preconfigured(tls)
            .https_only(base.scheme() == "https")
            .redirect(reqwest::redirect::Policy::none())
            .referer(false)
            .retry(reqwest::retry::never())
            .no_proxy()
            .connect_timeout(config.connect_timeout)
            .timeout(config.attempt_timeout)
            .pool_max_idle_per_host(config.max_in_flight)
            .build()
            .map_err(|_| NetworkError::Initialization)?;
        let in_flight = Semaphore::new(config.max_in_flight);
        let cache = config.cache.map(ResponseCache::new);
        Ok(Self {
            inner: Arc::new(ClientInner {
                http,
                base,
                config,
                connectivity: AtomicU8::new(Connectivity::Unknown as u8),
                in_flight,
                cache,
            }),
            bearer_token: None,
        })
    }

    /// Hook for an already available token. Resolve secure storage and refresh outside it.
    pub fn with_bearer_token_provider(
        mut self,
        provider: impl Fn() -> Option<BearerToken> + Send + Sync + 'static,
    ) -> Self {
        self.bearer_token = Some(Arc::new(provider));
        self
    }

    pub fn set_connectivity(&self, connectivity: Connectivity) {
        self.inner
            .connectivity
            .store(connectivity as u8, Ordering::Relaxed);
    }

    pub fn connectivity(&self) -> Connectivity {
        match self.inner.connectivity.load(Ordering::Relaxed) {
            state if state == Connectivity::Online as u8 => Connectivity::Online,
            state if state == Connectivity::Offline as u8 => Connectivity::Offline,
            _ => Connectivity::Unknown,
        }
    }

    /// Uses the live response size limit and JSON decoder for an application-owned fixture.
    pub fn decode_local_json<T: DeserializeOwned>(&self, bytes: &[u8]) -> Result<T, NetworkError> {
        let limit = self.inner.config.max_response_bytes;
        if bytes.len() > limit {
            return Err(NetworkError::ResponseTooLarge { limit });
        }
        decode_json(bytes)
    }

    pub async fn get_json<T: DeserializeOwned>(
        &self,
        endpoint: &Endpoint,
        query: &impl Serialize,
        options: ReadOptions,
        cancellation: &CancellationToken,
    ) -> Result<T, NetworkError> {
        check_cancellation(cancellation)?;
        let auth = match options.access {
            Access::Bearer => Authentication::Bearer,
            Access::Anonymous | Access::PublicCache => Authentication::Anonymous,
        };
        let request = self
            .request(Method::GET, endpoint, auth)?
            .query(query)
            .build()
            .map_err(|_| NetworkError::InvalidQuery)?;
        if request.url().as_str().len() > MAX_URL_BYTES {
            return Err(NetworkError::InvalidQuery);
        }
        let cache = self
            .inner
            .cache
            .as_ref()
            .filter(|_| options.access == Access::PublicCache);
        let pending_insert = if let Some(cache) = cache {
            let key = request.url().to_string();
            let (generation, cached) = cache.get(&key);
            if let Some(bytes) = cached {
                check_cancellation(cancellation)?;
                return decode_json(&bytes);
            }
            Some((cache, generation, key))
        } else {
            None
        };
        let response = self.execute(request, options.retry, cancellation).await?;
        let value = decode_json(&response.body)?;
        if let (Some((cache, generation, key)), Some(expires_at)) =
            (pending_insert, response.expires_at)
        {
            cache.insert(generation, key, response.body, expires_at);
        }
        Ok(value)
    }

    pub async fn write_json<T: DeserializeOwned>(
        &self,
        method: WriteMethod,
        endpoint: &Endpoint,
        body: &impl Serialize,
        auth: Authentication,
        cancellation: &CancellationToken,
    ) -> Result<T, NetworkError> {
        check_cancellation(cancellation)?;
        self.check_connectivity()?;
        let body = encode_json(body, self.inner.config.max_request_bytes)?;
        let request = self
            .request(method.into(), endpoint, auth)?
            .header(CONTENT_TYPE, "application/json")
            .body(body)
            .build()
            .map_err(|_| NetworkError::RequestEncoding)?;
        let response = self.execute(request, false, cancellation).await?;
        if response.body.is_empty()
            && matches!(
                response.status,
                StatusCode::NO_CONTENT | StatusCode::RESET_CONTENT
            )
        {
            return decode_json(b"null");
        }
        decode_json(&response.body)
    }

    fn request(
        &self,
        method: Method,
        endpoint: &Endpoint,
        auth: Authentication,
    ) -> Result<reqwest::RequestBuilder, NetworkError> {
        let url = endpoint.resolve(&self.inner.base)?;
        let mut request = self
            .inner
            .http
            .request(method, url)
            .header(ACCEPT, "application/json");
        if auth == Authentication::Bearer {
            if self.inner.base.scheme() != "https" {
                return Err(NetworkError::InsecureAuthentication);
            }
            self.check_connectivity()?;
            let token = self
                .bearer_token
                .as_ref()
                .and_then(|get| get())
                .ok_or(NetworkError::AuthenticationUnavailable)?;
            request = request.header(AUTHORIZATION, token.0);
        }
        Ok(request)
    }

    fn check_connectivity(&self) -> Result<(), NetworkError> {
        if self.connectivity() == Connectivity::Offline {
            return Err(NetworkError::Offline);
        }
        Ok(())
    }

    async fn execute(
        &self,
        request: Request,
        retry: bool,
        cancellation: &CancellationToken,
    ) -> Result<ResponseBody, NetworkError> {
        check_cancellation(cancellation)?;
        self.check_connectivity()?;
        let _permit = self
            .inner
            .in_flight
            .try_acquire()
            .map_err(|_| NetworkError::Busy)?;
        tokio::select! {
            biased;
            _ = cancellation.cancelled() => Err(NetworkError::Cancelled),
            result = tokio::time::timeout(self.inner.config.operation_timeout, self.run(request, retry)) => {
                result.map_err(|_| NetworkError::Timeout)?
            }
        }
    }

    async fn run(&self, mut request: Request, retry: bool) -> Result<ResponseBody, NetworkError> {
        let policy = self.inner.config.retry;
        let retry = retry && request.method() == Method::GET;
        let mut attempt = 1;
        loop {
            self.check_connectivity()?;
            let next_request = (retry && attempt < policy.max_attempts)
                .then(|| request.try_clone())
                .flatten();
            match self.send(request).await {
                Ok(response) => return Ok(response),
                Err(failure) => {
                    let Some(next) = next_request else {
                        return Err(failure.error);
                    };
                    let Some(delay) = failure
                        .retry_after
                        .and_then(|after| policy.delay(attempt, after))
                    else {
                        return Err(failure.error);
                    };
                    tokio::time::sleep(delay).await;
                    request = next;
                    attempt += 1;
                }
            }
        }
    }

    async fn send(&self, request: Request) -> Result<ResponseBody, AttemptFailure> {
        let invalidate = self
            .inner
            .cache
            .as_ref()
            .filter(|_| !request.method().is_safe());
        let mut response = self
            .inner
            .http
            .execute(request)
            .await
            .map_err(AttemptFailure::transport)?;
        if !response.status().is_success() {
            return Err(AttemptFailure::status(&response));
        }
        if let Some(cache) = invalidate {
            cache.invalidate(response.url().as_str());
        }
        let limit = self.inner.config.max_response_bytes;
        if response
            .content_length()
            .is_some_and(|length| length > limit as u64)
        {
            return Err(AttemptFailure::too_large(limit));
        }
        let expires_at = self
            .inner
            .config
            .cache
            .and_then(|cache| cache::expires_at(&response, cache.ttl));
        let status = response.status();
        let mut body = Vec::new();
        while let Some(chunk) = response.chunk().await.map_err(AttemptFailure::transport)? {
            if chunk.len() > limit - body.len() {
                return Err(AttemptFailure::too_large(limit));
            }
            body.extend_from_slice(&chunk);
        }
        Ok(ResponseBody {
            body,
            status,
            expires_at,
        })
    }
}

struct ResponseBody {
    body: Vec<u8>,
    status: StatusCode,
    expires_at: Option<Instant>,
}

struct AttemptFailure {
    error: NetworkError,
    retry_after: Option<Duration>,
}

impl AttemptFailure {
    fn transport(error: reqwest::Error) -> Self {
        if error.is_timeout() {
            return Self {
                error: NetworkError::Timeout,
                retry_after: Some(Duration::ZERO),
            };
        }
        Self {
            error: NetworkError::Transport,
            retry_after: None,
        }
    }

    fn status(response: &Response) -> Self {
        let status = response.status();
        let retry_after = match status.as_u16() {
            408 | 429 | 502..=504 => retry_after(response),
            _ => None,
        };
        Self {
            error: NetworkError::HttpStatus {
                status: status.as_u16(),
            },
            retry_after,
        }
    }

    fn too_large(limit: usize) -> Self {
        Self {
            error: NetworkError::ResponseTooLarge { limit },
            retry_after: None,
        }
    }
}

fn retry_after(response: &Response) -> Option<Duration> {
    let mut values = response.headers().get_all(RETRY_AFTER).iter();
    let Some(value) = values.next() else {
        return Some(Duration::ZERO);
    };
    if values.next().is_some() {
        return None;
    }
    value.to_str().ok()?.parse().ok().map(Duration::from_secs)
}

fn check_cancellation(cancellation: &CancellationToken) -> Result<(), NetworkError> {
    if cancellation.is_cancelled() {
        return Err(NetworkError::Cancelled);
    }
    Ok(())
}

fn decode_json<T: DeserializeOwned>(bytes: &[u8]) -> Result<T, NetworkError> {
    serde_json::from_slice(bytes).map_err(|_| NetworkError::InvalidResponse)
}

fn encode_json(body: &impl Serialize, limit: usize) -> Result<Vec<u8>, NetworkError> {
    let mut writer = BoundedJson {
        bytes: Vec::new(),
        limit,
        exceeded: false,
    };
    serde_json::to_writer(&mut writer, body).map_err(|_| {
        if writer.exceeded {
            NetworkError::RequestTooLarge { limit }
        } else {
            NetworkError::RequestEncoding
        }
    })?;
    Ok(writer.bytes)
}

struct BoundedJson {
    bytes: Vec<u8>,
    limit: usize,
    exceeded: bool,
}

impl Write for BoundedJson {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        if bytes.len() > self.limit - self.bytes.len() {
            self.exceeded = true;
            return Err(io::Error::other("request body limit exceeded"));
        }
        self.bytes.extend_from_slice(bytes);
        Ok(bytes.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}
