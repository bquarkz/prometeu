#[cfg(feature = "raster-diagnostics")]
pub mod diagnostics {
    use std::cell::RefCell;
    #[derive(Clone, Copy, Debug, Default)]
    pub struct Counts {
        pub neon_groups: u64,
        pub alpha_fallback_groups: u64,
        pub tail_pixels: u64,
        pub scalar_backend_pixels: u64,
    }
    thread_local! { static COUNTS: RefCell<Counts> = RefCell::new(Counts::default()); }
    pub(crate) fn update(f: impl FnOnce(&mut Counts)) {
        COUNTS.with(|c| f(&mut c.borrow_mut()));
    }
    pub fn reset() {
        COUNTS.with(|c| *c.borrow_mut() = Counts::default());
    }
    pub fn snapshot() -> Counts {
        COUNTS.with(|c| *c.borrow())
    }
}

/// Blend RGBA rows using host acceleration when available.
pub fn blend_row(dst: &mut [u32], src: &[u32]) {
    assert_eq!(dst.len(), src.len());
    #[cfg(all(target_arch = "aarch64", target_feature = "neon"))]
    // NEON is enabled for this target and the slices have equal length.
    unsafe {
        blend_cached_row_neon(dst, src)
    }
    #[cfg(not(all(target_arch = "aarch64", target_feature = "neon")))]
    {
        #[cfg(feature = "raster-diagnostics")]
        diagnostics::update(|c| c.scalar_backend_pixels += src.len() as u64);
        prometeu_drivers::blend_cached_row_scalar(dst, src);
    }
}

#[cfg(all(target_arch = "aarch64", target_feature = "neon"))]
#[target_feature(enable = "neon")]
unsafe fn blend_cached_row_neon(dst: &mut [u32], src: &[u32]) {
    use std::arch::aarch64::*;
    let mask = vdupq_n_u32(255);
    let mut i = 0;
    while i + 4 <= src.len() {
        // The loop bounds guarantee both slices have four pixels remaining.
        let s = unsafe { vld1q_u32(src.as_ptr().add(i)) };
        let d = unsafe { vld1q_u32(dst.as_ptr().add(i)) };
        let da = vandq_u32(d, mask);
        if vminvq_u32(da) == 255 {
            #[cfg(feature = "raster-diagnostics")]
            diagnostics::update(|c| c.neon_groups += 1);
            let sa = vandq_u32(s, mask);
            let inv = vsubq_u32(mask, sa);
            macro_rules! ch {
                ($bits:literal) => {{
                    let x = vandq_u32(vshrq_n_u32::<$bits>(s), mask);
                    let y = vandq_u32(vshrq_n_u32::<$bits>(d), mask);
                    let n = vaddq_u32(vmulq_u32(x, sa), vmulq_u32(y, inv));
                    // Exact rounded division by 255 for n in 0..=65025.
                    let t = vaddq_u32(n, vdupq_n_u32(128));
                    vshrq_n_u32::<8>(vaddq_u32(t, vshrq_n_u32::<8>(t)))
                }};
            }
            let r = vshlq_n_u32::<24>(ch!(24));
            let g = vshlq_n_u32::<16>(ch!(16));
            let b = vshlq_n_u32::<8>(ch!(8));
            // The same bounds check covers this four-pixel store.
            unsafe {
                vst1q_u32(dst.as_mut_ptr().add(i), vorrq_u32(vorrq_u32(r, g), vorrq_u32(b, mask)))
            };
        } else {
            #[cfg(feature = "raster-diagnostics")]
            diagnostics::update(|c| c.alpha_fallback_groups += 1);
            prometeu_drivers::blend_cached_row_scalar(&mut dst[i..i + 4], &src[i..i + 4]);
        }
        i += 4;
    }
    if i < src.len() {
        #[cfg(feature = "raster-diagnostics")]
        diagnostics::update(|c| c.tail_pixels += (src.len() - i) as u64);
        prometeu_drivers::blend_cached_row_scalar(&mut dst[i..], &src[i..]);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(feature = "raster-diagnostics")]
    #[test]
    fn diagnostics_distinguish_vector_fallback_and_tail() {
        diagnostics::reset();
        let src = [0x33669980; 9];
        let mut dst = [0x123456ff; 9];
        dst[4] = 0x12345640;
        let mut expected = dst;
        prometeu_drivers::blend_cached_row_scalar(&mut expected, &src);
        blend_row(&mut dst, &src);
        assert_eq!(dst, expected);
        let c = diagnostics::snapshot();
        #[cfg(all(target_arch = "aarch64", target_feature = "neon"))]
        assert_eq!((c.neon_groups, c.alpha_fallback_groups, c.tail_pixels), (1, 1, 1));
        #[cfg(not(all(target_arch = "aarch64", target_feature = "neon")))]
        assert_eq!(c.scalar_backend_pixels, 9);
    }

    #[test]
    fn host_matches_scalar_for_partial_rows_and_alpha() {
        let mut state = 0x9d7033acd9a53ab1u64;
        let mut random = || {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            (state >> 16) as u32
        };
        for len in 0..=128 {
            for mode in 0..4 {
                for _ in 0..100 {
                    let src: Vec<_> = (0..len).map(|_| random()).collect();
                    let mut actual: Vec<_> = (0..len)
                        .map(|i| {
                            let p = random();
                            if mode == 0 || (mode == 1 && i % 4 != 0) { p | 255 } else { p }
                        })
                        .collect();
                    let mut expected = actual.clone();
                    prometeu_drivers::blend_cached_row_scalar(&mut expected, &src);
                    blend_row(&mut actual, &src);
                    assert_eq!(actual, expected, "len={len} mode={mode}");
                }
            }
        }
    }
}
