//! JNI work and application state stay on the owning ViewModel's serial worker.
pub mod protocol;

use std::cell::RefCell;

use application::App;
use jni::{
    EnvUnowned,
    errors::ThrowRuntimeExAndDefault,
    jni_mangle,
    objects::{JByteArray, JObject},
};
use protocol::{Body, Error, Frame, Request};

#[derive(Default)]
pub struct Session {
    app: Option<App>,
    epoch: u32,
    revision: u32,
    serial: u32,
}

impl Session {
    pub fn exchange(&mut self, bytes: &[u8]) -> Result<Vec<u8>, Error> {
        let Request {
            epoch,
            base,
            serial,
            body,
        } = protocol::decode(bytes)?;
        if serial <= self.serial {
            return Err(Error::Stale);
        }
        let operations = match body {
            Body::Mount(env, saved) => {
                if epoch <= self.epoch {
                    return Err(Error::Stale);
                }
                if self.app.is_none() {
                    self.app = Some(App::restore(&saved).ok_or(Error::State)?);
                }
                self.app.as_ref().ok_or(Error::State)?.mount(&env)
            }
            Body::Batch(events) => {
                if self.epoch != epoch || self.revision != base {
                    return Err(Error::Stale);
                }
                self.app.as_mut().ok_or(Error::State)?.update(events)
            }
        };
        let snapshot = self
            .app
            .as_ref()
            .ok_or(Error::State)?
            .snapshot()
            .map_err(|_| Error::State)?;
        let frame = Frame {
            epoch,
            base,
            revision: base + 1,
            serial,
            can_go_back: false,
            snapshot,
            operations,
        };
        let reply = protocol::encode(&frame)?;
        self.epoch = epoch;
        self.revision = frame.revision;
        self.serial = serial;
        Ok(reply)
    }
}

thread_local! {
    static SESSION: RefCell<Session> = RefCell::new(Session::default());
}

#[jni_mangle("dev.rustnative.renderer.NativeBridge")]
pub fn version<'local>(mut env: EnvUnowned<'local>, _this: JObject<'local>) -> i32 {
    env.with_env(|_| -> jni::errors::Result<_> { Ok(i32::from(protocol::VERSION)) })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("dev.rustnative.renderer.NativeBridge")]
pub fn exchange<'local>(
    mut env: EnvUnowned<'local>,
    _this: JObject<'local>,
    request: JByteArray<'local>,
) -> JByteArray<'local> {
    env.with_env(|env| -> jni::errors::Result<_> {
        if request.len(env)? > protocol::MAX_REQUEST {
            return env.byte_array_from_slice(&Error::Oversized.packet());
        }
        let bytes = env.convert_byte_array(request)?;
        let response = SESSION.with_borrow_mut(|session| session.exchange(&bytes));
        match response {
            Ok(reply) => env.byte_array_from_slice(&reply),
            Err(error) => {
                tracing::warn!(code = error as u8, "bridge request rejected");
                env.byte_array_from_slice(&error.packet())
            }
        }
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("dev.rustnative.renderer.NativeBridge")]
pub fn close<'local>(mut env: EnvUnowned<'local>, _this: JObject<'local>) {
    env.with_env(|_| -> jni::errors::Result<()> {
        SESSION.with_borrow_mut(|session| *session = Session::default());
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
