use std::collections::VecDeque;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use reqwest::header::{AGE, CACHE_CONTROL, SET_COOKIE, VARY};
use reqwest::{Response, StatusCode};

use crate::NetworkError;

/// Bounds for an in-memory cache of explicitly public, fresh responses.
#[derive(Clone, Copy, Debug)]
pub struct CacheConfig {
    pub max_entries: usize,
    /// Maximum total URL and response body bytes retained by the cache.
    pub max_bytes: usize,
    pub ttl: Duration,
}

impl Default for CacheConfig {
    fn default() -> Self {
        Self {
            max_entries: 32,
            max_bytes: 4 * 1024 * 1024,
            ttl: Duration::from_secs(60),
        }
    }
}

impl CacheConfig {
    pub(crate) fn validate(self) -> Result<(), NetworkError> {
        if !(1..=256).contains(&self.max_entries)
            || !(1..=16 * 1024 * 1024).contains(&self.max_bytes)
            || self.ttl.is_zero()
            || self.ttl > Duration::from_secs(24 * 60 * 60)
        {
            return Err(NetworkError::InvalidConfiguration);
        }
        Ok(())
    }
}

pub(crate) struct ResponseCache {
    config: CacheConfig,
    state: Mutex<CacheState>,
}

#[derive(Default)]
struct CacheState {
    entries: VecDeque<CacheEntry>,
    bytes: usize,
    generation: u64,
}

struct CacheEntry {
    key: String,
    body: Arc<[u8]>,
    expires_at: Instant,
}

impl CacheEntry {
    fn len(&self) -> usize {
        self.key.len() + self.body.len()
    }
}

impl CacheState {
    fn remove(&mut self, index: usize) -> Option<CacheEntry> {
        let entry = self.entries.remove(index)?;
        self.bytes -= entry.len();
        Some(entry)
    }
}

impl ResponseCache {
    pub(crate) fn new(config: CacheConfig) -> Self {
        Self {
            config,
            state: Mutex::default(),
        }
    }

    pub(crate) fn get(&self, key: &str) -> (u64, Option<Arc<[u8]>>) {
        let mut state = self.lock();
        (state.generation, Self::get_entry(&mut state, key))
    }

    fn get_entry(state: &mut CacheState, key: &str) -> Option<Arc<[u8]>> {
        let index = state.entries.iter().position(|entry| entry.key == key)?;
        let entry = state.remove(index)?;
        if entry.expires_at <= Instant::now() {
            return None;
        }
        let body = Arc::clone(&entry.body);
        state.bytes += entry.len();
        state.entries.push_back(entry);
        Some(body)
    }

    pub(crate) fn insert(&self, generation: u64, key: String, body: Vec<u8>, expires_at: Instant) {
        let size = key.len() + body.len();
        if size > self.config.max_bytes || expires_at <= Instant::now() {
            return;
        }
        let new_entry = CacheEntry {
            key,
            body: body.into(),
            expires_at,
        };
        let mut state = self.lock();
        if generation != state.generation {
            return;
        }
        if let Some(index) = state
            .entries
            .iter()
            .position(|entry| entry.key == new_entry.key)
        {
            state.remove(index);
        }
        while state.entries.len() >= self.config.max_entries
            || state.bytes + size > self.config.max_bytes
        {
            state.remove(0);
        }
        state.bytes += size;
        state.entries.push_back(new_entry);
    }

    pub(crate) fn invalidate(&self, resource: &str) {
        let mut state = self.lock();
        // One generation protects in-flight reads without keeping a history of written URLs.
        state.generation = state.generation.wrapping_add(1);
        let mut removed_bytes = 0;
        state.entries.retain(|entry| {
            if entry.key.split('?').next() == Some(resource) {
                removed_bytes += entry.len();
                false
            } else {
                true
            }
        });
        state.bytes -= removed_bytes;
    }

    fn lock(&self) -> MutexGuard<'_, CacheState> {
        self.state
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }
}

pub(crate) fn expires_at(response: &Response, ttl: Duration) -> Option<Instant> {
    if response.status() != StatusCode::OK {
        return None;
    }
    let headers = response.headers();
    if headers.contains_key(VARY) || headers.contains_key(SET_COOKIE) {
        return None;
    }
    let mut public = false;
    let mut max_age = None;
    for value in headers.get_all(CACHE_CONTROL) {
        let value = value.to_str().ok()?;
        // A quoted extension can contain commas. Treat that syntax as ineligible.
        if value.contains('"') {
            return None;
        }
        for directive in value.split(',') {
            let (name, value) = directive
                .trim()
                .split_once('=')
                .unwrap_or((directive.trim(), ""));
            let name = name.trim();
            if ["private", "no-cache", "no-store"]
                .iter()
                .any(|private| name.eq_ignore_ascii_case(private))
            {
                return None;
            }
            if directive.trim().eq_ignore_ascii_case("public") {
                public = true;
            }
            if name.eq_ignore_ascii_case("max-age") {
                if max_age.is_some() {
                    return None;
                }
                max_age = Some(value.trim().parse::<u64>().ok()?);
            }
        }
    }
    if !public {
        return None;
    }
    let mut ages = headers.get_all(AGE).iter();
    let age = match ages.next() {
        None => 0,
        Some(value) => value.to_str().ok()?.parse::<u64>().ok()?,
    };
    if ages.next().is_some() {
        return None;
    }
    let remaining = Duration::from_secs(max_age?.checked_sub(age)?).min(ttl);
    Instant::now().checked_add(remaining)
}
