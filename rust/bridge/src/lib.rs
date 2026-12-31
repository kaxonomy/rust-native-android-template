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
use native_ui::{Environment, Event, Kind, Node, Op, TreeError, reconcile};
use protocol::{Body, Error, Frame, Request};

#[derive(Default)]
pub struct Session {
    app: Option<App>,
    environment: Environment,
    tree: Option<Node>,
    epoch: u32,
    revision: u32,
    serial: u32,
    reply: Vec<u8>,
}

impl Session {
    pub fn exchange(&mut self, bytes: &[u8]) -> Result<&[u8], Error> {
        let Request {
            epoch,
            base,
            serial,
            body,
        } = protocol::decode(bytes)?;
        if serial <= self.serial {
            return Err(Error::Stale);
        }

        // Consume the serial before invoking user code. If a patch cannot be encoded,
        // require a new mount rather than dispatching a side effect twice.
        let mut edits = Vec::new();
        let dirty = match body {
            Body::Mount(env, saved) => {
                if epoch <= self.epoch {
                    return Err(Error::Stale);
                }
                self.serial = serial;
                if self.app.is_none() {
                    // A stale Android task may outlive an app update. Discard only the
                    // incompatible transient snapshot. Persistent data has its own schema.
                    self.app = Some(App::restore(&saved).unwrap_or_else(|| {
                        tracing::warn!("incompatible transient state");
                        App::default()
                    }));
                }
                self.environment = env;
                self.tree = None;
                true
            }
            Body::Batch(events) => {
                if self.epoch != epoch || self.revision != base {
                    return Err(Error::Stale);
                }
                self.serial = serial;
                let app = self.app.as_mut().ok_or(Error::State)?;
                let mounted = self.tree.as_ref().ok_or(Error::State)?;
                let mut dirty = false;
                for event in events {
                    if !mounted.accepts(&event) {
                        continue;
                    }
                    if let Event::Edit(id, _) = event
                        && !edits.contains(&id)
                    {
                        edits.push(id);
                    }
                    dirty |= app.update(event);
                }
                dirty
            }
        };

        let app = self.app.as_ref().ok_or(Error::State)?;
        let previous = self.tree.take();
        let next = dirty.then(|| app.view(&self.environment));
        let mut operations = if let Some(tree) = &next {
            reconcile(previous.as_ref(), tree).map_err(|error| {
                tracing::error!(reason = %error, "invalid declaration");
                match error {
                    TreeError::Payload | TreeError::Operations => Error::Oversized,
                    _ => Error::State,
                }
            })?
        } else {
            Vec::new()
        };

        // Even a rejected edit needs an acknowledgment if native composition has
        // advanced beyond the last accepted declaration.
        let tree = next.as_ref().or(previous.as_ref()).ok_or(Error::State)?;
        for id in edits {
            if let Some(node) = tree.find(id)
                && matches!(
                    node.kind,
                    Kind::TextField | Kind::SearchField | Kind::PasswordField
                )
                && !operations
                    .iter()
                    .any(|op| matches!(op, Op::UpdateText(target, _) if *target == id))
            {
                operations.push(Op::UpdateText(id, node.text.clone()));
            }
        }
        let frame = Frame {
            epoch,
            base,
            revision: base + 1,
            serial,
            can_go_back: false,
            snapshot: app.snapshot().map_err(|_| Error::State)?,
            operations,
        };
        protocol::encode_into(&frame, &mut self.reply)?;
        self.tree = next.or(previous);
        self.epoch = epoch;
        self.revision = frame.revision;
        Ok(&self.reply)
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
        SESSION.with_borrow_mut(|session| match session.exchange(&bytes) {
            Ok(reply) => env.byte_array_from_slice(reply),
            Err(error) => {
                tracing::warn!(code = error as u8, "bridge request rejected");
                env.byte_array_from_slice(&error.packet())
            }
        })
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
