use prometeu_host_desktop_winit::studio::wire::pb::{self, envelope::Payload};
use prometeu_host_desktop_winit::studio::wire::*;

#[test]
fn frame_round_trip_preserves_pixels_and_identity() {
    let frame = pb::Frame {
        session: (0..16).collect(),
        width: 2,
        height: 1,
        stride: 2,
        format: RGBA8,
        pixels: vec![255, 0, 0, 255, 0, 0, 255, 128],
        ..Default::default()
    };
    let mut bytes = Vec::new();
    Writer::new(&mut bytes).send(0, Payload::Frame(frame.clone())).unwrap();
    let message = Reader::new(bytes.as_slice()).receive().unwrap();
    assert_eq!(message.payload, Some(Payload::Frame(frame)));
}

#[test]
fn bootstrap_rejects_bad_ports_and_preserves_identity() {
    let mut bootstrap = pb::Bootstrap {
        session: vec![3; 16],
        token: vec![7; 32],
        control_port: 1234,
        video_port: 1235,
        disposable: true,
        program_sha256: vec![0xab; 32],
        ..Default::default()
    };
    let mut bytes = Vec::new();
    Writer::new(&mut bytes).send(0, Payload::Bootstrap(bootstrap.clone())).unwrap();
    let boot = Bootstrap::read(bytes.as_slice()).unwrap();
    assert!(boot.disposable);
    assert_eq!(boot.program_sha256, [0xab; 32]);
    assert!(matches!(boot.hello(1), Payload::Hello(hello) if hello.role == 1));
    bootstrap.video_port = bootstrap.control_port;
    bytes.clear();
    Writer::new(&mut bytes).send(0, Payload::Bootstrap(bootstrap)).unwrap();
    assert!(Bootstrap::read(bytes.as_slice()).is_err());
}
