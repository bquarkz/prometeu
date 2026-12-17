//! Publication of authoring audio compositions as runtime SBNK/MBNK banks.
use md5::{Digest, Md5};
use prometeu_drivers::bank_format::{decode_audio_bank, encode_ima_wav4};
use serde_json::Value;
use std::{
    collections::{HashMap, HashSet},
    fs,
    path::{Component, Path},
};

pub(crate) struct AudioPacked {
    pub payload: Vec<u8>,
    pub decoded_size: usize,
    pub pcm_bytes: usize,
}

fn error(s: impl std::fmt::Display) -> String {
    format!("Audio bank: {s}")
}
fn integer(v: &Value, k: &str, default: i64, min: i64, max: i64) -> Result<i64, String> {
    let Some(x) = v.get(k) else { return Ok(default) };
    x.as_i64().filter(|n| *n >= min && *n <= max).ok_or_else(|| error(format!("invalid {k}")))
}
fn u(v: &Value, k: &str, d: u32) -> Result<u32, String> {
    Ok(integer(v, k, d as i64, 0, u32::MAX as i64)? as u32)
}
fn i(v: &Value, k: &str, d: i64, min: i64, max: i64) -> Result<i64, String> {
    integer(v, k, d, min, max)
}
fn text<'a>(v: &'a Value, k: &str, d: &'a str) -> Result<&'a str, String> {
    match v.get(k) {
        None => Ok(d),
        Some(x) => x.as_str().ok_or_else(|| error(format!("invalid {k}"))),
    }
}
fn boolean(v: &Value, k: &str, d: bool) -> Result<bool, String> {
    match v.get(k) {
        None => Ok(d),
        Some(x) => x.as_bool().ok_or_else(|| error(format!("invalid {k}"))),
    }
}
fn array<'a>(v: &'a Value, k: &str) -> Result<Vec<&'a Value>, String> {
    match v.get(k) {
        None => Ok(Vec::new()),
        Some(a) => {
            let a = a.as_array().ok_or_else(|| error(format!("invalid {k}")))?;
            if a.iter().any(|x| !x.is_object()) {
                return Err(error(format!("{k} must contain objects")));
            }
            Ok(a.iter().collect())
        }
    }
}
fn push16(b: &mut Vec<u8>, n: u16) {
    b.extend(n.to_le_bytes());
}
fn push32(b: &mut Vec<u8>, n: u32) {
    b.extend(n.to_le_bytes());
}
fn contained(base: &Path, path: &Path) -> Result<std::path::PathBuf, String> {
    if path.as_os_str().is_empty() || path.components().any(|c| !matches!(c, Component::Normal(_)))
    {
        return Err(error("invalid source path"));
    }
    let relative = path.to_str().ok_or_else(|| error("invalid source path"))?;
    crate::inside(base, relative).map_err(|e| error(e.message))
}
fn sample_path(project: &Path, root: &Path, sample: &Value) -> Result<std::path::PathBuf, String> {
    if sample.get("source_id").is_some() {
        if sample.get("file").is_some() {
            return Err(error("expected either source_id or file"));
        }
        let id = text(sample, "source_id", "")?;
        if id.len() != 36
            || id.bytes().enumerate().any(|(i, c)| {
                if [8, 13, 18, 23].contains(&i) {
                    c != b'-'
                } else {
                    !c.is_ascii_digit() && !(b'a'..=b'f').contains(&c)
                }
            })
        {
            return Err(error("invalid WAV source ID"));
        }
        let assets = contained(project, Path::new("assets"))?;
        let catalog = contained(&assets, Path::new(&format!(".library/wav/{id}.json")))?;
        let value: Value = serde_json::from_slice(
            &fs::read(&catalog).map_err(|e| error(format!("{}: {e}", catalog.display())))?,
        )
        .map_err(|e| error(format!("{}: {e}", catalog.display())))?;
        if text(&value, "id", "")? != id {
            return Err(error("WAV source ID differs from filename"));
        }
        let path = text(&value, "path", "")?;
        if !path.starts_with("sources/")
            || !path.to_ascii_lowercase().ends_with(".wav")
            || path.contains('\\')
        {
            return Err(error("invalid WAV source path"));
        }
        let result = contained(project, Path::new(path))?;
        let sources = contained(project, Path::new("sources"))?;
        if !result.starts_with(sources) {
            return Err(error("WAV source outside sources/"));
        }
        Ok(result)
    } else {
        contained(root, Path::new(text(sample, "file", "")?))
    }
}
struct Wave {
    channels: u8,
    rate: u32,
    pcm: Vec<i16>,
}
fn wave(b: &[u8]) -> Result<Wave, String> {
    fn u16at(b: &[u8], n: usize) -> u16 {
        u16::from_le_bytes([b[n], b[n + 1]])
    }
    fn u32at(b: &[u8], n: usize) -> u32 {
        u32::from_le_bytes([b[n], b[n + 1], b[n + 2], b[n + 3]])
    }
    if b.len() < 12
        || &b[..4] != b"RIFF"
        || &b[8..12] != b"WAVE"
        || u32at(b, 4) as u64 + 8 != b.len() as u64
    {
        return Err(error("invalid RIFF/WAVE size"));
    }
    let (mut fmt, mut data) = (None, None);
    let mut pos = 12;
    while pos < b.len() {
        if b.len() - pos < 8 {
            return Err(error("WAV chunk header"));
        }
        let len = u32at(b, pos + 4) as usize;
        let start = pos + 8;
        let end = start
            .checked_add(len)
            .filter(|x| *x <= b.len())
            .ok_or_else(|| error("WAV chunk size"))?;
        if &b[pos..pos + 4] == b"fmt " {
            if len < 16 || fmt.is_some() {
                return Err(error("WAV fmt"));
            }
            fmt = Some((
                u16at(b, start),
                u16at(b, start + 2),
                u32at(b, start + 4),
                u16at(b, start + 12),
                u16at(b, start + 14),
            ));
        }
        if &b[pos..pos + 4] == b"data" && data.replace(&b[start..end]).is_some() {
            return Err(error("multiple WAV data chunks"));
        }
        pos = end
            .checked_add(len % 2)
            .filter(|x| *x <= b.len())
            .ok_or_else(|| error("WAV missing chunk padding"))?;
    }
    let (format, channels, rate, align, bits) = fmt.ok_or_else(|| error("missing WAV format"))?;
    let data = data.ok_or_else(|| error("missing WAV data"))?;
    if !(1..=2).contains(&channels)
        || rate == 0
        || rate > i32::MAX as u32
        || !((format == 1 && [8, 16, 24, 32].contains(&bits)) || (format == 3 && bits == 32))
        || align != channels * (bits / 8)
        || data.len() % align as usize != 0
    {
        return Err(error("unsupported WAV layout"));
    }
    let width = (bits / 8) as usize;
    let mut pcm = Vec::with_capacity(data.len() / width);
    for x in data.chunks_exact(width) {
        let v = if format == 3 {
            let f = f32::from_le_bytes(x.try_into().unwrap());
            if !f.is_finite() {
                return Err(error("nonfinite WAV float"));
            }
            ((f.clamp(-1., 1.) * 32768. + 0.5).floor() as i32).clamp(-32768, 32767)
        } else {
            match bits {
                8 => (x[0] as i32 - 128) << 8,
                16 => i16::from_le_bytes(x.try_into().unwrap()) as i32,
                24 => (i32::from_le_bytes([0, x[0], x[1], x[2]])) >> 16,
                32 => i32::from_le_bytes(x.try_into().unwrap()) >> 16,
                _ => unreachable!(),
            }
        };
        pcm.push(v as i16);
    }
    Ok(Wave { channels: channels as u8, rate, pcm })
}
struct Encoded<'a> {
    sample: &'a Value,
    wave: Wave,
    codec: u8,
    payload: Vec<u8>,
    offset: u32,
}
fn micros(v: &Value, k: &str) -> Result<u32, String> {
    let x = match v.get(k) {
        None => 0.,
        Some(x) => x.as_f64().ok_or_else(|| error(format!("invalid {k}")))?,
    };
    if !x.is_finite() || x < 0. || x * 1000. > u32::MAX as f64 {
        return Err(error(format!("invalid {k}")));
    }
    Ok((x * 1000.).round() as u32)
}

pub(crate) fn pack(
    project: &Path,
    root: &Path,
    manifest: &Path,
    music: bool,
) -> Result<AudioPacked, String> {
    let manifest =
        if manifest.is_absolute() { manifest.to_path_buf() } else { root.join(manifest) };
    let doc: Value = serde_json::from_slice(
        &fs::read(&manifest).map_err(|e| error(format!("{}: {e}", manifest.display())))?,
    )
    .map_err(|e| error(format!("{}: {e}", manifest.display())))?;
    if !doc.is_object() {
        return Err(error("manifest must be an object"));
    }
    let name = text(&doc, "name", "")?.as_bytes();
    let raw = array(&doc, "samples")?;
    if raw.len() > 65536 || (!music && doc.get("samples").is_none()) {
        return Err(error("invalid sample count"));
    }
    let mut ids = HashSet::new();
    let mut names = HashSet::new();
    let mut occurrences = HashMap::<String, usize>::new();
    let mut samples = Vec::new();
    for s in raw {
        if !music {
            let id = match s.get("sample_id") {
                Some(value) => {
                    let id = value.as_str().ok_or_else(|| error("invalid sample_id"))?;
                    if id.trim().is_empty() {
                        return Err(error("invalid sample_id"));
                    }
                    id.to_owned()
                }
                None => {
                    let origin_field =
                        if s.get("source_id").is_some() { "source_id" } else { "file" };
                    let origin = text(s, origin_field, "")?;
                    let count = occurrences.entry(origin.to_owned()).or_default();
                    *count += 1;
                    let mut digest = Md5::digest(format!("{origin}#{count}").as_bytes());
                    // Java UUID.nameUUIDFromBytes uses UUID version 3 and RFC 4122 variant.
                    digest[6] = (digest[6] & 0x0f) | 0x30;
                    digest[8] = (digest[8] & 0x3f) | 0x80;
                    let mut id = String::from("s_");
                    for byte in digest {
                        use std::fmt::Write;
                        write!(id, "{byte:02x}").unwrap();
                    }
                    id
                }
            };
            if !ids.insert(id.clone()) {
                return Err(error("duplicate sample_id"));
            }
            let public_name = match s.get("public_name") {
                Some(value) => value.as_str().ok_or_else(|| error("invalid sound public_name"))?,
                None => &id,
            };
            if public_name.is_empty()
                || public_name.split('-').any(|p| {
                    p.is_empty() || !p.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
                })
                || !names.insert(public_name.to_owned())
            {
                return Err(error("invalid or duplicate sound public_name"));
            }
            if !boolean(s, "included", true)? {
                continue;
            }
        }
        samples.push(s);
    }
    let instruments = array(&doc, "instruments")?;
    let events = array(&doc, "events")?;
    if !music && (samples.is_empty() || !instruments.is_empty() || !events.is_empty()) {
        return Err(error("invalid sample/instrument/event counts"));
    }
    let tempo = u(&doc, "tempo_us_per_quarter", 500000)?;
    let duration = u(&doc, "duration_ticks", 0)?;
    let loop_tick = u(&doc, "loop_start_tick", u32::MAX)?;
    let tracks = i(&doc, "track_count", if music { 1 } else { 0 }, 0, 256)? as u32;
    i(&doc, "ppq", 960, 960, 960)?;
    if tempo == 0
        || (music
            && (duration == 0 || tracks == 0 || (loop_tick != u32::MAX && loop_tick >= duration)))
        || (!music && (duration != 0 || tracks != 0 || loop_tick != u32::MAX))
    {
        return Err(error("invalid music duration/tracks/loop"));
    }
    let metadata = 48usize
        .checked_add(name.len())
        .and_then(|n| n.checked_add(samples.len().checked_mul(40)?))
        .and_then(|n| n.checked_add(instruments.len().checked_mul(64)?))
        .and_then(|n| n.checked_add(events.len().checked_mul(32)?))
        .ok_or_else(|| error("audio table overflow"))?;
    let mut offset = metadata;
    let mut pcm_bytes = 0usize;
    let mut encoded = Vec::new();
    for s in &samples {
        let source = sample_path(project, root, s)?;
        let w = wave(&fs::read(&source).map_err(|e| error(format!("{}: {e}", source.display())))?)
            .map_err(|e| format!("{}: {e}", source.display()))?;
        let codec = match text(s, "codec", "PCM16_LE")? {
            "PCM16_LE" => 0,
            "IMA_ADPCM_WAV4" => 1,
            other => return Err(error(format!("unsupported sample codec {other}"))),
        };
        let frames = w.pcm.len() / w.channels as usize;
        let start = u(s, "loop_start", 0)? as usize;
        let end = u(s, "loop_end", 0)? as usize;
        if s.get("loop_start").is_some() != s.get("loop_end").is_some()
            || (s.get("loop_start").is_some() && (start >= end || end > frames))
        {
            return Err(error("invalid decoded loop"));
        }
        let payload = if codec == 0 {
            w.pcm.iter().flat_map(|x| x.to_le_bytes()).collect()
        } else {
            encode_ima_wav4(&w.pcm, w.channels, 256 * w.channels as usize).map_err(error)?
        };
        let current = u32::try_from(offset).map_err(|_| error("audio size overflow"))?;
        offset = offset
            .checked_add(payload.len())
            .filter(|n| *n <= u32::MAX as usize)
            .ok_or_else(|| error("audio size overflow"))?;
        pcm_bytes = pcm_bytes
            .checked_add(w.pcm.len().checked_mul(2).ok_or_else(|| error("audio size overflow"))?)
            .ok_or_else(|| error("audio size overflow"))?;
        encoded.push(Encoded { sample: s, wave: w, codec, payload, offset: current });
    }
    let mut out = Vec::with_capacity(offset);
    out.extend(if music { b"MBNK" } else { b"SBNK" });
    push16(&mut out, 1);
    push16(&mut out, 0);
    for n in [
        samples.len() as u32,
        instruments.len().try_into().map_err(error)?,
        events.len().try_into().map_err(error)?,
        960,
        tempo,
        duration,
        loop_tick,
        tracks,
        name.len().try_into().map_err(error)?,
        0,
    ] {
        push32(&mut out, n)
    }
    out.extend(name);
    for e in &encoded {
        let x = e.sample;
        let c = e.wave.channels;
        out.push(e.codec);
        out.push(c);
        push16(&mut out, if x.get("loop_start").is_some() { 1 } else { 0 });
        for n in [
            e.wave.rate,
            (e.wave.pcm.len() / c as usize).try_into().map_err(error)?,
            u(x, "loop_start", 0)?,
            u(x, "loop_end", 0)?,
            e.offset,
            e.payload.len().try_into().map_err(error)?,
        ] {
            push32(&mut out, n)
        }
        push16(&mut out, if e.codec == 1 { 256 * c as u16 } else { 0 });
        push16(&mut out, if e.codec == 1 { 505 } else { 0 });
        out.push(i(x, "default_volume", 255, 0, 255)? as u8);
        out.push(i(x, "default_pan", 128, 0, 255)? as u8);
        push16(&mut out, 0);
        let pitch = match x.get("default_pitch") {
            None => 1.,
            Some(x) => x.as_f64().ok_or_else(|| error("invalid default_pitch"))?,
        };
        if !pitch.is_finite() || !(1.0 / 65536.0..=u32::MAX as f64 / 65536.0).contains(&pitch) {
            return Err(error("invalid default_pitch"));
        }
        push32(&mut out, (pitch * 65536.).round() as u32);
    }
    for x in instruments {
        let at = out.len();
        push16(&mut out, i(x, "id", 0, 0, 65535)? as u16);
        push16(&mut out, i(x, "sample", 0, 0, 65535)? as u16);
        for (k, d, max) in [("low", 0, 127), ("high", 127, 127), ("root", 60, 127)] {
            out.push(i(x, k, d, 0, max)? as u8);
        }
        out.push(boolean(x, "looping", false)? as u8);
        push16(&mut out, i(x, "tuning_cents", 0, -32768, 32767)? as i16 as u16);
        out.push(i(x, "pan", 128, 0, 255)? as u8);
        out.push(i(x, "gain", 255, 0, 255)? as u8);
        push32(&mut out, micros(x, "attack_ms")?);
        push32(&mut out, micros(x, "decay_ms")?);
        push16(&mut out, i(x, "sustain", 65535, 0, 65535)? as u16);
        push16(&mut out, 0);
        push32(&mut out, micros(x, "release_ms")?);
        push32(&mut out, i(x, "vibrato_millihz", 0, 0, 100000)? as u32);
        push16(&mut out, i(x, "vibrato_cents", 0, 0, 2400)? as u16);
        push16(&mut out, i(x, "tremolo_depth", 0, 0, 65535)? as u16);
        push32(&mut out, i(x, "tremolo_millihz", 0, 0, 100000)? as u32);
        push16(&mut out, i(x, "send", 0, 0, 65535)? as u16);
        out.push(i(x, "curve", 1, 0, 1)? as u8);
        out.resize(at + 64, 0);
    }
    for x in events {
        push32(&mut out, u(x, "tick", 0)?);
        out.push(i(x, "kind", 0, 1, 10)? as u8);
        out.push(i(x, "track", 0, 0, tracks as i64 - 1)? as u8);
        push16(&mut out, i(x, "flags", 0, 0, 1)? as u16);
        push32(&mut out, u(x, "a", 0)?);
        push32(&mut out, u(x, "b", 0)?);
        push32(&mut out, i(x, "c", 0, i32::MIN as i64, i32::MAX as i64)? as i32 as u32);
        push32(&mut out, i(x, "d", 0, i32::MIN as i64, i32::MAX as i64)? as i32 as u32);
        push32(&mut out, u(x, "duration_frames", 0)?);
        push32(&mut out, i(x, "curve", 0, 0, 1)? as u32);
    }
    for e in encoded {
        out.extend(e.payload);
    }
    let decoded_size =
        metadata.checked_add(pcm_bytes).ok_or_else(|| error("decoded size overflow"))?;
    let parsed = decode_audio_bank(&out, music).map_err(error)?;
    if parsed.decoded_size() != decoded_size {
        return Err(error("decoded size mismatch"));
    }
    Ok(AudioPacked { payload: out, decoded_size, pcm_bytes })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn fixtures() -> std::path::PathBuf {
        Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/audio")
    }
    #[test]
    fn matches_java_audio_banks() {
        let root = fixtures();
        for (name, music) in [
            ("pcm-only", false),
            ("ima-only", false),
            ("mixed-sound", false),
            ("mixed-music", true),
        ] {
            let bank = pack(&root, &root, Path::new(&format!("{name}.json")), music).unwrap();
            assert_eq!(
                bank.payload,
                fs::read(root.join(format!("{name}.{}", if music { "mbnk" } else { "sbnk" })))
                    .unwrap(),
                "{name}"
            );
            assert_eq!(bank.pcm_bytes, if name.starts_with("mixed") { 6000 } else { 2000 });
            assert!(bank.decoded_size > bank.pcm_bytes);
        }
    }
    #[test]
    fn rejects_invalid_loop_and_music_references() {
        let root = fixtures();
        let original = fs::read_to_string(root.join("mixed-music.json")).unwrap();
        let manifest = std::env::temp_dir()
            .join(format!("prometeu-audio-negative-{}.json", std::process::id()));
        for invalid in [
            original.replace("\"loop_end\": 1000", "\"loop_end\": 1001"),
            original.replace("\"sample\": 1", "\"sample\": 2"),
            original.replace("PCM16_LE", "unsupported"),
            original.replace("\"ppq\": 960", "\"ppq\": 24"),
        ] {
            fs::write(&manifest, invalid).unwrap();
            assert!(pack(&root, &root, &manifest, true).is_err());
        }
        fs::remove_file(manifest).unwrap();
    }
    #[test]
    fn rejects_collision_with_java_legacy_uuid_and_implicit_public_name() {
        let root = fixtures();
        let manifest = std::env::temp_dir()
            .join(format!("prometeu-audio-identity-{}.json", std::process::id()));
        let legacy = "s_f4f4e70ccdb736c9976e18556041dc32";
        for second in [
            serde_json::json!({"sample_id": legacy, "file":"mono.wav"}),
            serde_json::json!({"sample_id":"other", "public_name":legacy, "file":"mono.wav"}),
        ] {
            fs::write(
                &manifest,
                serde_json::to_vec(&serde_json::json!({"samples":[{"file":"mono.wav"}, second]}))
                    .unwrap(),
            )
            .unwrap();
            assert!(pack(&root, &root, &manifest, false).is_err());
        }
        fs::remove_file(manifest).unwrap();
    }
    #[test]
    fn rejects_bad_sources_and_wav() {
        assert!(
            sample_path(Path::new("."), &fixtures(), &serde_json::json!({"file":"../mono.wav"}))
                .is_err()
        );
        assert!(wave(b"not a wav").is_err());
        assert!(
            sample_path(Path::new("."), &fixtures(), &serde_json::json!({"file":"missing.wav"}))
                .is_err()
        );
    }
}
