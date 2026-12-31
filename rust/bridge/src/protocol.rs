//! JNI-independent wire contract. Postcard enum order is part of the ABI.
use native_ui::{Environment, Event, Op};
use serde::{Deserialize, Serialize};
use thiserror::Error;

pub const VERSION: u8 = 1;
pub const MAX_REQUEST: usize = 128 * 1024;
pub const MAX_SNAPSHOT: usize = 48 * 1024;
const MAX_FRAME: usize = 128 * 1024;
const MAX_TEXT: usize = 8192;
const MAX_ACTIONS: usize = 64;
const MAX_OPERATIONS: usize = 4096;
const HEADER: [u8; 3] = [b'R', b'N', VERSION];
const REQUEST: u8 = 0;
const FRAME: u8 = 1;
const ERROR: u8 = 2;

#[derive(Clone, Copy, Debug, Error, PartialEq, Eq)]
#[repr(u8)]
pub enum Error {
    #[error("malformed bridge packet")]
    Malformed = 1,
    #[error("unsupported bridge version")]
    Incompatible = 2,
    #[error("stale renderer transaction")]
    Stale = 3,
    #[error("invalid application state")]
    State = 4,
    #[error("bridge capacity exceeded")]
    Oversized = 5,
}

impl Error {
    pub fn packet(self) -> [u8; 5] {
        [HEADER[0], HEADER[1], VERSION, ERROR, self as u8]
    }
}

#[derive(Debug, Deserialize, Serialize, PartialEq, Eq)]
pub struct Request {
    pub epoch: u32,
    pub base: u32,
    pub serial: u32,
    pub body: Body,
}

#[derive(Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Body {
    Mount(Environment, Vec<u8>),
    Batch(Vec<Event>),
}

#[derive(Debug, Serialize)]
pub struct Frame {
    pub epoch: u32,
    pub base: u32,
    pub revision: u32,
    pub serial: u32,
    pub can_go_back: bool,
    pub snapshot: Vec<u8>,
    pub operations: Vec<Op>,
}

const fn id(n: u32) -> bool {
    n != 0 && n <= i32::MAX as u32
}

pub fn decode(bytes: &[u8]) -> Result<Request, Error> {
    if bytes.len() > MAX_REQUEST {
        return Err(Error::Oversized);
    }
    if bytes.len() < 4 || bytes[..2] != HEADER[..2] || bytes[3] != REQUEST {
        return Err(Error::Malformed);
    }
    if bytes[2] != VERSION {
        return Err(Error::Incompatible);
    }
    let body = &bytes[4..];
    let (request, tail) =
        postcard::take_from_bytes::<Request>(body).map_err(|_| Error::Malformed)?;
    if !tail.is_empty()
        || !id(request.epoch)
        || !id(request.serial)
        || request.base >= i32::MAX as u32
    {
        return Err(Error::Malformed);
    }
    match &request.body {
        Body::Mount(env, snapshot) => {
            if request.base != 0 {
                return Err(Error::Stale);
            }
            if snapshot.len() > MAX_SNAPSHOT
                || [
                    &env.name,
                    &env.files_dir,
                    &env.language,
                    &env.version,
                    &env.modules,
                    &env.link,
                ]
                .into_iter()
                .any(|s| s.len() > MAX_TEXT)
            {
                return Err(Error::Oversized);
            }
        }
        Body::Batch(events) => {
            if events.len() > MAX_ACTIONS {
                return Err(Error::Oversized);
            }
            for event in events {
                match event {
                    Event::Tap(n) | Event::Edit(n, _) if !id(*n) => return Err(Error::Malformed),
                    Event::Edit(_, s) | Event::Link(s) if s.len() > MAX_TEXT => {
                        return Err(Error::Oversized);
                    }
                    _ => {}
                }
            }
        }
    }
    // Reject overlong integers and any alternate representation of the same message.
    if postcard::to_allocvec(&request).map_err(|_| Error::Malformed)? != body {
        return Err(Error::Malformed);
    }
    Ok(request)
}

pub fn encode(frame: &Frame) -> Result<Vec<u8>, Error> {
    if frame.snapshot.len() > MAX_SNAPSHOT || frame.operations.len() > MAX_OPERATIONS {
        return Err(Error::Oversized);
    }
    let bytes = postcard::to_allocvec(&(HEADER, FRAME, frame)).map_err(|_| Error::State)?;
    if bytes.len() > MAX_FRAME {
        return Err(Error::Oversized);
    }
    Ok(bytes)
}
