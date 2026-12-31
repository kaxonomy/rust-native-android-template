use super::*;

#[derive(Default)]
struct Shadow {
    root: Option<Id>,
    next_instance: usize,
    views: HashMap<Id, View>,
}

struct View {
    instance: usize,
    parent: Option<Id>,
    data: Node,
    children: Vec<Id>,
}

impl Shadow {
    fn apply(&mut self, operations: &[Op]) {
        for operation in operations {
            match operation {
                Op::CreateView(id, kind) => {
                    self.next_instance += 1;
                    assert!(self.views.len() < MAX_NODES);
                    assert!(
                        self.views
                            .insert(
                                *id,
                                View {
                                    instance: self.next_instance,
                                    parent: None,
                                    data: Node::new(*id, *kind),
                                    children: Vec::new(),
                                }
                            )
                            .is_none()
                    );
                }
                Op::RemoveView(id) => {
                    let view = self.views.remove(id).unwrap();
                    assert_eq!(view.parent, None);
                    assert!(view.children.is_empty());
                    if self.root == Some(*id) {
                        self.root = None;
                    }
                }
                Op::InsertChild(parent, id, index) => {
                    assert!(self.views[parent].data.kind.can_host());
                    assert_ne!(self.views[id].data.kind, Kind::Screen);
                    assert_eq!(self.views[id].parent, None);
                    if self.views[parent].data.kind == Kind::ScrollView {
                        assert!(self.views[parent].children.is_empty());
                    }
                    let mut ancestor = Some(*parent);
                    let mut depth = 1;
                    while let Some(current) = ancestor {
                        assert_ne!(current, *id);
                        ancestor = self.views[&current].parent;
                        depth += 1;
                    }
                    assert!(self.height(*id) + depth - 1 <= MAX_DEPTH);
                    self.view(*id).parent = Some(*parent);
                    self.view(*parent).children.insert(*index as usize, *id);
                }
                Op::RemoveChild(parent, id) => {
                    assert_eq!(self.view(*id).parent.take(), Some(*parent));
                    let children = &mut self.view(*parent).children;
                    let index = children.iter().position(|child| child == id).unwrap();
                    children.remove(index);
                }
                Op::MoveChild(parent, id, index) => {
                    assert_eq!(self.views[id].parent, Some(*parent));
                    let children = &mut self.view(*parent).children;
                    let previous = children.iter().position(|child| child == id).unwrap();
                    assert_ne!(previous, *index as usize);
                    children.remove(previous);
                    children.insert(*index as usize, *id);
                }
                Op::UpdateText(id, value) => {
                    let node = &mut self.view(*id).data;
                    assert!(node.kind.can_text());
                    node.text.clone_from(value);
                }
                Op::SetLabel(id, label) => self.view(*id).data.label.clone_from(label),
                Op::UpdateStyle(id, style) => self.view(*id).data.style = *style,
                Op::UpdateVisibility(id, visible) => self.view(*id).data.visible = *visible,
                Op::UpdateProperties(id, updates) => {
                    let props = &mut self.view(*id).data.properties;
                    for update in updates {
                        props.retain(|property| property.tag() != update.tag());
                        if *update != update.reset() {
                            props.push(update.clone());
                        }
                    }
                }
                Op::SpliceRows(id, index, remove, insert) => {
                    let node = &mut self.view(*id).data;
                    assert_eq!(node.kind, Kind::VirtualizedList);
                    let mut rows = node.rows.to_vec();
                    let start = *index as usize;
                    rows.splice(start..start + *remove as usize, insert.iter().cloned());
                    assert!(rows.len() <= MAX_ROWS);
                    let keys: HashSet<_> = rows.iter().map(|row| row.key).collect();
                    assert_eq!(keys.len(), rows.len());
                    node.rows = rows.into();
                }
                Op::ReplaceScreen(id) => {
                    assert_eq!(self.root, None);
                    let view = self.view(*id);
                    assert_eq!(view.data.kind, Kind::Screen);
                    assert_eq!(view.parent, None);
                    self.root = Some(*id);
                }
                Op::Platform(..)
                | Op::SetTheme(..)
                | Op::RequestFocus(..)
                | Op::ScrollTo(..)
                | Op::StartAnimation(..) => {
                    panic!("declarations cannot emit native effects")
                }
            }
        }
        assert!(self.root.is_some());
    }

    fn view(&mut self, id: Id) -> &mut View {
        self.views.get_mut(&id).unwrap()
    }

    fn height(&self, id: Id) -> usize {
        1 + self.views[&id]
            .children
            .iter()
            .map(|id| self.height(*id))
            .max()
            .unwrap_or(0)
    }

    fn check(&self, next: &Node) {
        assert_eq!(self.root, Some(next.id));
        let mut nodes = Index::new();
        index_tree(next, None, &mut nodes);
        assert_eq!(self.views.len(), nodes.len());
        for (&id, &Entry { node, parent }) in &nodes {
            let view = &self.views[&id];
            assert_eq!(view.parent, parent);
            assert_eq!(
                view.children,
                node.children
                    .iter()
                    .map(|child| child.id)
                    .collect::<Vec<_>>()
            );
            let mut expected = node.clone();
            expected.children.clear();
            expected
                .properties
                .retain(|property| *property != property.reset());
            expected.properties.sort_by_key(Property::tag);
            let mut actual = view.data.clone();
            actual.properties.sort_by_key(Property::tag);
            assert_eq!(expected, actual);
        }
    }
}

fn screen(children: impl IntoIterator<Item = Node>) -> Node {
    Node::new(1, Kind::Screen).children(children)
}

fn leaf(id: Id) -> Node {
    Node::new(id, Kind::Text)
}

fn row(key: Id) -> ListRow {
    ListRow {
        key,
        title: format!("Row {key}"),
        subtitle: String::new(),
    }
}

fn mount(tree: &Node) -> Shadow {
    let mut shadow = Shadow::default();
    shadow.apply(&reconcile(None, tree).unwrap());
    shadow.check(tree);
    shadow
}

#[test]
fn mounts_defaults_and_patches_only_changed_values_and_resets() {
    let old = screen([
        Node::new(2, Kind::TextField)
            .text("初期😀")
            .label("Name")
            .visible(false)
            .style(Style {
                padding: 8,
                ..Style::default()
            })
            .property(Property::Hint("Exact name".into()))
            .property(Property::Enabled(true))
            .property(Property::Heading(true)),
        Node::new(3, Kind::Spacer),
    ]);
    assert_eq!(
        reconcile(None, &old).unwrap(),
        [
            Op::CreateView(1, Kind::Screen),
            Op::CreateView(2, Kind::TextField),
            Op::UpdateText(2, "初期😀".into()),
            Op::SetLabel(2, "Name".into()),
            Op::UpdateVisibility(2, false),
            Op::UpdateStyle(
                2,
                Style {
                    padding: 8,
                    ..Style::default()
                }
            ),
            Op::UpdateProperties(
                2,
                vec![Property::Hint("Exact name".into()), Property::Heading(true)]
            ),
            Op::CreateView(3, Kind::Spacer),
            Op::InsertChild(1, 2, 0),
            Op::InsertChild(1, 3, 1),
            Op::ReplaceScreen(1),
        ]
    );
    let mut shadow = mount(&old);
    let next = screen([
        Node::new(2, Kind::TextField)
            .property(Property::Heading(true))
            .property(Property::Enabled(false)),
        Node::new(3, Kind::Spacer),
    ]);
    let ops = reconcile(Some(&old), &next).unwrap();
    assert_eq!(
        ops,
        [
            Op::UpdateText(2, String::new()),
            Op::SetLabel(2, String::new()),
            Op::UpdateVisibility(2, true),
            Op::UpdateStyle(2, Style::default()),
            Op::UpdateProperties(
                2,
                vec![Property::Enabled(false), Property::Hint(String::new())]
            ),
        ]
    );
    let field_instance = shadow.views[&2].instance;
    shadow.apply(&ops);
    shadow.check(&next);
    assert_eq!(shadow.views[&2].instance, field_instance);
    assert!(reconcile(Some(&next), &next).unwrap().is_empty());
    let mut reordered = next.clone();
    reordered.children[0].properties.reverse();
    assert!(reconcile(Some(&next), &reordered).unwrap().is_empty());
}

#[test]
fn moves_a_rotation_once_and_leaves_the_stationary_views_attached() {
    let old = screen((2..=7).map(leaf));
    let mut shadow = mount(&old);
    let next = screen([3, 4, 5, 6, 2, 7].into_iter().map(leaf));
    let ops = reconcile(Some(&old), &next).unwrap();
    assert_eq!(ops, [Op::MoveChild(1, 2, 4)]);
    shadow.apply(&ops);
    shadow.check(&next);
}

#[test]
fn replaces_a_full_tree_without_exceeding_the_live_view_limit() {
    let size = MAX_NODES as Id;
    let old = screen((2..=size).map(leaf));
    let next = Node::new(size * 2, Kind::Screen).children((size + 1..size * 2).map(leaf));
    let mut shadow = mount(&old);
    let ops = reconcile(Some(&old), &next).unwrap();
    assert_eq!(ops.len(), MAX_NODES * 4 - 1);
    shadow.apply(&ops);
    shadow.check(&next);
}

#[test]
fn swaps_ancestors_and_replaces_changed_kinds_without_destroying_retained_descendants() {
    let old = screen([Node::new(2, Kind::Column)
        .child(Node::new(3, Kind::Row).child(
            Node::new(4, Kind::Column).children([Node::new(5, Kind::TextField), leaf(6)]),
        ))]);
    let mut shadow = mount(&old);
    let field = shadow.views[&5].instance;
    let changed = shadow.views[&4].instance;
    let next = Node::new(100, Kind::Screen).child(Node::new(3, Kind::Row).child(
        Node::new(2, Kind::Column).child(
            Node::new(4, Kind::Container).children([Node::new(5, Kind::TextField), leaf(8)]),
        ),
    ));
    let ops = reconcile(Some(&old), &next).unwrap();
    assert_eq!(
        &ops[..8],
        [
            Op::RemoveChild(4, 5),
            Op::RemoveChild(4, 6),
            Op::RemoveView(6),
            Op::RemoveChild(3, 4),
            Op::RemoveView(4),
            Op::RemoveChild(2, 3),
            Op::RemoveChild(1, 2),
            Op::RemoveView(1),
        ]
    );
    assert_eq!(ops.last(), Some(&Op::ReplaceScreen(100)));
    shadow.apply(&ops);
    shadow.check(&next);
    assert_eq!(shadow.views[&5].instance, field);
    assert_ne!(shadow.views[&4].instance, changed);
}

#[test]
fn splices_adjacent_large_list_updates_and_leaves_remote_rows_alone() {
    let rows: Arc<[_]> = (1..=10_000).map(row).collect();
    let old = screen([Node::new(2, Kind::VirtualizedList).rows(rows.clone())]);
    let mut shadow = mount(&old);
    let unchanged = screen([Node::new(2, Kind::VirtualizedList).rows(rows.clone())]);
    assert!(reconcile(Some(&old), &unchanged).unwrap().is_empty());

    let mut modified = rows.to_vec();
    for index in [100, 101, 9_000] {
        modified[index].subtitle = "Changed".into();
    }
    let next = screen([Node::new(2, Kind::VirtualizedList).rows(modified.clone().into())]);
    let ops = reconcile(Some(&old), &next).unwrap();
    assert_eq!(
        ops,
        [
            Op::SpliceRows(2, 100, 2, modified[100..102].to_vec()),
            Op::SpliceRows(2, 9_000, 1, modified[9_000..9_001].to_vec()),
        ]
    );
    shadow.apply(&ops);
    shadow.check(&next);

    modified[5].subtitle = "Before".into();
    modified[9_999].title = "After".into();
    modified[200..210].reverse();
    modified.splice(1_000..1_002, [row(20_001)]);
    let reordered = screen([Node::new(2, Kind::VirtualizedList).rows(modified.clone().into())]);
    let ops = reconcile(Some(&next), &reordered).unwrap();
    assert_eq!(
        ops,
        [
            Op::SpliceRows(2, 5, 1, modified[5..6].to_vec()),
            Op::SpliceRows(2, 200, 802, modified[200..1_001].to_vec()),
            Op::SpliceRows(2, 9_998, 1, modified[9_998..9_999].to_vec()),
        ]
    );
    shadow.apply(&ops);
    shadow.check(&reordered);
}

#[test]
fn bounds_the_patch_and_coalesces_fragmented_lists_when_needed() {
    let rows: Arc<[_]> = (1..=MAX_ROWS as Id).map(row).collect();
    let old = screen([Node::new(2, Kind::VirtualizedList).rows(rows.clone())]);
    let mut modified = rows.to_vec();
    for row in modified.iter_mut().step_by(2) {
        row.subtitle = "Changed".into();
    }
    let next = screen([Node::new(2, Kind::VirtualizedList).rows(modified.clone().into())]);
    let ops = reconcile(Some(&old), &next).unwrap();
    assert_eq!(
        ops,
        [Op::SpliceRows(
            2,
            0,
            MAX_ROWS as Id - 1,
            modified[..MAX_ROWS - 1].to_vec()
        )]
    );
    let mut shadow = mount(&old);
    shadow.apply(&ops);
    shadow.check(&next);

    let previous = screen((2..=MAX_NODES as Id).map(leaf));
    let replacement =
        screen((2..=MAX_NODES as Id).map(|id| Node::new(id, Kind::Button).text("Changed")));
    assert_eq!(
        reconcile(Some(&previous), &replacement),
        Err(TreeError::Operations)
    );
    let text = "0".repeat(MAX_TEXT);
    let large = screen([Node::new(2, Kind::VirtualizedList).rows(
        (1..=129)
            .map(|key| ListRow {
                key,
                title: text.clone(),
                subtitle: text.clone(),
            })
            .collect(),
    )]);
    assert_eq!(reconcile(None, &large), Err(TreeError::Payload));
}

#[test]
fn rejects_invalid_declarations_and_accepts_limit_values() {
    let too_long = "😀".repeat(MAX_TEXT / 4 + 1);
    let valid_row = row(1);
    let list = |rows: Vec<_>| screen([Node::new(2, Kind::VirtualizedList).rows(rows.into())]);
    let cases = [
        (leaf(1), TreeError::ScreenPlacement),
        (screen([screen([])]), TreeError::DuplicateId(1)),
        (
            screen([Node::new(2, Kind::Screen)]),
            TreeError::ScreenPlacement,
        ),
        (screen([leaf(0)]), TreeError::InvalidId(0)),
        (screen([leaf(u32::MAX)]), TreeError::InvalidId(u32::MAX)),
        (
            screen([leaf(2), Node::new(3, Kind::Column).child(leaf(2))]),
            TreeError::DuplicateId(2),
        ),
        (screen([leaf(2).child(leaf(3))]), TreeError::Children(2)),
        (
            screen([Node::new(2, Kind::ScrollView).children([leaf(3), leaf(4)])]),
            TreeError::Children(2),
        ),
        (
            screen([Node::new(2, Kind::Column).text("unsupported")]),
            TreeError::TextKind(2),
        ),
        (screen([leaf(2).label(&too_long)]), TreeError::TextLength(2)),
        (
            screen([leaf(2).style(Style {
                weight: 101,
                ..Style::default()
            })]),
            TreeError::Style(2),
        ),
        (
            screen([leaf(2).style(Style {
                width: 2049,
                ..Style::default()
            })]),
            TreeError::Style(2),
        ),
        (
            screen([leaf(2)
                .property(Property::Heading(true))
                .property(Property::Heading(false))]),
            TreeError::DuplicateProperty(2),
        ),
        (
            screen([leaf(2).property(Property::Value(u32::MAX))]),
            TreeError::PropertyValue(2),
        ),
        (
            screen([leaf(2).property(Property::Options(vec![String::new(); MAX_OPTIONS + 1]))]),
            TreeError::PropertyValue(2),
        ),
        (
            screen([leaf(2).property(Property::Options(vec![too_long.clone()]))]),
            TreeError::TextLength(2),
        ),
        (
            screen([leaf(2).rows(vec![valid_row.clone()].into())]),
            TreeError::RowKind(2),
        ),
        (list(vec![row(0)]), TreeError::InvalidRowKey(2, 0)),
        (
            list(vec![row(u32::MAX)]),
            TreeError::InvalidRowKey(2, u32::MAX),
        ),
        (
            list(vec![valid_row.clone(), valid_row.clone()]),
            TreeError::DuplicateRowKey(2, 1),
        ),
        (
            list(vec![ListRow {
                title: too_long,
                ..valid_row.clone()
            }]),
            TreeError::TextLength(2),
        ),
        (list(vec![valid_row; MAX_ROWS + 1]), TreeError::RowCount(2)),
        (
            screen((2..=MAX_NODES as Id + 1).map(leaf)),
            TreeError::NodeCount,
        ),
    ];
    for (tree, error) in cases {
        assert_eq!(reconcile(None, &tree), Err(error));
    }

    let partial = Node::new(MAX_DEPTH as Id, Kind::Column);
    let nested = (2..MAX_DEPTH as Id).rev().fold(partial, |content, id| {
        Node::new(id, Kind::Column).child(content)
    });
    assert!(reconcile(None, &screen([nested.clone()])).is_ok());
    assert_eq!(
        reconcile(None, &screen([Node::new(100, Kind::Column).child(nested)])),
        Err(TreeError::Depth)
    );
    assert!(reconcile(None, &screen((2..=MAX_NODES as Id).map(leaf))).is_ok());
    let boundary = screen([leaf(i32::MAX as Id)
        .text("😀".repeat(MAX_TEXT / 4))
        .style(Style {
            weight: 100,
            height: 2048,
            ..Style::default()
        })
        .property(Property::Value(i32::MAX as u32))
        .property(Property::Options(vec![String::new(); MAX_OPTIONS]))]);
    assert!(reconcile(None, &boundary).is_ok());
}

struct Random(u64);

impl Random {
    fn below(&mut self, limit: usize) -> usize {
        self.0 = self
            .0
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1);
        ((self.0 >> 32) as usize) % limit
    }

    fn tree(&mut self) -> Node {
        let mut root = Node::new(1, Kind::Screen);
        let mut parents = vec![1];
        for id in 2..40 {
            let node = match self.below(8) {
                0 => continue,
                1 => Node::new(id, Kind::Column),
                2 => Node::new(id, Kind::Row),
                3 => Node::new(id, Kind::TextField).text(format!("Value {}", self.below(20))),
                4 => Node::new(id, Kind::Button)
                    .text("Tap")
                    .property(Property::Enabled(self.below(2) == 0)),
                5 => Node::new(id, Kind::VirtualizedList)
                    .rows((1..=10).filter(|_| self.below(2) == 0).map(row).collect()),
                6 => leaf(id).visible(self.below(2) == 0),
                _ => Node::new(id, Kind::Spacer),
            };
            let parent = parents[self.below(parents.len())];
            if node.kind.can_host() {
                parents.push(id);
            }
            let children = &mut find_mut(&mut root, parent).unwrap().children;
            children.insert(self.below(children.len() + 1), node);
        }
        root
    }
}

fn find_mut(node: &mut Node, id: Id) -> Option<&mut Node> {
    if node.id == id {
        Some(node)
    } else {
        node.children
            .iter_mut()
            .find_map(|child| find_mut(child, id))
    }
}

#[test]
fn deterministic_randomized_trees_match_the_shadow_and_retain_instances() {
    let mut random = Random(0xe1_6d_b7);
    let mut previous = random.tree();
    let mut shadow = mount(&previous);
    for _ in 0..300 {
        let next = random.tree();
        let operations = reconcile(Some(&previous), &next).unwrap();
        assert_eq!(operations, reconcile(Some(&previous), &next).unwrap());
        let instances: HashMap<_, _> = shadow
            .views
            .iter()
            .map(|(&id, view)| (id, (view.data.kind, view.instance)))
            .collect();
        shadow.apply(&operations);
        shadow.check(&next);
        for (&id, view) in &shadow.views {
            if let Some(&(kind, instance)) = instances.get(&id) {
                assert_eq!(view.instance == instance, view.data.kind == kind);
            }
        }
        previous = next;
    }
}
