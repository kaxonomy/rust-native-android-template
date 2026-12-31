use serde::{Deserialize, Serialize, de::DeserializeOwned};

use crate::{CancellationToken, Endpoint, NetworkClient, NetworkError, ReadOptions};

const MAX_PAGES: usize = 100;
const MAX_CURSOR_BYTES: usize = 512;

/// An application's cursor-paginated JSON response.
#[derive(Debug, Deserialize)]
pub struct Page<T> {
    pub items: Vec<T>,
    pub next_cursor: Option<String>,
}

/// Tracks bounded progress and rejects cursors that would revisit a page.
pub struct Pagination {
    max_pages: usize,
    cursors: Vec<String>,
    finished: bool,
}

impl Pagination {
    pub fn new(max_pages: usize) -> Result<Self, NetworkError> {
        if !(1..=MAX_PAGES).contains(&max_pages) {
            return Err(NetworkError::InvalidConfiguration);
        }
        Ok(Self {
            max_pages,
            cursors: Vec::new(),
            finished: false,
        })
    }
}

#[derive(Serialize)]
struct CursorQuery<'a> {
    #[serde(skip_serializing_if = "Option::is_none")]
    cursor: Option<&'a str>,
}

impl NetworkClient {
    /// Fetches a page. Reuse the same endpoint and access policy throughout a pagination session.
    /// Returns `None` after the final page. A failed request leaves pagination progress intact.
    pub async fn next_page<T: DeserializeOwned>(
        &self,
        endpoint: &Endpoint,
        pagination: &mut Pagination,
        options: ReadOptions,
        cancellation: &CancellationToken,
    ) -> Result<Option<Page<T>>, NetworkError> {
        if pagination.finished {
            return Ok(None);
        }
        if pagination.cursors.len() >= pagination.max_pages {
            return Err(NetworkError::PaginationLimit);
        }
        let query = CursorQuery {
            cursor: pagination.cursors.last().map(String::as_str),
        };
        let page: Page<T> = self
            .get_json(endpoint, &query, options, cancellation)
            .await?;
        if let Some(next) = &page.next_cursor {
            if next.is_empty()
                || next.len() > MAX_CURSOR_BYTES
                || next.chars().any(char::is_control)
                || pagination.cursors.contains(next)
            {
                return Err(NetworkError::InvalidCursor);
            }
            pagination.cursors.push(next.clone());
        } else {
            pagination.finished = true;
        }
        Ok(Some(page))
    }
}
