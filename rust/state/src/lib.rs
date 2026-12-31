//! Typed stacks with independent tab histories and a single modal presentation.
#![forbid(unsafe_code)]

use serde::{Deserialize, Serialize};

const MAX_DEPTH: usize = 32;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
struct Stack<R> {
    root: R,
    children: Vec<R>,
}

impl<R> Stack<R> {
    fn new(root: R) -> Self {
        Self {
            root,
            children: Vec::new(),
        }
    }

    fn current(&self) -> &R {
        self.children.last().unwrap_or(&self.root)
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Navigation<R> {
    home: Stack<R>,
    tabs: Vec<Stack<R>>,
    selected: u32,
    modal: Option<R>,
}

impl<R: Eq> Navigation<R> {
    pub fn new(home: R, tabs: impl IntoIterator<Item = R>) -> Self {
        Self {
            home: Stack::new(home),
            tabs: tabs.into_iter().map(Stack::new).collect(),
            selected: 0,
            modal: None,
        }
    }

    /// After decoding, validate roots and route parameters against today's route table.
    pub fn validate(&self, roots: &[R], allowed: impl Fn(&R) -> bool) -> bool {
        self.selected as usize <= self.tabs.len()
            && roots.len() == self.tabs.len() + 1
            && std::iter::once(&self.home)
                .chain(&self.tabs)
                .zip(roots)
                .all(|(stack, root)| {
                    stack.root == *root
                        && stack.children.len() <= MAX_DEPTH
                        && stack.children.iter().all(&allowed)
                })
            && self.modal.as_ref().is_none_or(allowed)
    }

    fn active(&self) -> &Stack<R> {
        self.selected
            .checked_sub(1)
            .and_then(|tab| self.tabs.get(tab as usize))
            .unwrap_or(&self.home)
    }

    fn active_mut(&mut self) -> &mut Stack<R> {
        self.selected
            .checked_sub(1)
            .and_then(|tab| self.tabs.get_mut(tab as usize))
            .unwrap_or(&mut self.home)
    }

    pub fn selected(&self) -> u32 {
        self.selected
    }

    /// Open a tab at its root even when another stack was previously selected.
    pub fn select_root(&mut self, tab: u32) -> bool {
        if tab as usize > self.tabs.len() {
            return false;
        }
        let changed = self.select(tab);
        let stack = self.active_mut();
        let had_children = !stack.children.is_empty();
        stack.children.clear();
        changed || had_children
    }

    /// Inspect a restored stack without switching tabs or mutating its history.
    pub fn history(&self, index: u32) -> Option<&[R]> {
        Some(if index == 0 {
            self.home.children.as_slice()
        } else {
            self.tabs.get(index as usize - 1)?.children.as_slice()
        })
    }
    pub fn page(&self) -> &R {
        self.active().current()
    }
    pub fn modal(&self) -> Option<&R> {
        self.modal.as_ref()
    }
    pub fn current(&self) -> &R {
        self.modal().unwrap_or_else(|| self.page())
    }
    pub fn can_go_back(&self) -> bool {
        self.modal.is_some() || self.selected != 0 || !self.home.children.is_empty()
    }

    /// Reselecting a tab returns it to its root. Switching keeps each other history intact.
    pub fn select(&mut self, tab: u32) -> bool {
        if tab as usize > self.tabs.len() {
            return false;
        }
        let closed = self.modal.take().is_some();
        if tab == self.selected {
            let stack = self.active_mut();
            let changed = !stack.children.is_empty();
            stack.children.clear();
            return closed || changed;
        }
        self.selected = tab;
        true
    }

    pub fn push(&mut self, route: R) -> bool {
        if self.modal.is_some() {
            return false;
        }
        let stack = self.active_mut();
        if stack.current() == &route || stack.children.len() >= MAX_DEPTH {
            return false;
        }
        stack.children.push(route);
        true
    }

    pub fn present(&mut self, route: R) -> bool {
        if self.modal.as_ref() == Some(&route) {
            return false;
        }
        self.modal = Some(route);
        true
    }

    /// Return false only when the Android system should handle back itself.
    pub fn back(&mut self) -> bool {
        if self.modal.take().is_some() || self.active_mut().children.pop().is_some() {
            return true;
        }
        if self.selected == 0 {
            return false;
        }
        self.selected = 0;
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Debug, PartialEq, Eq, Serialize, Deserialize)]
    enum Route {
        Home,
        Library,
        Item(u32),
        Confirm,
    }

    #[test]
    fn nested_histories_round_trip_with_modal_and_back_priority() {
        use Route::*;
        let mut nav = Navigation::new(Home, [Library]);
        assert!(!nav.back());
        assert!(nav.push(Item(4)));
        assert!(nav.select(1));
        assert!(nav.push(Item(12)));
        assert!(nav.select(0));
        assert_eq!(*nav.page(), Item(4));
        assert!(nav.select(1));
        assert_eq!(*nav.page(), Item(12));
        assert!(nav.present(Confirm));
        assert!(!nav.push(Item(20)));
        let bytes = postcard::to_allocvec(&nav).unwrap();
        let mut restored: Navigation<Route> = postcard::from_bytes(&bytes).unwrap();
        assert_eq!(restored, nav);
        assert!(restored.validate(&[Home, Library], |_| true));
        assert!(!restored.validate(&[Home, Library], |r| r != &Item(12)));
        assert!(!restored.validate(&[Library, Home], |_| true));
        for expected in [Item(12), Library, Item(4), Home] {
            assert!(restored.can_go_back());
            assert!(restored.back());
            assert_eq!(*restored.current(), expected);
        }
        assert!(!restored.can_go_back());
        assert!(!restored.back());
    }

    #[test]
    fn repeated_events_and_invalid_inputs_are_bounded() {
        let mut nav = Navigation::new(0, [1, 2]);
        assert!(!nav.select(3));
        assert!(nav.select(2));
        for i in 3..3 + MAX_DEPTH {
            assert!(nav.push(i));
            assert!(!nav.push(i));
        }
        assert!(!nav.push(1000));
        assert!(nav.select(2));
        assert_eq!(*nav.page(), 2);
        assert!(!nav.select(2));
        nav.selected = u32::MAX;
        assert!(!nav.validate(&[0, 1, 2], |_| true));
        assert_eq!(*nav.page(), 0);
    }
}
