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
use native_design::Theme;
use native_ui::{Environment, Event, Kind, Node, Op, Property, TreeError, reconcile};
use protocol::{Body, Error, Frame, Request};

/// Install once, on the JNI worker. Third-party spans may include URLs or user input.
#[cfg(target_os = "android")]
fn initialize_logcat() {
    use std::sync::Once;
    use tracing_subscriber::{filter::Targets, layer::SubscriberExt};

    static INIT: Once = Once::new();
    INIT.call_once(|| {
        let Ok(logcat) = tracing_android::layer("NativeRuntime") else {
            return;
        };
        let level = if cfg!(debug_assertions) {
            tracing::Level::DEBUG
        } else {
            tracing::Level::WARN
        };
        let targets = Targets::new()
            .with_target("native_bridge", level)
            .with_target("native_app", level);
        // An embedding application may already have registered a subscriber.
        let _ = tracing::subscriber::set_global_default(
            tracing_subscriber::registry().with(targets).with(logcat),
        );
        tracing::debug!(protocol = protocol::VERSION, "JNI runtime ready");
    });
}

#[derive(Default)]
pub struct Session {
    app: Option<App>,
    environment: Environment,
    tree: Option<Node>,
    theme: Option<Theme>,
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
        let mut controls = Vec::new();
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
                self.app.as_mut().ok_or(Error::State)?.attach(&env);
                self.environment = env;
                self.tree = None;
                self.theme = None;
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
                    if let Event::Edit(id, _) | Event::Select(id, _) | Event::Toggle(id, _) = event
                        && !controls.contains(&id)
                    {
                        controls.push(id);
                    }
                    dirty |= app.update(event);
                }
                dirty
            }
        };

        let app = self.app.as_mut().ok_or(Error::State)?;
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
        for id in controls {
            if let Some(node) = tree.find(id) {
                acknowledge_control(node, &mut operations);
            }
        }
        if dirty {
            let theme = app.theme();
            if self.theme.as_ref() != Some(&theme) {
                operations.insert(0, Op::SetTheme(theme.clone()));
                self.theme = Some(theme);
            }
        }
        // A later event in the same batch can remove the original effect's target.
        operations.extend(app.take_effects().into_iter().filter(|op| match op {
            Op::StartAnimation(id, _) | Op::RequestFocus(id) | Op::ScrollTo(id, _) => {
                tree.find(*id).is_some_and(|node| node.visible)
            }
            _ => true,
        }));
        let frame = Frame {
            epoch,
            base,
            revision: base + 1,
            serial,
            can_go_back: app.can_go_back(),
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

fn acknowledge_control(node: &Node, operations: &mut Vec<Op>) {
    let id = node.id;
    let property = match node.kind {
        Kind::TextField | Kind::SearchField | Kind::PasswordField => {
            if !operations
                .iter()
                .any(|op| matches!(op, Op::UpdateText(target, _) if *target == id))
            {
                operations.push(Op::UpdateText(id, node.text.clone()));
            }
            return;
        }
        Kind::Switch | Kind::Checkbox | Kind::RadioButton => Property::Checked(false),
        Kind::Slider | Kind::Dropdown | Kind::BottomNavigation | Kind::Tabs => Property::Value(0),
        _ => return,
    };
    if !operations.iter().any(|op| matches!(op, Op::UpdateProperties(target, props) if *target == id && props.iter().any(|p|p.tag()==property.tag()))) {
        let accepted = node.properties.iter().find(|p|p.tag()==property.tag()).cloned().unwrap_or(property);
        operations.push(Op::UpdateProperties(id,vec![accepted]));
    }
}

thread_local! {
    static SESSION: RefCell<Option<Box<Session>>> = const { RefCell::new(None) };
}

/// Return the session to its slot only after normal completion. A panic is caught
/// by jni-rs outside this scope. A retry then mounts the last acknowledged snapshot
/// instead of reusing possibly half-mutated application state.
fn with_session<T>(operation: impl FnOnce(&mut Session) -> T) -> T {
    SESSION.with_borrow_mut(|slot| {
        let mut session = slot.take().unwrap_or_default();
        let result = operation(&mut session);
        *slot = Some(session);
        result
    })
}

#[jni_mangle("dev.rustnative.renderer.NativeBridge")]
pub fn version<'local>(mut env: EnvUnowned<'local>, _this: JObject<'local>) -> i32 {
    env.with_env(|_| -> jni::errors::Result<_> {
        #[cfg(target_os = "android")]
        initialize_logcat();
        Ok(i32::from(protocol::VERSION))
    })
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
        with_session(|session| match session.exchange(&bytes) {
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
        SESSION.with_borrow_mut(|session| *session = None);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unwind_discards_uncommitted_state_before_the_next_mount() {
        with_session(|session| session.serial = 8);
        assert!(
            std::panic::catch_unwind(|| with_session(|session| {
                assert_eq!(session.serial, 8);
                session.serial += 1;
                panic!("synthetic failure in reducer");
            }))
            .is_err()
        );
        with_session(|session| assert_eq!(session.serial, 0));
    }
}
