//! Portable platform calls and replies. Field and variant order is part of the wire protocol.
#![forbid(unsafe_code)]

use std::fmt;

use serde::{Deserialize, Serialize};

pub const MAX_PAYLOAD_BYTES: usize = 8192;

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub struct ServiceCall {
    pub ticket: u32,
    pub service: Service,
}

#[derive(Clone, Deserialize, Serialize, PartialEq, Eq)]
pub enum Service {
    Permission(String),
    Notify(String, String),
    Clipboard(String),
    Haptic,
    PickFile(String),
    Camera(String),
    Share(String),
    OpenUrl(String),
    Keyboard(bool),
    SystemBars(bool),
    DeviceInfo,
    Connectivity,
    Background(String),
    SecurePut(String, Vec<u8>),
    SecureGet(String),
    SecureDelete(String),
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub struct ServiceReply {
    pub ticket: u32,
    pub outcome: Outcome,
}

#[derive(Clone, Deserialize, Serialize, PartialEq, Eq)]
pub enum Outcome {
    Done,
    Flag(bool),
    Text(String),
    Bytes(Vec<u8>),
    Failed(Failure),
}

#[derive(Clone, Copy, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Failure {
    Disabled,
    Denied,
    Cancelled,
    Unsupported,
    Invalid,
    Busy,
    Missing,
    Unavailable,
}

impl ServiceCall {
    /// Check wire limits. The receiving platform applies its own capability and input policy.
    pub fn validate(&self) -> Result<(), Failure> {
        validate_ticket(self.ticket)?;
        match &self.service {
            Service::Permission(text)
            | Service::Clipboard(text)
            | Service::PickFile(text)
            | Service::Camera(text)
            | Service::Share(text)
            | Service::OpenUrl(text)
            | Service::Background(text)
            | Service::SecureGet(text)
            | Service::SecureDelete(text) => validate_size(text.len()),
            Service::Notify(title, message) => {
                validate_size(title.len())?;
                validate_size(message.len())
            }
            Service::SecurePut(key, value) => {
                validate_size(key.len())?;
                validate_size(value.len())
            }
            Service::Haptic
            | Service::Keyboard(_)
            | Service::SystemBars(_)
            | Service::DeviceInfo
            | Service::Connectivity => Ok(()),
        }
    }
}

impl ServiceReply {
    /// Check wire limits before forwarding a reply to application code.
    pub fn validate(&self) -> Result<(), Failure> {
        validate_ticket(self.ticket)?;
        self.outcome.validate()
    }
}

impl Outcome {
    fn validate(&self) -> Result<(), Failure> {
        match self {
            Self::Text(text) => validate_size(text.len()),
            Self::Bytes(bytes) => validate_size(bytes.len()),
            Self::Done | Self::Flag(_) | Self::Failed(_) => Ok(()),
        }
    }
}

fn validate_ticket(ticket: u32) -> Result<(), Failure> {
    if (1..=i32::MAX as u32).contains(&ticket) {
        Ok(())
    } else {
        Err(Failure::Invalid)
    }
}

fn validate_size(bytes: usize) -> Result<(), Failure> {
    if bytes <= MAX_PAYLOAD_BYTES {
        Ok(())
    } else {
        Err(Failure::Invalid)
    }
}

impl fmt::Debug for Service {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(match self {
            Self::Permission(_) => "Permission(..)",
            Self::Notify(..) => "Notify(..)",
            Self::Clipboard(_) => "Clipboard(..)",
            Self::Haptic => "Haptic",
            Self::PickFile(_) => "PickFile(..)",
            Self::Camera(_) => "Camera(..)",
            Self::Share(_) => "Share(..)",
            Self::OpenUrl(_) => "OpenUrl(..)",
            Self::Keyboard(_) => "Keyboard(..)",
            Self::SystemBars(_) => "SystemBars(..)",
            Self::DeviceInfo => "DeviceInfo",
            Self::Connectivity => "Connectivity",
            Self::Background(_) => "Background(..)",
            Self::SecurePut(..) => "SecurePut(..)",
            Self::SecureGet(_) => "SecureGet(..)",
            Self::SecureDelete(_) => "SecureDelete(..)",
        })
    }
}

impl fmt::Debug for Outcome {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Done => formatter.write_str("Done"),
            Self::Flag(_) => formatter.write_str("Flag(..)"),
            Self::Text(_) => formatter.write_str("Text(..)"),
            Self::Bytes(_) => formatter.write_str("Bytes(..)"),
            Self::Failed(reason) => formatter.debug_tuple("Failed").field(reason).finish(),
        }
    }
}

/// Drives a caller-supplied script without a platform host or a call history.
pub struct MockServices<F> {
    script: F,
}

impl<F: FnMut(&ServiceCall) -> Option<Outcome>> MockServices<F> {
    /// The script receives each validated call. Return `None` when no reply was scripted.
    pub fn new(script: F) -> Self {
        Self { script }
    }

    /// Reports invalid calls and scripted outcomes as errors. An exhausted script replies
    /// with `Failed(Unavailable)` and the call's original ticket.
    pub fn dispatch(&mut self, call: &ServiceCall) -> Result<ServiceReply, Failure> {
        call.validate()?;
        let outcome = (self.script)(call).unwrap_or(Outcome::Failed(Failure::Unavailable));
        let reply = ServiceReply {
            ticket: call.ticket,
            outcome,
        };
        reply.validate()?;
        Ok(reply)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn calls_and_replies_require_positive_signed_tickets() {
        for (ticket, expected) in [
            (0, Err(Failure::Invalid)),
            (1, Ok(())),
            (i32::MAX as u32, Ok(())),
            (i32::MAX as u32 + 1, Err(Failure::Invalid)),
            (u32::MAX, Err(Failure::Invalid)),
        ] {
            let call = ServiceCall {
                ticket,
                service: Service::Haptic,
            };
            let reply = ServiceReply {
                ticket,
                outcome: Outcome::Done,
            };
            assert_eq!(call.validate(), expected);
            assert_eq!(reply.validate(), expected);
        }
    }

    #[test]
    fn call_strings_each_have_a_utf8_byte_limit() {
        let at_limit = "é".repeat(MAX_PAYLOAD_BYTES / 2);
        let over_limit = format!("{at_limit}!");

        for service in [
            Service::Permission(over_limit.clone()),
            Service::Notify(over_limit.clone(), String::new()),
            Service::Notify(String::new(), over_limit.clone()),
            Service::Clipboard(over_limit.clone()),
            Service::PickFile(over_limit.clone()),
            Service::Camera(over_limit.clone()),
            Service::Share(over_limit.clone()),
            Service::OpenUrl(over_limit.clone()),
            Service::Background(over_limit.clone()),
            Service::SecurePut(over_limit.clone(), Vec::new()),
            Service::SecureGet(over_limit.clone()),
            Service::SecureDelete(over_limit),
        ] {
            assert_eq!(
                ServiceCall { ticket: 1, service }.validate(),
                Err(Failure::Invalid)
            );
        }

        let call = ServiceCall {
            ticket: 1,
            service: Service::Notify(at_limit.clone(), at_limit),
        };
        assert_eq!(call.validate(), Ok(()));
    }

    #[test]
    fn secure_put_and_reply_payloads_observe_byte_limits() {
        let at_limit = "é".repeat(MAX_PAYLOAD_BYTES / 2);
        let over_limit = format!("{at_limit}!");
        for (text, expected) in [
            (String::new(), Ok(())),
            (at_limit, Ok(())),
            (over_limit, Err(Failure::Invalid)),
        ] {
            let bytes = vec![42; text.len()];
            let call = ServiceCall {
                ticket: 1,
                service: Service::SecurePut("test-key".into(), bytes.clone()),
            };
            for outcome in [Outcome::Bytes(bytes), Outcome::Text(text)] {
                assert_eq!(ServiceReply { ticket: 1, outcome }.validate(), expected);
            }
            assert_eq!(call.validate(), expected);
        }
    }

    #[test]
    fn debug_redacts_service_and_reply_payloads() {
        let private_text = "synthetic confidential payload";
        let private_bytes = vec![222, 173, 190, 239];
        for service in [
            Service::Clipboard(private_text.into()),
            Service::SecurePut(private_text.into(), private_bytes.clone()),
            Service::SecureGet(private_text.into()),
        ] {
            let call = ServiceCall {
                ticket: 42,
                service,
            };
            let debug = format!("{call:#?}");
            assert!(debug.contains("ticket: 42"));
            assert!(!debug.contains(private_text));
            assert!(!debug.contains("222"));
        }
        for outcome in [
            Outcome::Text(private_text.into()),
            Outcome::Bytes(private_bytes),
        ] {
            let reply = ServiceReply {
                ticket: 42,
                outcome,
            };
            let debug = format!("{reply:#?}");
            assert!(debug.contains("ticket: 42"));
            assert!(!debug.contains(private_text));
            assert!(!debug.contains("222"));
        }
    }

    #[test]
    fn mock_replays_script_in_order_and_reuses_call_tickets() {
        let mut script = [Outcome::Flag(true), Outcome::Failed(Failure::Disabled)].into_iter();
        let mut mock = MockServices::new(move |_| script.next());
        let mut call = ServiceCall {
            ticket: 0,
            service: Service::Connectivity,
        };
        assert_eq!(mock.dispatch(&call), Err(Failure::Invalid));

        for (ticket, outcome) in [
            (7, Outcome::Flag(true)),
            (8, Outcome::Failed(Failure::Disabled)),
            (9, Outcome::Failed(Failure::Unavailable)),
        ] {
            call.ticket = ticket;
            assert_eq!(mock.dispatch(&call), Ok(ServiceReply { ticket, outcome }));
        }
    }

    #[test]
    fn mock_rejects_oversized_scripted_reply() {
        let mut mock = MockServices::new(|call| match call.service {
            Service::SecureGet(_) => Some(Outcome::Bytes(vec![1; MAX_PAYLOAD_BYTES + 1])),
            _ => None,
        });
        let call = ServiceCall {
            ticket: 1,
            service: Service::SecureGet("test-key".into()),
        };
        assert_eq!(mock.dispatch(&call), Err(Failure::Invalid));
    }
}
