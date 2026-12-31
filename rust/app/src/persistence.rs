//! Owned by the serial Rust worker. The persisted record contains no credentials.
use std::path::{Path, PathBuf};

use native_design::Preferences;
use native_storage::{CacheLimits, Store};

const KEY: &str = "appearance.v1";
const FILE: &str = "preferences.sqlite3";

#[derive(Debug, thiserror::Error)]
enum LoadError {
    #[error("expected an absolute app data directory")]
    RelativePath,
    #[error("could not prepare private app storage")]
    Directory(#[from] std::io::Error),
    #[error(transparent)]
    Repository(#[from] native_storage::Error),
}

fn load(directory: &Path) -> Result<(Store, Option<Preferences>), LoadError> {
    if !directory.is_absolute() {
        return Err(LoadError::RelativePath);
    }
    std::fs::create_dir_all(directory)?;
    let store = Store::open(directory.join(FILE), CacheLimits::default())?;
    let saved = store.load_preference(KEY)?;
    Ok((store, saved))
}

#[derive(Default)]
pub(crate) enum Persistence {
    #[default]
    Detached,
    Open {
        store: Store,
        write_failed: bool,
    },
    ReadFailed(PathBuf),
}

impl Persistence {
    pub fn attach(&mut self, directory: &str, preferences: &mut Preferences) {
        if matches!(self, Self::Detached) && !directory.is_empty() {
            self.open(Path::new(directory), preferences);
        }
    }

    fn open(&mut self, directory: &Path, preferences: &mut Preferences) {
        *self = match load(directory) {
            Ok((store, saved)) => {
                if let Some(saved) = saved {
                    *preferences = saved;
                }
                Self::Open {
                    store,
                    write_failed: false,
                }
            }
            Err(error) => {
                tracing::warn!(target: "native_app", reason = %error, "preferences unavailable");
                Self::ReadFailed(directory.to_owned())
            }
        };
    }

    pub fn save(&mut self, preferences: Preferences) {
        // Never replace a value we could not read. Retry must first validate the schema.
        let Self::Open {
            store,
            write_failed,
        } = self
        else {
            return;
        };
        *write_failed = match store.save_preference(KEY, &preferences) {
            Ok(()) => false,
            Err(error) => {
                tracing::warn!(target: "native_app", reason = %error, "preferences not saved");
                true
            }
        };
    }

    pub fn retry(&mut self, preferences: &mut Preferences) -> bool {
        match self {
            Self::ReadFailed(directory) => {
                let directory = directory.clone();
                self.open(&directory, preferences);
            }
            Self::Open {
                write_failed: true, ..
            } => self.save(*preferences),
            _ => return false,
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use std::fs;

    use super::*;
    use native_design::{Accent, Mode};

    fn directory(name: &str) -> PathBuf {
        let path =
            std::env::temp_dir().join(format!("native-settings-{}-{name}", std::process::id()));
        fs::create_dir(&path).unwrap();
        path
    }

    #[test]
    fn reopen_prefers_the_last_durable_choice_and_reattach_keeps_current_state() {
        let path = directory("reopen");
        let mut db = Persistence::default();
        let mut prefs = Preferences::default();
        db.attach(path.to_str().unwrap(), &mut prefs);
        let configured = Preferences {
            mode: Mode::Light,
            accent: Accent::Rose,
            reduced_motion: true,
        };
        db.save(configured);
        db.attach(path.to_str().unwrap(), &mut prefs);
        assert_eq!(prefs, Preferences::default());
        drop(db);
        let mut db = Persistence::default();
        db.attach(path.to_str().unwrap(), &mut prefs);
        assert_eq!(prefs, configured);
        drop(db);
        fs::remove_dir_all(path).unwrap();
    }

    #[test]
    fn unreadable_database_is_preserved_and_a_retry_rechecks_the_path() {
        let path = directory("recovery");
        let broken = path.join(FILE);
        fs::write(&broken, b"unreadable").unwrap();
        let mut db = Persistence::default();
        let mut prefs = Preferences::default();
        db.attach(path.to_str().unwrap(), &mut prefs);
        assert!(matches!(db, Persistence::ReadFailed(_)));
        db.save(prefs);
        assert_eq!(fs::read(&broken).unwrap(), b"unreadable");
        assert!(matches!(db, Persistence::ReadFailed(_)));
        fs::rename(broken, path.join("original")).unwrap();
        assert!(db.retry(&mut prefs));
        assert!(matches!(db, Persistence::Open { .. }));
        assert!(!db.retry(&mut prefs));
        drop(db);
        fs::remove_dir_all(path).unwrap();
    }
}
