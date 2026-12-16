//! Real AssetManager READY and distinct-bank residency during same-slot replacement.
use prometeu_drivers::{AssetManager, GlyphBankPoolAccess, GlyphBankPoolInstaller, MemoryBanks};
use prometeu_hal::glyph_bank::GlyphBank;
use prometeu_hal::{
    Game2DFramePacket, GameSpritePacket,
    asset::{AssetCodec, AssetEntry, BankType, LoadStatus},
    cartridge::AssetsPayloadSource,
};
use std::{
    sync::{Arc, Weak},
    time::{Duration, Instant},
};
fn rss() -> u64 {
    if let Ok(s) = std::fs::read_to_string("/proc/self/status") {
        return s
            .lines()
            .find(|l| l.starts_with("VmRSS:"))
            .unwrap()
            .split_whitespace()
            .nth(1)
            .unwrap()
            .parse::<u64>()
            .unwrap()
            * 1024;
    }
    let p = std::process::Command::new("/bin/ps")
        .args(["-o", "rss=", "-p", &std::process::id().to_string()])
        .output()
        .unwrap();
    assert!(p.status.success(), "RSS unavailable: {}", String::from_utf8_lossy(&p.stderr));
    String::from_utf8(p.stdout).unwrap().trim().parse::<u64>().unwrap() * 1024
}
fn sample(
    label: &str,
    registry: &[(Weak<GlyphBank>, usize)],
    observations: &mut Vec<serde_json::Value>,
) {
    let live: Vec<_> = registry.iter().filter(|(w, _)| w.strong_count() > 0).collect();
    observations.push(serde_json::json!({"stage":label,"distinct_banks":live.len(),
        "bank_heap_capacity_bytes":live.iter().map(|(_,b)|*b).sum::<usize>(),"rss_bytes":rss()}));
}
fn main() {
    let banks = Arc::new(MemoryBanks::new());
    let n = 256 * 256;
    let palettes = 16;
    let bytes = n / 2 + palettes * 64;
    let mut payload = vec![];
    let mut entries = vec![];
    for id in 0..20 {
        let offset = payload.len();
        payload.extend(std::iter::repeat_n(0x11u8, n / 2));
        for p in 0..palettes {
            for c in 0..16 {
                payload.extend_from_slice(&[id as u8, p as u8, c, 255]);
            }
        }
        entries.push(AssetEntry{asset_id:id,asset_name:format!("bank-{id}"),bank_type:BankType::GLYPH,
            offset:offset as u64,size:bytes as u64,decoded_size:(n+palettes*64) as u64,codec:AssetCodec::None,
            metadata:serde_json::json!({"tile_size":16,"width":256,"height":256,"palette_count":palettes,"palette_authored":palettes})});
    }
    let manager = AssetManager::new(
        entries,
        AssetsPayloadSource::from_bytes(payload),
        banks.clone(),
        banks.clone(),
        banks.clone(),
    );
    let backend = prometeu_drivers::LocalFramebufferRenderBackend::new_with_memory_banks(
        640,
        360,
        banks.clone(),
        manager.glyph_asset_slot_index(),
    );
    if std::env::var_os("BLIT_SCALAR").is_none() {
        backend.set_blend_row(prometeu_host_raster::blend_row);
    }
    let mut registry = vec![];
    let mut packets = vec![];
    let mut observations = vec![];
    let mut ready = vec![];
    sample("before", &registry, &mut observations);
    for id in 0..20 {
        let start = Instant::now();
        let h = manager.load(id, 0).unwrap();
        let mut polls = 0;
        while manager.status(h) != LoadStatus::READY {
            assert!(start.elapsed() < Duration::from_secs(5));
            // Fixed 100 us polling; actual sleep may be longer. Sampled READY is an upper bound.
            std::thread::sleep(Duration::from_micros(100));
            polls += 1;
        }
        ready.push(serde_json::json!({"id":id,"ready_upper_ns":start.elapsed().as_nanos() as u64,"polls":polls}));
        manager.commit(h);
        manager.apply_commits();
        let b = banks.glyph_bank_slot(0).unwrap();
        if !registry.iter().any(|(w, _)| Weak::ptr_eq(w, &Arc::downgrade(&b))) {
            registry.push((
                Arc::downgrade(&b),
                std::mem::size_of::<GlyphBank>()
                    + b.glyphs.iter().map(|g| g.pixels.len()).sum::<usize>()
                    + b.glyphs.capacity()
                        * std::mem::size_of::<prometeu_hal::glyph_bank::GlyphPixels>()
                    + b.palettes.capacity() * 64,
            ));
        }
        let mut p = Game2DFramePacket::default();
        p.composer.sprites.push(GameSpritePacket {
            glyph_id: 0,
            palette_id: 0,
            x: 0,
            y: 0,
            layer: 0,
            bank_id: 0,
            flip_x: false,
            flip_y: false,
            priority: 0,
        });
        banks.graphics_publication().unwrap().capture(&mut p);
        let rendered = backend
            .render_submission(&prometeu_hal::RenderSubmission::game2d(
                prometeu_hal::FrameId::new(id as u64),
                p.clone(),
            ))
            .unwrap();
        std::hint::black_box(rendered);
        packets.push(p);
        sample(&format!("installed-{id}-old-frames-retained"), &registry, &mut observations);
    }
    packets.clear();
    sample("frames-released-cache-retained", &registry, &mut observations);
    manager.shutdown();
    sample("shutdown-cache-and-slots-cleared", &registry, &mut observations);
    println!(
        "{}",
        serde_json::json!({"ready":ready,"observations":observations,
        "method":"20 compact in-memory assets, 256x256,16 palettes, slot0; actual AssetManager READY+commit; identities deduplicated by Arc; heap capacity includes GlyphBank, indices, palettes but excludes Arc allocator header; RSS sampled via OS, KiB resolution; sampled peak is lower bound, READY upper bound at 100us requested polls; excludes filesystem IO and device storage latency"})
    );
}
