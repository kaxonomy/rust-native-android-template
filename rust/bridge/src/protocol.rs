//! JNI-independent wire contract. Postcard enum order is part of the ABI.
use native_ui::{Environment, Event, MAX_FRAME, MAX_OPERATIONS, MAX_TEXT, Op};
use serde::{Deserialize, Serialize};
use thiserror::Error;

pub const VERSION: u8 = 1;
pub const MAX_REQUEST: usize = 128 * 1024;
pub const MAX_SNAPSHOT: usize = 48 * 1024;
const MAX_ACTIONS: usize = 64;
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
    Mount(
        Environment,
        #[serde(deserialize_with = "snapshot_bytes")] Vec<u8>,
    ),
    Batch(Vec<Event>),
}

fn snapshot_bytes<'de, D: serde::Deserializer<'de>>(reader: D) -> Result<Vec<u8>, D::Error> {
    // Deserialize as a borrowed slice so a bogus length cannot reserve memory.
    <&[u8]>::deserialize(reader).map(<[u8]>::to_vec)
}

#[derive(Debug, Serialize, Deserialize)]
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
    // A Vec length prefix can claim many more bytes than the packet contains.
    // Inspect the batch count before Serde can reserve any events.
    let ((_, _, _, kind), contents) =
        postcard::take_from_bytes::<(u32, u32, u32, u32)>(body).map_err(|_| Error::Malformed)?;
    if kind == 1 {
        let (count, _) =
            postcard::take_from_bytes::<u32>(contents).map_err(|_| Error::Malformed)?;
        if count as usize > MAX_ACTIONS {
            return Err(Error::Oversized);
        }
    }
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
            for event in events {
                match event {
                    _ if event.target().is_some_and(|n| !id(n)) => return Err(Error::Malformed),
                    Event::Platform(reply) if reply.validate().is_err() => {
                        return Err(Error::Malformed);
                    }
                    Event::Appearance(dark, light) if *dark > 0xffffff || *light > 0xffffff => {
                        return Err(Error::Malformed);
                    }
                    Event::Select(_, value) if *value > i32::MAX as u32 => {
                        return Err(Error::Malformed);
                    }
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
    let mut out = Vec::new();
    encode_into(frame, &mut out)?;
    Ok(out)
}

/// Reuse the worker's allocation for small frames. Release large list buffers on the next exchange.
pub fn encode_into(frame: &Frame, out: &mut Vec<u8>) -> Result<(), Error> {
    if frame.snapshot.len() > MAX_SNAPSHOT || frame.operations.len() > MAX_OPERATIONS {
        return Err(Error::Oversized);
    }
    if frame
        .operations
        .iter()
        .any(|op| matches!(op, Op::Platform(call) if call.validate().is_err()))
    {
        return Err(Error::State);
    }
    out.clear();
    if out.capacity() > MAX_REQUEST {
        out.shrink_to(4096);
    }
    postcard::serialize_with_flavor(&(HEADER, FRAME, frame), FrameBuffer(out)).map_err(|error| {
        match error {
            postcard::Error::SerializeBufferFull => Error::Oversized,
            _ => Error::State,
        }
    })
}

struct FrameBuffer<'a>(&'a mut Vec<u8>);

impl postcard::ser_flavors::Flavor for FrameBuffer<'_> {
    type Output = ();

    fn try_push(&mut self, byte: u8) -> postcard::Result<()> {
        if self.0.len() == MAX_FRAME {
            return Err(postcard::Error::SerializeBufferFull);
        }
        self.0.push(byte);
        Ok(())
    }

    fn try_extend(&mut self, data: &[u8]) -> postcard::Result<()> {
        if data.len() > MAX_FRAME - self.0.len() {
            return Err(postcard::Error::SerializeBufferFull);
        }
        self.0.extend_from_slice(data);
        Ok(())
    }

    fn finalize(self) -> postcard::Result<()> {
        Ok(())
    }
}
