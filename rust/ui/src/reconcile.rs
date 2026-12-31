//! Validation and keyed reconciliation of portable view declarations.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;

use thiserror::Error;

use crate::{
    Id, Kind, ListRow, MAX_DEPTH, MAX_FRAME, MAX_NODES, MAX_OPERATIONS, MAX_OPTIONS, MAX_ROWS,
    MAX_TEXT, Node, Op, Property, Style,
};

#[derive(Clone, Copy, Debug, Error, PartialEq, Eq)]
pub enum TreeError {
    #[error("the root must be a screen, and a screen cannot have a parent")]
    ScreenPlacement,
    #[error("invalid view ID {0}")]
    InvalidId(Id),
    #[error("duplicate view ID {0}")]
    DuplicateId(Id),
    #[error("view depth exceeds {MAX_DEPTH}")]
    Depth,
    #[error("tree contains more than {MAX_NODES} views")]
    NodeCount,
    #[error("view {0} cannot host these children")]
    Children(Id),
    #[error("view {0} does not support text")]
    TextKind(Id),
    #[error("view {0} contains text longer than {MAX_TEXT} bytes")]
    TextLength(Id),
    #[error("view {0} has a style value out of range")]
    Style(Id),
    #[error("view {0} has a duplicate property")]
    DuplicateProperty(Id),
    #[error("view {0} has a property value out of range")]
    PropertyValue(Id),
    #[error("view {0} does not support rows")]
    RowKind(Id),
    #[error("view {0} contains more than {MAX_ROWS} rows")]
    RowCount(Id),
    #[error("list {0} has invalid row key {1}")]
    InvalidRowKey(Id, Id),
    #[error("list {0} has duplicate row key {1}")]
    DuplicateRowKey(Id, Id),
    #[error("patch exceeds {MAX_OPERATIONS} operations")]
    Operations,
    #[error("patch payload exceeds {MAX_FRAME} bytes")]
    Payload,
}

#[derive(Clone, Copy)]
struct Entry<'a> {
    node: &'a Node,
    parent: Option<Id>,
}

type Index<'a> = HashMap<Id, Entry<'a>>;

/// Validate the next tree and produce an ordered patch from an already validated tree.
///
/// Views with the same ID and kind are retained, including when they change parents.
/// Without a previous tree, the patch mounts the next tree onto an empty renderer.
pub fn reconcile(previous: Option<&Node>, next: &Node) -> Result<Vec<Op>, TreeError> {
    if previous.is_some_and(|previous| std::ptr::eq(previous, next)) {
        return Ok(Vec::new());
    }

    let mut old = Index::new();
    if let Some(root) = previous {
        index_tree(root, None, &mut old);
    }
    let mut new = Index::new();
    validate_tree(next, None, 1, &old, &mut new)?;

    let mut patch = Patch::default();
    if let Some(root) = previous {
        remove_old(root, None, &new, &mut patch)?;
    }
    prepare(next, &old, &mut patch)?;
    link_children(next, &old, &new, &mut patch)?;

    let replace_screen = previous.is_none_or(|root| root.id != next.id);
    patch.finish_rows(usize::from(replace_screen))?;
    if replace_screen {
        patch.push(Op::ReplaceScreen(next.id))?;
    }
    Ok(patch.operations)
}

fn retained<'a>(index: &Index<'a>, node: &Node) -> Option<Entry<'a>> {
    index
        .get(&node.id)
        .copied()
        .filter(|entry| entry.node.kind == node.kind)
}

fn index_tree<'a>(node: &'a Node, parent: Option<Id>, index: &mut Index<'a>) {
    index.insert(node.id, Entry { node, parent });
    for child in &node.children {
        index_tree(child, Some(node.id), index);
    }
}

fn valid_id(id: Id) -> bool {
    id > 0 && id <= i32::MAX as u32
}

fn validate_tree<'a>(
    node: &'a Node,
    parent: Option<Id>,
    depth: usize,
    old: &Index<'_>,
    new: &mut Index<'a>,
) -> Result<(), TreeError> {
    if depth > MAX_DEPTH {
        return Err(TreeError::Depth);
    }
    if new.len() >= MAX_NODES {
        return Err(TreeError::NodeCount);
    }
    let id = node.id;
    if !valid_id(id) {
        return Err(TreeError::InvalidId(id));
    }
    if new.insert(id, Entry { node, parent }).is_some() {
        return Err(TreeError::DuplicateId(id));
    }
    if parent.is_none() != (node.kind == Kind::Screen) {
        return Err(TreeError::ScreenPlacement);
    }
    if (!node.children.is_empty() && !node.kind.can_host())
        || (node.kind == Kind::ScrollView && node.children.len() > 1)
    {
        return Err(TreeError::Children(id));
    }
    if !node.text.is_empty() && !node.kind.can_text() {
        return Err(TreeError::TextKind(id));
    }
    if node.text.len() > MAX_TEXT || node.label.len() > MAX_TEXT {
        return Err(TreeError::TextLength(id));
    }
    validate_style(id, &node.style)?;
    validate_properties(id, &node.properties)?;
    validate_rows(node, retained(old, node).map(|entry| &entry.node.rows))?;

    for child in &node.children {
        validate_tree(child, Some(id), depth + 1, old, new)?;
    }
    Ok(())
}

fn validate_style(id: Id, style: &Style) -> Result<(), TreeError> {
    if style.weight > 100
        || [
            style.padding,
            style.gap,
            style.radius,
            style.border,
            style.elevation,
            style.width,
            style.height,
            style.margin,
        ]
        .into_iter()
        .any(|value| value > 2048)
    {
        return Err(TreeError::Style(id));
    }
    Ok(())
}

fn validate_properties(id: Id, properties: &[Property]) -> Result<(), TreeError> {
    let mut tags = 0_u32;
    for property in properties {
        let bit = 1_u32 << property.tag();
        if tags & bit != 0 {
            return Err(TreeError::DuplicateProperty(id));
        }
        tags |= bit;
        match property {
            Property::Value(value) if *value > i32::MAX as u32 => {
                return Err(TreeError::PropertyValue(id));
            }
            Property::Options(options) | Property::Icons(options)
                if options.len() > MAX_OPTIONS =>
            {
                return Err(TreeError::PropertyValue(id));
            }
            Property::Options(options) | Property::Icons(options)
                if options.iter().any(|text| text.len() > MAX_TEXT) =>
            {
                return Err(TreeError::TextLength(id));
            }
            Property::Hint(text) | Property::Icon(text) | Property::Source(text)
                if text.len() > MAX_TEXT =>
            {
                return Err(TreeError::TextLength(id));
            }
            _ => {}
        }
    }
    Ok(())
}

fn validate_rows(node: &Node, old: Option<&Arc<[ListRow]>>) -> Result<(), TreeError> {
    let rows = &node.rows;
    if rows.is_empty() || old.is_some_and(|old| Arc::ptr_eq(old, rows)) {
        return Ok(());
    }
    let id = node.id;
    if node.kind != Kind::VirtualizedList {
        return Err(TreeError::RowKind(id));
    }
    if rows.len() > MAX_ROWS {
        return Err(TreeError::RowCount(id));
    }
    let same_keys = old.is_some_and(|old| {
        old.len() == rows.len() && old.iter().zip(rows.iter()).all(|(a, b)| a.key == b.key)
    });
    let mut keys = HashSet::new();
    for row in rows.iter() {
        if !same_keys {
            if !valid_id(row.key) {
                return Err(TreeError::InvalidRowKey(id, row.key));
            }
            if !keys.insert(row.key) {
                return Err(TreeError::DuplicateRowKey(id, row.key));
            }
        }
        if row.title.len() > MAX_TEXT || row.subtitle.len() > MAX_TEXT {
            return Err(TreeError::TextLength(id));
        }
    }
    Ok(())
}

fn remove_old(
    node: &Node,
    parent: Option<&Node>,
    new: &Index<'_>,
    patch: &mut Patch<'_>,
) -> Result<(), TreeError> {
    // Remove outgoing edges before their obsolete parent, including edges to retained views.
    for child in &node.children {
        remove_old(child, Some(node), new, patch)?;
    }
    let same_view = retained(new, node);
    if let Some(parent) = parent {
        let same_edge = same_view.is_some_and(|entry| entry.parent == Some(parent.id))
            && retained(new, parent).is_some();
        if !same_edge {
            patch.push(Op::RemoveChild(parent.id, node.id))?;
        }
    }
    if same_view.is_none() {
        patch.push(Op::RemoveView(node.id))?;
    }
    Ok(())
}

fn prepare<'a>(node: &'a Node, old: &Index<'a>, patch: &mut Patch<'a>) -> Result<(), TreeError> {
    let id = node.id;
    let before = retained(old, node).map(|entry| entry.node);
    if before.is_none() {
        patch.push(Op::CreateView(id, node.kind))?;
    }
    if before.map_or("", |old| old.text.as_str()) != node.text {
        patch.reserve_payload(node.text.len())?;
        patch.push(Op::UpdateText(id, node.text.clone()))?;
    }
    if before.map_or("", |old| old.label.as_str()) != node.label {
        patch.reserve_payload(node.label.len())?;
        patch.push(Op::SetLabel(id, node.label.clone()))?;
    }
    if before.is_none_or(|old| old.visible) != node.visible {
        patch.push(Op::UpdateVisibility(id, node.visible))?;
    }
    if before.map_or_else(Style::default, |old| old.style) != node.style {
        patch.push(Op::UpdateStyle(id, node.style))?;
    }
    update_properties(node, before, patch)?;
    if let Some(rows) = Rows::changed(id, before.map(|old| &old.rows), &node.rows) {
        patch.rows.push(rows);
    }
    for child in &node.children {
        prepare(child, old, patch)?;
    }
    Ok(())
}

fn update_properties(
    node: &Node,
    before: Option<&Node>,
    patch: &mut Patch<'_>,
) -> Result<(), TreeError> {
    let old = before.map_or(&[][..], |old| old.properties.as_slice());
    let mut changes = Vec::new();
    for property in &node.properties {
        let previous = old.iter().find(|previous| previous.tag() == property.tag());
        if previous.map_or_else(
            || *property != property.reset(),
            |previous| previous != property,
        ) {
            patch.reserve_payload(property_text_bytes(property))?;
            changes.push(property.clone());
        }
    }
    for previous in old {
        if !node
            .properties
            .iter()
            .any(|property| property.tag() == previous.tag())
        {
            let reset = previous.reset();
            if reset != *previous {
                changes.push(reset);
            }
        }
    }
    if !changes.is_empty() {
        patch.push(Op::UpdateProperties(node.id, changes))?;
    }
    Ok(())
}

fn property_text_bytes(property: &Property) -> usize {
    match property {
        Property::Hint(text) | Property::Icon(text) | Property::Source(text) => text.len(),
        Property::Options(options) | Property::Icons(options) => {
            options.iter().map(String::len).sum()
        }
        _ => 0,
    }
}

fn link_children(
    parent: &Node,
    old: &Index<'_>,
    new: &Index<'_>,
    patch: &mut Patch<'_>,
) -> Result<(), TreeError> {
    let id = parent.id;
    let before = retained(old, parent);
    let retained_edge = |child: &Node, index: &Index<'_>| {
        retained(index, child).is_some_and(|entry| entry.parent == Some(id))
    };
    if let Some(before) = before.filter(|_| parent.children.len() > 1) {
        let order = before
            .node
            .children
            .iter()
            .filter(|child| retained_edge(child, new))
            .map(|child| child.id);
        let target = parent
            .children
            .iter()
            .filter(|child| retained_edge(child, old))
            .map(|child| child.id);
        if !order.clone().eq(target.clone()) {
            let target: Vec<_> = target.collect();
            reorder(id, order.collect(), &target, patch)?;
        }
    }
    for (index, child) in parent.children.iter().enumerate() {
        if before.is_none() || !retained_edge(child, old) {
            patch.push(Op::InsertChild(id, child.id, index as u32))?;
        }
        link_children(child, old, new, patch)?;
    }
    Ok(())
}

fn reorder(
    parent: Id,
    mut order: Vec<Id>,
    target: &[Id],
    patch: &mut Patch<'_>,
) -> Result<(), TreeError> {
    // The longest retained order stays in place. Move each other child in front
    // of its already processed neighbor, accounting for the source removal.
    let stationary = longest_increasing_subsequence(&order, target);
    let mut anchor = None;
    for &id in target.iter().rev() {
        if !stationary.contains(&id) {
            let Some(from) = order.iter().position(|&current| current == id) else {
                unreachable!("reordering only visits retained children");
            };
            let to = anchor.and_then(|anchor| order.iter().position(|&current| current == anchor));
            order.remove(from);
            let index = to.map_or(order.len(), |to| to - usize::from(from < to));
            order.insert(index, id);
            patch.push(Op::MoveChild(parent, id, index as u32))?;
        }
        anchor = Some(id);
    }
    debug_assert_eq!(order, target);
    Ok(())
}

fn longest_increasing_subsequence(order: &[Id], target: &[Id]) -> HashSet<Id> {
    let positions: HashMap<_, _> = order
        .iter()
        .enumerate()
        .map(|(index, &id)| (id, index))
        .collect();
    let mut tails: Vec<(usize, usize)> = Vec::new();
    let mut predecessors = vec![None; target.len()];
    for (index, id) in target.iter().enumerate() {
        let position = positions[id];
        let length = tails.partition_point(|&(tail, _)| tail < position);
        predecessors[index] = length.checked_sub(1).map(|before| tails[before].1);
        let tail = (position, index);
        if length == tails.len() {
            tails.push(tail);
        } else {
            tails[length] = tail;
        }
    }
    let mut stationary = HashSet::with_capacity(tails.len());
    let mut index = tails.last().map(|&(_, index)| index);
    while let Some(current) = index {
        stationary.insert(target[current]);
        index = predecessors[current];
    }
    stationary
}

#[derive(Default)]
struct Patch<'a> {
    operations: Vec<Op>,
    rows: Vec<Rows<'a>>,
    payload_bytes: usize,
}

impl Patch<'_> {
    fn push(&mut self, operation: Op) -> Result<(), TreeError> {
        if self.operations.len() == MAX_OPERATIONS {
            return Err(TreeError::Operations);
        }
        self.operations.push(operation);
        Ok(())
    }

    fn reserve_payload(&mut self, bytes: usize) -> Result<(), TreeError> {
        // The bridge enforces the exact encoded frame size. Bound allocation before cloning data.
        self.payload_bytes += bytes;
        if self.payload_bytes > MAX_FRAME {
            return Err(TreeError::Payload);
        }
        Ok(())
    }

    fn finish_rows(&mut self, final_operations: usize) -> Result<(), TreeError> {
        let rows = std::mem::take(&mut self.rows);
        let end = rows.len() + final_operations;
        if self.operations.len() + end > MAX_OPERATIONS {
            return Err(TreeError::Operations);
        }
        for (index, rows) in rows.into_iter().enumerate() {
            let budget = MAX_OPERATIONS - self.operations.len() - (end - index - 1);
            for change in rows.splices(budget) {
                // Every row needs a key and two string lengths in addition to its text.
                let bytes = change
                    .rows
                    .iter()
                    .map(|row| 3 + row.title.len() + row.subtitle.len())
                    .sum();
                self.reserve_payload(bytes)?;
                self.push(Op::SpliceRows(
                    rows.id,
                    change.index as u32,
                    change.remove as u32,
                    change.rows.to_vec(),
                ))?;
            }
        }
        Ok(())
    }
}

struct Rows<'a> {
    id: Id,
    offset: usize,
    old: &'a [ListRow],
    new: &'a [ListRow],
}

#[derive(Clone, Copy)]
struct Splice<'a> {
    index: usize,
    remove: usize,
    rows: &'a [ListRow],
}

impl<'a> Rows<'a> {
    fn changed(id: Id, old: Option<&'a Arc<[ListRow]>>, new: &'a Arc<[ListRow]>) -> Option<Self> {
        if old.is_some_and(|old| Arc::ptr_eq(old, new)) {
            return None;
        }
        let old = old.map_or(&[][..], Arc::as_ref);
        let prefix = old
            .iter()
            .zip(new.iter())
            .take_while(|(a, b)| a == b)
            .count();
        let (old, new) = (&old[prefix..], &new[prefix..]);
        if old.is_empty() && new.is_empty() {
            return None;
        }
        let suffix = old
            .iter()
            .rev()
            .zip(new.iter().rev())
            .take_while(|(a, b)| a == b)
            .count();
        Some(Self {
            id,
            offset: prefix,
            old: &old[..old.len() - suffix],
            new: &new[..new.len() - suffix],
        })
    }

    fn splices(&self, budget: usize) -> Vec<Splice<'a>> {
        let entire_change = Splice {
            index: self.offset,
            remove: self.old.len(),
            rows: self.new,
        };
        if budget == 1 {
            return vec![entire_change];
        }
        // Keep stable-key spans as updates, so the adapter can retain and rebind their holders.
        // A single splice replaces the structural middle, so moved keys never exist twice.
        let prefix = self
            .old
            .iter()
            .zip(self.new)
            .take_while(|(a, b)| a.key == b.key)
            .count();
        let (old_tail, new_tail) = (&self.old[prefix..], &self.new[prefix..]);
        let suffix = old_tail
            .iter()
            .rev()
            .zip(new_tail.iter().rev())
            .take_while(|(a, b)| a.key == b.key)
            .count();
        let old_end = self.old.len() - suffix;
        let new_end = self.new.len() - suffix;
        let middle = (prefix != old_end || prefix != new_end).then(|| Splice {
            index: self.offset + prefix,
            remove: old_end - prefix,
            rows: &self.new[prefix..new_end],
        });
        let changes = changed_rows(self.offset, &self.old[..prefix], &self.new[..prefix])
            .chain(middle)
            .chain(changed_rows(
                self.offset + new_end,
                &self.old[old_end..],
                &self.new[new_end..],
            ))
            .take(budget + 1)
            .collect::<Vec<_>>();
        if changes.len() > budget {
            vec![entire_change]
        } else {
            changes
        }
    }
}

fn changed_rows<'a>(
    offset: usize,
    old: &'a [ListRow],
    new: &'a [ListRow],
) -> impl Iterator<Item = Splice<'a>> {
    let mut cursor = 0;
    std::iter::from_fn(move || {
        let start = cursor
            + old[cursor..]
                .iter()
                .zip(&new[cursor..])
                .position(|(a, b)| a != b)?;
        let len = old[start..]
            .iter()
            .zip(&new[start..])
            .take_while(|(a, b)| a != b)
            .count();
        cursor = start + len;
        Some(Splice {
            index: offset + start,
            remove: len,
            rows: &new[start..cursor],
        })
    })
}

#[cfg(test)]
mod tests;
