//! Bounded, explicitly little-endian Studio Play messages.
use std::io::{self, Read, Write};
#[derive(Clone, Copy)]
pub(crate) struct FrameTiming {
    pub graphics: [u64; 3],
    pub audio: Option<[u64; 4]>,
}

pub const HEADER_BYTES: usize = 32;
pub const CONTROL_LIMIT: usize = 64 * 1024;
pub const FRAME_LIMIT: usize = 16 * 1024 * 1024;
pub const FRAME_METADATA_BYTES: usize = 48;
pub const HELLO: u16 = 1;
pub const READY: u16 = 2;
pub const START: u16 = 3;
pub const PAUSE: u16 = 4;
pub const RESUME: u16 = 5;
pub const STOP: u16 = 6;
pub const RESULT: u16 = 7;
pub const INPUT: u16 = 8;
pub const FRAME: u16 = 9;
pub const FRAME_RECEIVED: u16 = 10;
pub const PING: u16 = 11;
pub const PONG: u16 = 12;
pub const ERROR: u16 = 13;
pub const STOPPED: u16 = 14;
pub const BOOTSTRAP: u16 = 15;
pub const FAULT: u16 = 16;
pub const LOG_READ: u16 = 17;
pub const LOG_PAGE: u16 = 18;
pub const LOG_DRAINED: u16 = 19;
pub const DEBUG_REQUEST: u16 = 20;
pub const DEBUG_RESPONSE: u16 = 21;
pub const DEBUG_STOPPED: u16 = 22;
pub const DEBUG_FRAME_STOPPED: u16 = 23;
pub const DEBUG_STEP_FAILED: u16 = 24;
pub const DEBUG_SOURCE_STOPPED: u16 = 25;
pub const LOG_PAGE_LIMIT: usize = 16 * 1024;

/// Bounded debugger operations carried over the existing authenticated control channel.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DebugRequest {
    Mappings { epoch: u64, start: u32, count: u16 },
    Breakpoint { epoch: u64, pc: u32, enabled: bool },
    Frames { epoch: u64, start: u32, count: u16 },
    Globals { epoch: u64, start: u32, count: u16 },
    Locals { epoch: u64, frame: u32, start: u32, count: u16 },
    StepFrame { epoch: u64 },
    StepSource { epoch: u64, mode: u8 },
    Breakpoints { epoch: u64, start: u32, count: u16 },
    Write { epoch: u64, local: bool, frame: u32, slot: u32, kind: u8, bits: u64 },
}

impl DebugRequest {
    pub fn decode(payload: &[u8]) -> io::Result<Self> {
        if payload.len() < 9 {
            return Err(invalid("truncated debug request"));
        }
        let epoch = u64::from_le_bytes(payload[1..9].try_into().unwrap());
        if epoch == 0 {
            return Err(invalid("invalid debug epoch"));
        }
        let index = |at: usize| u32::from_le_bytes(payload[at..at + 4].try_into().unwrap());
        let count = |at: usize| u16::from_le_bytes(payload[at..at + 2].try_into().unwrap());
        let result = match payload[0] {
            1 if payload.len() == 15 => Self::Mappings { epoch, start: index(9), count: count(13) },
            2 if payload.len() == 14 && payload[13] <= 1 => {
                Self::Breakpoint { epoch, pc: index(9), enabled: payload[13] == 1 }
            }
            3 if payload.len() == 15 => Self::Frames { epoch, start: index(9), count: count(13) },
            4 if payload.len() == 15 => Self::Globals { epoch, start: index(9), count: count(13) },
            5 if payload.len() == 19 => {
                Self::Locals { epoch, frame: index(9), start: index(13), count: count(17) }
            }
            6 if payload.len() == 9 => Self::StepFrame { epoch },
            7 if payload.len() == 10 && (1..=3).contains(&payload[9]) => {
                Self::StepSource { epoch, mode: payload[9] }
            }
            8 if payload.len() == 15 => {
                Self::Breakpoints { epoch, start: index(9), count: count(13) }
            }
            9 if payload.len() == 27 && payload[9] <= 1 && (1..=4).contains(&payload[18]) => {
                Self::Write {
                    epoch,
                    local: payload[9] == 1,
                    frame: index(10),
                    slot: index(14),
                    kind: payload[18],
                    bits: u64::from_le_bytes(payload[19..27].try_into().unwrap()),
                }
            }
            _ => return Err(invalid("invalid debug request")),
        };
        match result {
            Self::Mappings { count, .. }
            | Self::Frames { count, .. }
            | Self::Globals { count, .. }
            | Self::Locals { count, .. }
            | Self::Breakpoints { count, .. }
                if count == 0 || count > 128 =>
            {
                Err(invalid("invalid debug page size"))
            }
            _ => Ok(result),
        }
    }
}

pub fn encode_log_cursor(sequence: Option<u64>) -> [u8; 9] {
    let mut bytes = [0; 9];
    if let Some(sequence) = sequence {
        bytes[0] = 1;
        bytes[1..].copy_from_slice(&sequence.to_le_bytes());
    }
    bytes
}

pub fn decode_log_cursor(bytes: &[u8]) -> io::Result<Option<u64>> {
    match bytes {
        [0, 0, 0, 0, 0, 0, 0, 0, 0] => Ok(None),
        [1, sequence @ ..] if sequence.len() == 8 => {
            Ok(Some(u64::from_le_bytes(sequence.try_into().unwrap())))
        }
        _ => Err(invalid("Invalid Studio log cursor")),
    }
}
pub const RGBA8: u32 = 1;
pub fn invalid(message: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Header {
    pub kind: u16,
    pub length: usize,
    pub sequence: u64,
    pub request: u64,
}
impl Header {
    fn validate(self) -> io::Result<()> {
        if !(HELLO..=DEBUG_SOURCE_STOPPED).contains(&self.kind) || self.sequence == 0 {
            return Err(invalid("invalid Studio message type/sequence"));
        }
        if self.length
            > match self.kind {
                FRAME => FRAME_LIMIT,
                LOG_PAGE => LOG_PAGE_LIMIT - HEADER_BYTES,
                _ => CONTROL_LIMIT,
            }
        {
            return Err(invalid("Studio payload exceeds limit"));
        }
        Ok(())
    }
    pub fn encode(self) -> io::Result<[u8; HEADER_BYTES]> {
        self.validate()?;
        let mut b = [0; HEADER_BYTES];
        b[..4].copy_from_slice(b"PST1");
        b[4..6].copy_from_slice(&4u16.to_le_bytes());
        b[8..10].copy_from_slice(&self.kind.to_le_bytes());
        b[12..16].copy_from_slice(&(self.length as u32).to_le_bytes());
        b[16..24].copy_from_slice(&self.sequence.to_le_bytes());
        b[24..32].copy_from_slice(&self.request.to_le_bytes());
        Ok(b)
    }
    pub fn decode(b: &[u8; HEADER_BYTES]) -> io::Result<Self> {
        if &b[..4] != b"PST1" || b[4..8] != [4, 0, 0, 0] || b[10..12] != [0, 0] {
            return Err(invalid(
                "incompatible Studio Play protocol: required 4.0, or invalid magic/flags",
            ));
        }
        let h = Self {
            kind: u16::from_le_bytes(b[8..10].try_into().unwrap()),
            length: u32::from_le_bytes(b[12..16].try_into().unwrap()) as usize,
            sequence: u64::from_le_bytes(b[16..24].try_into().unwrap()),
            request: u64::from_le_bytes(b[24..32].try_into().unwrap()),
        };
        h.validate()?;
        Ok(h)
    }
}
#[derive(Debug)]
pub struct Message {
    pub header: Header,
    pub payload: Vec<u8>,
}
pub struct Reader<R> {
    input: R,
    sequence: u64,
}
impl<R: Read> Reader<R> {
    pub fn new(input: R) -> Self {
        Self { input, sequence: 0 }
    }
    pub fn receive(&mut self) -> io::Result<Message> {
        self.receive_bounded(FRAME_LIMIT)
    }
    pub fn receive_control(&mut self) -> io::Result<Message> {
        self.receive_bounded(CONTROL_LIMIT)
    }
    fn receive_bounded(&mut self, limit: usize) -> io::Result<Message> {
        let mut bytes = [0; HEADER_BYTES];
        self.input.read_exact(&mut bytes)?;
        let header = Header::decode(&bytes)?;
        if header.length > limit {
            return Err(invalid("payload exceeds channel limit"));
        }
        if header.sequence <= self.sequence {
            return Err(invalid("non-monotonic Studio sequence"));
        }
        self.sequence = header.sequence;
        let mut payload = vec![0; header.length];
        self.input.read_exact(&mut payload)?;
        Ok(Message { header, payload })
    }
}
pub struct Writer<W> {
    output: W,
    sequence: u64,
}
impl<W: Write> Writer<W> {
    pub fn new(output: W) -> Self {
        Self { output, sequence: 0 }
    }
    pub fn send(&mut self, kind: u16, request: u64, payload: &[u8]) -> io::Result<()> {
        self.sequence =
            self.sequence.checked_add(1).ok_or_else(|| invalid("sequence exhausted"))?;
        self.output.write_all(
            &Header { kind, request, sequence: self.sequence, length: payload.len() }.encode()?,
        )?;
        self.output.write_all(payload)?;
        self.output.flush()
    }
}
#[derive(Debug)]
pub struct Bootstrap {
    pub session: [u8; 16],
    pub token: [u8; 32],
    pub control_port: u16,
    pub video_port: u16,
    pub disposable: bool,
    pub program_sha256: [u8; 32],
}
impl Bootstrap {
    pub fn read(input: impl Read) -> io::Result<Self> {
        let m = Reader::new(input).receive()?;
        let p = &m.payload;
        if m.header.kind != BOOTSTRAP || m.header.request != 0 || p.len() != 85 || p[52] > 1 {
            return Err(invalid("invalid Studio bootstrap"));
        }
        let b = Self {
            session: p[..16].try_into().unwrap(),
            token: p[16..48].try_into().unwrap(),
            control_port: u16::from_le_bytes(p[48..50].try_into().unwrap()),
            video_port: u16::from_le_bytes(p[50..52].try_into().unwrap()),
            disposable: p[52] != 0,
            program_sha256: p[53..85].try_into().unwrap(),
        };
        if b.control_port == 0 || b.video_port == 0 || b.control_port == b.video_port {
            return Err(invalid("invalid Studio ports"));
        }
        Ok(b)
    }
    pub fn hello(&self, role: u8) -> Vec<u8> {
        let mut p = Vec::with_capacity(49);
        p.extend_from_slice(&self.session);
        p.extend_from_slice(&self.token);
        p.push(role);
        p
    }
}
pub fn frame_bytes(width: u32, height: u32, stride: u32) -> io::Result<usize> {
    if width == 0 || height == 0 || stride != width {
        return Err(invalid("invalid frame dimensions/stride"));
    }
    (stride as usize)
        .checked_mul(height as usize)
        .and_then(|n| n.checked_mul(4))
        .filter(|n| *n <= FRAME_LIMIT - FRAME_METADATA_BYTES)
        .ok_or_else(|| invalid("frame exceeds limit"))
}

#[cfg(test)]
mod tests {
    use super::*;
    fn fixture() -> Vec<u8> {
        let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../devtools/studio-protocol/fixtures/pause.hex");
        std::fs::read_to_string(root)
            .unwrap()
            .split_whitespace()
            .map(|s| u8::from_str_radix(s, 16).unwrap())
            .collect()
    }
    #[test]
    fn header_matches_shared_fixture() {
        let expected = fixture();
        let actual = Header { kind: PAUSE, length: 0, sequence: 1, request: 42 }.encode().unwrap();
        assert_eq!(actual.as_slice(), expected);
        assert_eq!(Header::decode(&actual).unwrap().request, 42);
    }
    #[test]
    fn debug_requests_reject_bad_epochs_and_unbounded_pages() {
        let mut bytes = vec![5];
        bytes.extend_from_slice(&7u64.to_le_bytes());
        bytes.extend_from_slice(&2u32.to_le_bytes());
        bytes.extend_from_slice(&12u32.to_le_bytes());
        bytes.extend_from_slice(&128u16.to_le_bytes());
        assert_eq!(
            DebugRequest::decode(&bytes).unwrap(),
            DebugRequest::Locals { epoch: 7, frame: 2, start: 12, count: 128 }
        );
        for length in 0..bytes.len() {
            assert!(DebugRequest::decode(&bytes[..length]).is_err());
        }
        bytes[17..19].copy_from_slice(&129u16.to_le_bytes());
        assert!(DebugRequest::decode(&bytes).is_err());
        bytes[17..19].copy_from_slice(&1u16.to_le_bytes());
        bytes[1..9].copy_from_slice(&0u64.to_le_bytes());
        assert!(DebugRequest::decode(&bytes).is_err());
        let mut frame = vec![6];
        frame.extend_from_slice(&9u64.to_le_bytes());
        assert_eq!(DebugRequest::decode(&frame).unwrap(), DebugRequest::StepFrame { epoch: 9 });
    }
    #[test]
    fn truncation_replay_and_invalid_header_fail() {
        let bytes = fixture();
        assert!(Reader::new(&bytes[..31]).receive().is_err());
        let repeated = [bytes.as_slice(), bytes.as_slice()].concat();
        let mut r = Reader::new(repeated.as_slice());
        assert!(r.receive().is_ok());
        assert!(r.receive().is_err());
        for offset in [0, 4, 6, 8, 10] {
            let mut bad: [u8; 32] = bytes.clone().try_into().unwrap();
            bad[offset] = 255;
            assert!(Header::decode(&bad).is_err());
        }
        assert!(
            Header { kind: INPUT, length: CONTROL_LIMIT + 1, sequence: 1, request: 0 }
                .encode()
                .is_err()
        );
        assert!(frame_bytes(u32::MAX, u32::MAX, u32::MAX).is_err());
        assert!(frame_bytes(640, 360, 641).is_err());
        assert_eq!(frame_bytes(640, 360, 640).unwrap(), 921600);
    }
    #[test]
    fn cursor_presence_preserves_zero_and_u64_max() {
        for sequence in [None, Some(0), Some(u64::MAX)] {
            assert_eq!(decode_log_cursor(&encode_log_cursor(sequence)).unwrap(), sequence);
        }
        let mut malformed = encode_log_cursor(Some(42));
        malformed[0] = 0;
        assert!(decode_log_cursor(&malformed).is_err());
    }
    #[test]
    fn fragmented_reads_and_writes_preserve_messages() {
        struct Short<'a>(&'a [u8]);
        impl Read for Short<'_> {
            fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
                let n = b.len().min(3).min(self.0.len());
                b[..n].copy_from_slice(&self.0[..n]);
                self.0 = &self.0[n..];
                Ok(n)
            }
        }
        let mut bytes = Vec::new();
        Writer::new(&mut bytes).send(INPUT, 9, &[1, 2, 3]).unwrap();
        let m = Reader::new(Short(&bytes)).receive().unwrap();
        assert_eq!(m.payload, [1, 2, 3]);
        assert_eq!(m.header.request, 9);
        assert!(Reader::new(&bytes[..bytes.len() - 1]).receive().is_err());
    }
}
