#![cfg(test)]

use native_bridge::{
    Session,
    protocol::{self, Body, Error, Frame, Request},
};
use native_ui::{Environment, Event, Kind, Op};

const MOUNT: &[u8] = include_bytes!("../../../tests/fixtures/mount.bin");
const BATCH: &[u8] = include_bytes!("../../../tests/fixtures/batch.bin");
const FRAME: &[u8] = include_bytes!("../../../tests/fixtures/frame.bin");

fn packet(epoch: u32, base: u32, serial: u32, body: Body) -> Vec<u8> {
    postcard::to_allocvec(&(
        [b'R', b'N', protocol::VERSION, 0],
        Request {
            epoch,
            base,
            serial,
            body,
        },
    ))
    .unwrap()
}

#[test]
fn kotlin_events_and_rust_reply_match_shared_bytes() {
    let request = protocol::decode(MOUNT).unwrap();
    assert_eq!((request.epoch, request.base, request.serial), (300, 0, 129));
    let Body::Mount(env, saved) = request.body else {
        panic!("wrong request")
    };
    assert_eq!(
        env,
        Environment {
            name: "Café 😀".into(),
            files_dir: "/tmp/rnat".into(),
            language: "en-US".into(),
            night: true,
            high_contrast: false,
            reduced_motion: true,
            version: "1.0".into(),
            modules: "core".into(),
            link: "app://x".into()
        }
    );
    assert_eq!(saved, [0, 128, 255]);
    let actions = vec![
        Event::Tap(300),
        Event::Edit(300, "Café 😀".into()),
        Event::Back,
        Event::Foreground(false),
        Event::Link("app://x".into()),
    ];
    assert_eq!(packet(300, 1, 130, Body::Batch(actions)), BATCH);
    assert_eq!(
        protocol::encode(&Frame {
            epoch: 300,
            base: 0,
            revision: 1,
            serial: 129,
            can_go_back: true,
            snapshot: saved,
            operations: vec![
                Op::CreateView(1, Kind::Screen),
                Op::CreateView(300, Kind::TextField),
                Op::InsertChild(1, 300, 0),
                Op::UpdateText(300, "Café 😀".into()),
                Op::SetLabel(300, "入力".into()),
                Op::ReplaceScreen(1),
            ],
        })
        .unwrap(),
        FRAME
    );
}

#[test]
fn rejects_wrong_version_truncation_unknown_overlong_and_extra_bytes() {
    for i in 0..MOUNT.len() {
        assert!(protocol::decode(&MOUNT[..i]).is_err());
    }
    let mut invalid = BATCH.to_vec();
    invalid[2] = 127;
    assert_eq!(protocol::decode(&invalid), Err(Error::Incompatible));
    assert_eq!(
        protocol::decode(&[BATCH, &[0]].concat()),
        Err(Error::Malformed)
    );
    assert_eq!(
        protocol::decode(&[&BATCH[..4], &[0xac, 0x82, 0], &BATCH[6..]].concat()),
        Err(Error::Malformed)
    );
    assert_eq!(
        protocol::decode(&[0; protocol::MAX_REQUEST + 1]),
        Err(Error::Oversized)
    );
    assert_eq!(
        protocol::decode(&packet(1, 1, 1, Body::Batch(vec![Event::Back; 65]))),
        Err(Error::Oversized)
    );
    assert_eq!(
        protocol::decode(&packet(
            1,
            1,
            1,
            Body::Batch(vec![Event::Edit(1, "🔥".repeat(2049))])
        )),
        Err(Error::Oversized)
    );
}

#[test]
fn a_new_renderer_replaces_the_epoch_and_replay_never_dispatches() {
    let mut session = Session::default();
    let mount = |epoch, serial| {
        packet(
            epoch,
            0,
            serial,
            Body::Mount(Environment::default(), vec![]),
        )
    };
    let batch = |epoch, base, serial| {
        packet(
            epoch,
            base,
            serial,
            Body::Batch(vec![Event::Foreground(true)]),
        )
    };
    assert_eq!(session.exchange(&batch(1, 1, 1)), Err(Error::Stale));
    session.exchange(&mount(1, 1)).unwrap();
    session.exchange(&batch(1, 1, 2)).unwrap();
    assert_eq!(session.exchange(&batch(1, 1, 2)), Err(Error::Stale));
    assert_eq!(session.exchange(&batch(1, 2, 1)), Err(Error::Stale));
    session.exchange(&mount(2, 3)).unwrap();
    assert_eq!(session.exchange(&mount(1, 4)), Err(Error::Stale));
    assert_eq!(session.exchange(&batch(1, 1, 4)), Err(Error::Stale));
    session.exchange(&batch(2, 1, 4)).unwrap();
}
