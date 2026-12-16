//! Compare equivalent legacy sheet and canonical V1 banks in the real asset loading path.
use prometeu_drivers::{AssetManager, GlyphBankPoolAccess, MemoryBanks};
use prometeu_hal::{
    asset::{AssetCodec, AssetEntry, BankType, LoadStatus},
    cartridge::AssetsPayloadSource,
};
use std::{
    alloc::{GlobalAlloc, Layout, System},
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    time::Instant,
};
struct Meter;
static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);
unsafe impl GlobalAlloc for Meter {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let p = unsafe { System.alloc(layout) };
        if !p.is_null() {
            let n = LIVE.fetch_add(layout.size(), Ordering::SeqCst) + layout.size();
            PEAK.fetch_max(n, Ordering::SeqCst);
        }
        p
    }
    unsafe fn dealloc(&self, p: *mut u8, layout: Layout) {
        LIVE.fetch_sub(layout.size(), Ordering::SeqCst);
        unsafe { System.dealloc(p, layout) };
    }
}
#[global_allocator]
static ALLOC: Meter = Meter;
fn main() {
    let args: Vec<_> = std::env::args().collect();
    let sparse = args.get(1).is_some_and(|x| x == "sparse");
    let v1 = args.get(2).is_some_and(|x| x == "v1");
    let (width, height) = if sparse { (256usize, 256usize) } else { (32, 8) };
    let mut payload = Vec::new();
    let metadata = if v1 {
        for id in 0..4u16 {
            payload.extend(id.to_le_bytes());
            payload.extend(8u16.to_le_bytes());
            payload.extend(8u16.to_le_bytes());
            payload.extend(0u16.to_le_bytes());
            payload.extend((u32::from(id) * 64).to_le_bytes());
        }
        payload.extend([1u8; 256]);
        payload.extend([255u8; 96]);
        serde_json::json!({"version":1,"specialization":"sprite","tile_size":0,"glyph_count":4,"pixel_count":256,"palette_count":1,"palette_authored":1})
    } else {
        let mut pixels = vec![0u8; width * height];
        for y in 0..8 {
            pixels[y * width..y * width + 32].fill(1);
        }
        for pair in pixels.as_chunks::<2>().0.iter() {
            payload.push((pair[0] << 4) | pair[1]);
        }
        payload.extend([255u8; 64]);
        serde_json::json!({"tile_size":8,"width":width,"height":height,"palette_count":1,"palette_authored":1})
    };
    let bytes = payload.len();
    let entry = AssetEntry {
        asset_id: 1,
        asset_name: "measure".into(),
        bank_type: BankType::GLYPH,
        offset: 0,
        size: bytes as u64,
        decoded_size: if v1 { bytes as u64 } else { (width * height + 64) as u64 },
        codec: AssetCodec::None,
        metadata,
    };
    let banks = Arc::new(MemoryBanks::new());
    let manager = AssetManager::new(
        vec![entry],
        AssetsPayloadSource::from_bytes(payload),
        banks.clone(),
        banks.clone(),
        banks.clone(),
    );
    let baseline = LIVE.load(Ordering::SeqCst);
    PEAK.store(baseline, Ordering::SeqCst);
    let started = Instant::now();
    let handle = manager.load(1, 0).unwrap();
    loop {
        let status = manager.status(handle);
        if status == LoadStatus::READY {
            break;
        }
        assert!(
            matches!(
                status,
                LoadStatus::PENDING | LoadStatus::LOADING | LoadStatus::QUEUED | LoadStatus::ACTIVE
            ),
            "unexpected status: {status:?}"
        );
        assert!(started.elapsed().as_secs() < 10);
        std::thread::yield_now();
    }
    let ready_ns = started.elapsed().as_nanos();
    let peak = PEAK.load(Ordering::SeqCst).saturating_sub(baseline);
    manager.commit(handle);
    manager.apply_commits();
    let bank = banks.glyph_bank_slot(0).unwrap();
    let resident = std::mem::size_of_val(bank.as_ref())
        + bank.glyphs.iter().map(|g| g.pixels.len()).sum::<usize>()
        + bank.glyphs.capacity() * std::mem::size_of::<prometeu_hal::glyph_bank::GlyphPixels>()
        + bank.palettes.capacity() * std::mem::size_of_val(&bank.palettes[0]);
    println!(
        "{}",
        serde_json::json!({"layout": if v1 {"v1"} else {"legacy"}, "content": if sparse {"sparse"} else {"dense"}, "payload_bytes":bytes,"resident_bank_capacity_bytes":resident,"load_live_peak_delta_bytes":peak,"ready_ns":ready_ns,"note":"in-memory payload; allocator peak includes concurrent manager allocations; READY includes scheduling; excludes Arc headers and filesystem"})
    );
}
