//! Exercise the configured HTTP response decoder without opening a connection.
use crate::network::{ClientConfig, NetworkClient, NetworkError};
use serde::Deserialize;

#[derive(Default)]
pub(crate) struct Sample {
    client: Option<NetworkClient>,
}

#[derive(Deserialize)]
struct Example {
    label: String,
}

impl Sample {
    pub fn label(&mut self) -> Result<String, NetworkError> {
        let client = match &self.client {
            Some(client) => client,
            None => self.client.insert(NetworkClient::new(
                "https://example.invalid/",
                ClientConfig::default(),
            )?),
        };
        let value: Example = client.decode_local_json(include_bytes!("sample.json"))?;
        Ok(value.label)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_response_uses_a_reusable_client_without_a_runtime_or_server() {
        let mut sample = Sample::default();
        assert_eq!(sample.label().unwrap(), "Rust");
        assert_eq!(sample.label().unwrap(), "Rust");
    }
}
