use std::{
    fmt::Debug,
    hint::black_box,
    sync::Arc,
    time::{Duration, Instant},
};

use native_bridge::{
    Session,
    protocol::{self, Body, Error, Frame, Request},
};
use native_ui::{Environment, Event, Kind, ListRow, Node, Op, reconcile};

const SAMPLES: usize = 41;
const WARMUP_SAMPLES: usize = 3;
const SAMPLE_TARGET: Duration = Duration::from_millis(2);
const MAX_REPETITIONS: usize = 16_384;
const ROW_COUNT: u32 = 10_000;
const LIST_ID: u32 = 2;
const COUNTER_ID: u32 = 3;

fn main() {
    benchmark_protocol();
    benchmark_reconciliation();
    benchmark_session();
}

fn measure(repetitions: usize, operation: &mut impl FnMut()) -> Duration {
    let start = Instant::now();
    for _ in 0..repetitions {
        operation();
    }
    start.elapsed()
}

fn benchmark(name: &str, mut operation: impl FnMut()) {
    // Amortize clock overhead for fast operations and bound calibration work.
    let mut repetitions = 1;
    while measure(repetitions, &mut operation) < SAMPLE_TARGET && repetitions < MAX_REPETITIONS {
        repetitions *= 2;
    }
    for _ in 0..WARMUP_SAMPLES {
        measure(repetitions, &mut operation);
    }

    let mut samples: [u128; SAMPLES] =
        std::array::from_fn(|_| measure(repetitions, &mut operation).as_nanos());
    samples.sort_unstable();
    // Nearest-rank percentiles of batch means, rounded to whole nanoseconds.
    let percentile = |percent: usize| {
        let elapsed = samples[(percent * SAMPLES).div_ceil(100) - 1];
        (elapsed + repetitions as u128 / 2) / repetitions as u128
    };
    println!(
        "BENCH {name} {} {} {SAMPLES}",
        percentile(50),
        percentile(95)
    );
}

fn checked<T>(result: Result<T, impl Debug>, operation: &str) -> T {
    result.unwrap_or_else(|error| panic!("{operation}: {error:?}"))
}

fn request_bytes(request: &Request) -> Vec<u8> {
    checked(
        postcard::to_allocvec(&([b'R', b'N', protocol::VERSION, 0], request)),
        "encode request",
    )
}

fn read_frame(bytes: &[u8]) -> Frame {
    let body = bytes
        .strip_prefix(&[b'R', b'N', protocol::VERSION, 1])
        .unwrap_or_else(|| panic!("expected bridge frame header"));
    let (frame, tail) = checked(postcard::take_from_bytes(body), "decode frame");
    assert!(tail.is_empty());
    frame
}

fn check_revision(frame: &Frame, epoch: u32, base: u32, serial: u32) {
    assert_eq!(
        (frame.epoch, frame.base, frame.revision, frame.serial),
        (epoch, base, base + 1, serial),
    );
}

fn benchmark_protocol() {
    let frame = Frame {
        epoch: 300,
        base: 0,
        revision: 1,
        serial: 129,
        can_go_back: false,
        snapshot: vec![3, 0, 0, 0, 0, 0],
        operations: checked(reconcile(None, &counter("0")), "mount counter"),
    };
    let mut out = Vec::new();
    checked(protocol::encode_into(&frame, &mut out), "encode frame");
    let decoded = read_frame(&out);
    check_revision(&decoded, frame.epoch, frame.base, frame.serial);
    assert_eq!(decoded.operations, frame.operations);
    assert_eq!(decoded.snapshot, frame.snapshot);
    assert_eq!(decoded.can_go_back, frame.can_go_back);
    benchmark("frame_encode", || {
        checked(
            protocol::encode_into(black_box(&frame), &mut out),
            "encode frame",
        );
        black_box(out.as_slice());
    });

    let request = Request {
        epoch: 300,
        base: 1,
        serial: 130,
        body: Body::Batch(vec![
            Event::Tap(4),
            Event::Edit(301, "Café 東京".into()),
            Event::Select(LIST_ID, ROW_COUNT / 2),
            Event::Foreground(true),
        ]),
    };
    let bytes = request_bytes(&request);
    assert_eq!(checked(protocol::decode(&bytes), "decode request"), request);
    benchmark("request_decode", || {
        black_box(checked(
            protocol::decode(black_box(&bytes)),
            "decode request",
        ));
    });
}

fn counter(value: &str) -> Node {
    Node::new(1, Kind::Screen).child(Node::new(2, Kind::Column).children([
        Node::new(COUNTER_ID, Kind::Text).text(value),
        Node::new(4, Kind::Button).text("Increase"),
    ]))
}

fn list(rows: Arc<[ListRow]>) -> Node {
    Node::new(1, Kind::Screen).child(Node::new(LIST_ID, Kind::VirtualizedList).rows(rows))
}

fn filtered(rows: &[ListRow], query: &str) -> Node {
    list(
        rows.iter()
            .filter(|row| row.subtitle.contains(query))
            .cloned()
            .collect(),
    )
}

fn benchmark_reconciliation() {
    let before = counter("41");
    let after = counter("42");
    assert_eq!(
        checked(reconcile(Some(&before), &after), "update counter"),
        [Op::UpdateText(COUNTER_ID, "42".into())],
    );
    benchmark("counter_reconcile", || {
        black_box(checked(
            reconcile(Some(black_box(&before)), black_box(&after)),
            "update counter",
        ));
    });

    let rows: Arc<[ListRow]> = (1..=ROW_COUNT)
        .map(|key| ListRow {
            key,
            title: format!("Entry {key}"),
            subtitle: if key % 10 == 0 { "active" } else { "archived" }.into(),
        })
        .collect();
    let original = list(rows.clone());
    let mount = checked(reconcile(None, &original), "mount list");
    assert!(mount.contains(&Op::CreateView(LIST_ID, Kind::VirtualizedList)));
    assert!(mount.contains(&Op::ReplaceScreen(original.id)));
    assert!(mount.iter().any(|op| {
        matches!(op, Op::SpliceRows(LIST_ID, 0, 0, inserted) if inserted.as_slice() == rows.as_ref())
    }));
    drop(mount);
    benchmark("list_first_mount", || {
        black_box(checked(reconcile(None, black_box(&original)), "mount list"));
    });

    let unchanged = list(rows.clone());
    assert!(Arc::ptr_eq(
        &original.children[0].rows,
        &unchanged.children[0].rows,
    ));
    assert!(checked(reconcile(Some(&original), &unchanged), "reuse list").is_empty());
    benchmark("list_arc_noop", || {
        black_box(checked(
            reconcile(Some(black_box(&original)), black_box(&unchanged)),
            "reuse list",
        ));
    });

    let index = ROW_COUNT / 2;
    let mut changed_rows = rows.to_vec();
    changed_rows[index as usize].subtitle = "updated".into();
    let changed = list(changed_rows.into());
    assert_eq!(
        checked(reconcile(Some(&original), &changed), "update list"),
        [Op::SpliceRows(
            LIST_ID,
            index,
            1,
            vec![changed.children[0].rows[index as usize].clone()],
        )],
    );
    benchmark("list_targeted_update", || {
        black_box(checked(
            reconcile(Some(black_box(&original)), black_box(&changed)),
            "update list",
        ));
    });

    let query = "active";
    let selection = filtered(&rows, query);
    let ops = checked(reconcile(Some(&original), &selection), "apply list filter");
    let mut applied = rows.to_vec();
    for op in ops {
        let Op::SpliceRows(LIST_ID, start, remove, inserted) = op else {
            panic!("filter must preserve the mounted list");
        };
        applied.splice(start as usize..(start + remove) as usize, inserted);
    }
    assert_eq!(applied.as_slice(), selection.children[0].rows.as_ref());
    assert!(
        applied
            .iter()
            .map(|row| row.key)
            .eq((10..=ROW_COUNT).step_by(10))
    );
    benchmark("list_filter", || {
        let selection = filtered(black_box(&rows), black_box(query));
        black_box(checked(
            reconcile(Some(black_box(&original)), &selection),
            "apply list filter",
        ));
    });
}

fn benchmark_session() {
    let mut session = Session::default();
    let mount = request_bytes(&Request {
        epoch: 2,
        base: 0,
        serial: 1,
        body: Body::Mount(Environment::default(), vec![]),
    });
    let frame = read_frame(checked(session.exchange(&mount), "mount session"));
    check_revision(&frame, 2, 0, 1);
    assert!(!frame.snapshot.is_empty());
    assert!(
        frame
            .operations
            .iter()
            .any(|op| matches!(op, Op::ReplaceScreen(_)))
    );

    // The serial and base are current. Only the former renderer's epoch is stale.
    let stale = request_bytes(&Request {
        epoch: 1,
        base: frame.revision,
        serial: 2,
        body: Body::Batch(vec![Event::Appearance(0xabcdef, 0x123456)]),
    });
    assert_eq!(session.exchange(&stale), Err(Error::Stale));
    benchmark("session_stale_event", || {
        assert_eq!(
            black_box(session.exchange(black_box(&stale))),
            Err(Error::Stale)
        );
    });

    let mut revision = frame.revision;
    let mut round_trip = || {
        let base = black_box(revision);
        let request = request_bytes(&Request {
            epoch: 2,
            base,
            serial: base + 1,
            body: Body::Batch(vec![Event::Appearance(0xabcdef, 0x123456)]),
        });
        let reply = read_frame(checked(
            session.exchange(black_box(&request)),
            "exchange appearance event",
        ));
        revision = reply.revision;
        reply
    };
    let reply = round_trip();
    check_revision(&reply, 2, 1, 2);
    assert!(!reply.snapshot.is_empty());
    benchmark("session_round_trip", || {
        black_box(round_trip());
    });
}
