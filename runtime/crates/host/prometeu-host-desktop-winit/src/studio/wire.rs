//! Bounded, length-prefixed Studio Play protobuf messages.
mod generated {
    include!(concat!(env!("OUT_DIR"), "/wire/mod.rs"));
}
pub use generated::play as pb;
use protobuf::Message as _;
use std::io::{self, Read, Write};
#[derive(Clone, Copy)]
pub(crate) struct FrameTiming {
    pub graphics: [u64; 3],
    pub audio: Option<[u64; 4]>,
}

pub const CONTROL_LIMIT: usize = 64 * 1024;
pub const FRAME_LIMIT: usize = 16 * 1024 * 1024;
// Reserve room for protobuf envelope and frame metadata at the largest pixel size.
pub const FRAME_METADATA_BYTES: usize = 512;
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

pub const RGBA8: u32 = 1;
pub fn invalid(message: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message)
}

pub struct Reader<R> {
    input: R,
    sequence: u64,
}
impl<R: Read> Reader<R> {
    pub fn new(input: R) -> Self {
        Self { input, sequence: 0 }
    }
    pub fn receive(&mut self) -> io::Result<pb::Envelope> {
        self.receive_bounded(FRAME_LIMIT)
    }
    pub fn receive_control(&mut self) -> io::Result<pb::Envelope> {
        self.receive_bounded(CONTROL_LIMIT)
    }
    fn receive_bounded(&mut self, limit: usize) -> io::Result<pb::Envelope> {
        let mut length = [0; 4];
        self.input.read_exact(&mut length)?;
        let length = u32::from_le_bytes(length) as usize;
        if length == 0 || length > limit {
            return Err(invalid("payload exceeds channel limit"));
        }
        let mut bytes = vec![0; length];
        self.input.read_exact(&mut bytes)?;
        let envelope = pb::Envelope::parse_from_bytes(&bytes)
            .map_err(|_| invalid("invalid Studio protobuf"))?;
        if envelope.version != 1
            || envelope.sequence == 0
            || envelope.sequence <= self.sequence
            || envelope.payload.is_none()
        {
            return Err(invalid("invalid Studio version, sequence or payload"));
        }
        validate_payload(envelope.payload.as_ref().unwrap(), length)?;
        self.sequence = envelope.sequence;
        Ok(envelope)
    }
}
fn validate_payload(payload: &pb::envelope::Payload, length: usize) -> io::Result<()> {
    use pb::envelope::Payload;
    let limit = match payload {
        Payload::Frame(_) => FRAME_LIMIT,
        Payload::LogPage(_) => LOG_PAGE_LIMIT,
        _ => CONTROL_LIMIT,
    };
    if length > limit {
        return Err(invalid("Studio payload exceeds limit"));
    }
    Ok(())
}
pub struct Writer<W> {
    output: W,
    sequence: u64,
}
impl<W: Write> Writer<W> {
    pub fn new(output: W) -> Self {
        Self { output, sequence: 0 }
    }
    pub fn send(&mut self, request: u64, payload: pb::envelope::Payload) -> io::Result<()> {
        self.send_recover(request, payload).map(|_| ())
    }
    pub fn send_recover(
        &mut self,
        request: u64,
        payload: pb::envelope::Payload,
    ) -> io::Result<pb::envelope::Payload> {
        let sequence = self.sequence.checked_add(1).ok_or_else(|| invalid("sequence exhausted"))?;
        let mut envelope = pb::Envelope::new();
        envelope.version = 1;
        envelope.sequence = sequence;
        envelope.request = request;
        envelope.payload = Some(payload);
        let length = usize::try_from(envelope.compute_size())
            .map_err(|_| invalid("Studio payload exceeds limit"))?;
        validate_payload(envelope.payload.as_ref().unwrap(), length)?;
        self.sequence = sequence;
        self.output.write_all(&(length as u32).to_le_bytes())?;
        envelope.write_to_writer(&mut self.output).map_err(|e| io::Error::other(e))?;
        self.output.flush()?;
        Ok(envelope.payload.take().unwrap())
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
        let message = Reader::new(input).receive_control()?;
        if message.request != 0 {
            return Err(invalid("invalid Studio bootstrap"));
        }
        let Some(pb::envelope::Payload::Bootstrap(p)) = message.payload else {
            return Err(invalid("invalid Studio bootstrap"));
        };
        let b = Self {
            session: p.session.try_into().map_err(|_| invalid("invalid Studio session"))?,
            token: p.token.try_into().map_err(|_| invalid("invalid Studio token"))?,
            control_port: u16::try_from(p.control_port)
                .map_err(|_| invalid("invalid Studio ports"))?,
            video_port: u16::try_from(p.video_port).map_err(|_| invalid("invalid Studio ports"))?,
            disposable: p.disposable,
            program_sha256: p
                .program_sha256
                .try_into()
                .map_err(|_| invalid("invalid Studio hash"))?,
        };
        if b.control_port == 0 || b.video_port == 0 || b.control_port == b.video_port {
            return Err(invalid("invalid Studio ports"));
        }
        Ok(b)
    }
    pub fn hello(&self, role: u8) -> pb::envelope::Payload {
        let mut hello = pb::Hello::new();
        hello.session = self.session.to_vec();
        hello.token = self.token.to_vec();
        hello.role = role.into();
        pb::envelope::Payload::Hello(hello)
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
    fn frame_dimensions_respect_envelope_reserve() {
        let pixels = (FRAME_LIMIT - FRAME_METADATA_BYTES) / 4;
        assert_eq!(frame_bytes(pixels as u32, 1, pixels as u32).unwrap(), pixels * 4);
        assert!(frame_bytes((pixels + 1) as u32, 1, (pixels + 1) as u32).is_err());
        assert!(frame_bytes(640, 360, 641).is_err());
    }
    #[test]
    fn framing_rejects_replay_and_truncation() {
        let mut bytes = Vec::new();
        Writer::new(&mut bytes).send(42, pb::envelope::Payload::Pause(pb::Empty::new())).unwrap();
        let repeated = [bytes.as_slice(), bytes.as_slice()].concat();
        let mut reader = Reader::new(repeated.as_slice());
        assert_eq!(reader.receive().unwrap().request, 42);
        assert!(reader.receive().is_err());
        assert!(Reader::new(&bytes[..bytes.len() - 1]).receive().is_err());
        assert!(Reader::new(&(u32::MAX.to_le_bytes())[..]).receive().is_err());
    }
}
