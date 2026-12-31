use native_ui::{Id, Kind, Node, Property, Style, Typography};

/// Build a title with native accessibility heading semantics.
pub fn heading(id: Id, text: impl Into<String>) -> Node {
    Node::new(id, Kind::Text)
        .text(text)
        .property(Property::Heading(true))
        .style(Style {
            typography: Typography::Title,
            ..Style::default()
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn declares_a_heading_with_the_callers_identity_and_text() {
        let node = heading(42, "Counter");
        assert_eq!(node.id, 42);
        assert_eq!(node.kind, Kind::Text);
        assert_eq!(node.text, "Counter");
        assert_eq!(node.style.typography, Typography::Title);
        assert_eq!(node.properties, [Property::Heading(true)]);
    }
}
