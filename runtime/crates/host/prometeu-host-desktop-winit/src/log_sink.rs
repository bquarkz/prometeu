use prometeu_hal::log::{LogEvent, LogLevel, LogSource};
use std::io::{self, Write};

const TIMESTAMP_WIDTH: usize = 22;
const FRAME_WIDTH: usize = 20;
const LEVEL_WIDTH: usize = 5;
const SOURCE_WIDTH: usize = 40;
const NAME_WIDTH: usize = 32;
const MESSAGE_COLUMN: usize =
    TIMESTAMP_WIDTH + FRAME_WIDTH + LEVEL_WIDTH + SOURCE_WIDTH + NAME_WIDTH + 10;

pub struct HostConsoleSink {
    last_seq: Option<u64>,
}

impl Default for HostConsoleSink {
    fn default() -> Self {
        Self::new()
    }
}

impl HostConsoleSink {
    pub fn new() -> Self {
        Self { last_seq: None }
    }

    pub fn process_events(&mut self, events: Vec<LogEvent>) {
        if events.is_empty() {
            return;
        }
        let mut output = io::stdout().lock();
        for event in events {
            write_event(&mut output, &event).expect("write host console log");
            self.last_seq = Some(event.seq);
        }
    }

    pub fn last_seq(&self) -> Option<u64> {
        self.last_seq
    }
}

fn write_event(out: &mut impl Write, event: &LogEvent) -> io::Result<()> {
    let level = match event.level {
        LogLevel::Trace => "TRACE",
        LogLevel::Debug => "DEBUG",
        LogLevel::Info => "INFO",
        LogLevel::Warn => "WARN",
        LogLevel::Error => "ERROR",
    };
    let app;
    let source = match event.source {
        LogSource::Pos => "POS",
        LogSource::Hub => "HUB",
        LogSource::Vm => "VM",
        LogSource::Fs => "FS",
        LogSource::App { app_id } => {
            app = format!("APP:{app_id}");
            &app
        }
    };
    let name = event.body.name();
    let short_name;
    let display_name = if name.len() > NAME_WIDTH {
        // Validated event names are ASCII. Preserve the full identity in the detail.
        short_name = format!("{}...", &name[..NAME_WIDTH - 3]);
        short_name.as_str()
    } else {
        name
    };
    let timestamp = format!("{}ms", event.ts_ms);
    write!(
        out,
        "{timestamp:>TIMESTAMP_WIDTH$}  {:>FRAME_WIDTH$}  {level:LEVEL_WIDTH$}  {source:SOURCE_WIDTH$}  {display_name:NAME_WIDTH$}  ",
        event.frame,
    )?;
    let tag = event.body.tag();
    if tag != 0 {
        write!(out, "[tag={tag}] ")?;
    }
    let mut lines = event.body.message().split('\n');
    writeln!(out, "{}", lines.next().unwrap_or_default())?;
    for line in lines {
        writeln!(out, "{:MESSAGE_COLUMN$}{line}", "")?;
    }
    if display_name != name {
        writeln!(out, "{:MESSAGE_COLUMN$}event = {name}", "")?;
    }

    let wire = event.wire();
    let template = wire["template"].as_str().expect("validated log template");
    let properties = wire["properties"].as_object().expect("validated log properties");
    for (key, value) in properties {
        if !template_mentions(template, key) {
            let kind = value["type"].as_str().expect("validated log type");
            writeln!(out, "{:MESSAGE_COLUMN$}{key} ({kind}) = {}", "", value["value"])?;
        }
    }
    Ok(())
}

fn template_mentions(mut template: &str, key: &str) -> bool {
    while let Some(index) = template.find(['{', '}']) {
        let marker = &template[index..];
        if marker.starts_with("{{") || marker.starts_with("}}") {
            template = &marker[2..];
        } else {
            let (field, rest) = marker[1..].split_once('}').expect("validated log placeholder");
            if field == key {
                return true;
            }
            template = rest;
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use prometeu_hal::log::{LogBody, LogValue};

    #[test]
    fn aligns_columns_and_preserves_multiline_messages_and_unrendered_fields() {
        let app = LogEvent {
            seq: 1,
            ts_ms: 12,
            frame: 3,
            level: LogLevel::Warn,
            source: LogSource::App {
                app_id: "00000000-0000-4000-8000-0000ffffffff"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            },
            body: LogBody::native(
                "game.room.failed",
                "room",
                "Room {room}\n{{attempt}}\n",
                [
                    ("room", LogValue::String("café".into())),
                    ("attempt", LogValue::Uint64(u64::MAX)),
                ],
                9,
            )
            .unwrap(),
        };
        let host = LogEvent {
            seq: 2,
            ts_ms: u64::MAX,
            frame: u64::MAX,
            level: LogLevel::Info,
            source: LogSource::Pos,
            body: LogBody::native(
                "pos.cartridge.with_a_name_longer_than_its_column",
                "pos",
                "Finished",
                [],
                0,
            )
            .unwrap(),
        };
        let mut bytes = Vec::new();
        write_event(&mut bytes, &app).unwrap();
        write_event(&mut bytes, &host).unwrap();
        let text = std::str::from_utf8(&bytes).unwrap();
        let lines: Vec<_> = text.lines().collect();
        assert_eq!(
            &lines[0][..MESSAGE_COLUMN],
            concat!(
                "                  12ms",
                "  ",
                "                   3",
                "  ",
                "WARN ",
                "  ",
                "APP:00000000-0000-4000-8000-0000ffffffff",
                "  ",
                "game.room.failed                ",
                "  "
            )
        );
        assert_eq!(&lines[0][MESSAGE_COLUMN..], "[tag=9] Room café");
        assert_eq!(&lines[1][MESSAGE_COLUMN..], "{attempt}");
        assert_eq!(lines[2], " ".repeat(MESSAGE_COLUMN));
        assert_eq!(&lines[3][MESSAGE_COLUMN..], "attempt (uint64) = \"18446744073709551615\"");
        assert_eq!(
            &lines[4][..MESSAGE_COLUMN],
            concat!(
                "18446744073709551615ms",
                "  ",
                "18446744073709551615",
                "  ",
                "INFO ",
                "  ",
                "POS                                     ",
                "  ",
                "pos.cartridge.with_a_name_lon...",
                "  "
            )
        );
        assert_eq!(&lines[4][MESSAGE_COLUMN..], "Finished");
        assert_eq!(
            &lines[5][MESSAGE_COLUMN..],
            "event = pos.cartridge.with_a_name_longer_than_its_column"
        );
    }
}
