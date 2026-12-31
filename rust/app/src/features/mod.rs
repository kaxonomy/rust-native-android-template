//! Rust-owned feature routes, transient state and event dispatch.
use ::native_ui::{Event, Id, Kind, Node};
use ::serde::{Deserialize, Serialize};

const IDS_PER_FEATURE: Id = 1_000;

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
pub(crate) struct FeatureId(Id);

macro_rules! register_features {
    ($($module:ident = $base:literal,)*) => {
        const ENTRIES: &[Id] = &[$($base),*];

        #[derive(Default, Deserialize, Serialize)]
        pub(crate) struct Features {
            $($module: $module::State,)*
        }

        impl FeatureId {
            pub(crate) fn title(self) -> &'static str {
                match self.0 {
                    $($base => $module::TITLE,)*
                    _ => "",
                }
            }
        }

        impl Features {
            pub(crate) fn view(&self, id: FeatureId) -> Node {
                match id.0 {
                    $($base => $module::view(&self.$module, $base),)*
                    // App validates restored routes before rendering them.
                    _ => Node::new(id.0, Kind::Column),
                }
            }

            pub(crate) fn update(&mut self, id: FeatureId, event: &Event) -> bool {
                // Entry buttons belong to Home. A feature handles only its own child nodes.
                if !event.target().is_some_and(|target| target > id.0 && target - id.0 < IDS_PER_FEATURE) {
                    return false;
                }
                match id.0 {
                    $($base => $module::update(&mut self.$module, event, $base),)*
                    _ => false,
                }
            }
        }
    };
}

impl FeatureId {
    pub(crate) fn is_valid(self) -> bool {
        ENTRIES.contains(&self.0)
    }
}

pub(crate) fn find(id: Id) -> Option<FeatureId> {
    let id = FeatureId(id);
    id.is_valid().then_some(id)
}

pub(crate) fn links() -> impl Iterator<Item = Node> {
    ENTRIES.iter().copied().map(|id| {
        let title = FeatureId(id).title();
        Node::new(id, Kind::Button).text(format!("Open {title}"))
    })
}

// Generated feature modules

register_features! {}
