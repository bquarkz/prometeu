use prometeu_hal::OwnedRgba8888Frame;

/// Copies RGBA8888 pixels in canonical RGBA raw order into the `pixels` RGBA8 frame.
pub fn draw_rgba8888_to_rgba8(src: &[u32], dst_rgba: &mut [u8]) {
    for (i, &px) in src.iter().enumerate() {
        let o = i * 4;
        dst_rgba[o] = ((px >> 24) & 0xFF) as u8;
        dst_rgba[o + 1] = ((px >> 16) & 0xFF) as u8;
        dst_rgba[o + 2] = ((px >> 8) & 0xFF) as u8;
        dst_rgba[o + 3] = (px & 0xFF) as u8;
    }
}

pub fn draw_owned_rgba8888_frame_to_rgba8(frame: &OwnedRgba8888Frame, dst_rgba: &mut [u8]) {
    draw_rgba8888_to_rgba8(&frame.pixels[..frame.required_pixel_len()], dst_rgba);
}

#[cfg(test)]
mod tests {
    use super::{draw_owned_rgba8888_frame_to_rgba8, draw_rgba8888_to_rgba8};
    use prometeu_hal::app_mode::AppMode;
    use prometeu_hal::{FrameId, OwnedRgba8888Frame, RenderOwnership};

    #[test]
    fn draw_rgba8888_to_rgba8_preserves_channel_order_and_alpha() {
        let src = [0x12345678, 0xABCDEF01];
        let mut dst = [0; 8];

        draw_rgba8888_to_rgba8(&src, &mut dst);

        assert_eq!(dst, [0x12, 0x34, 0x56, 0x78, 0xAB, 0xCD, 0xEF, 0x01]);
    }

    #[test]
    fn draw_owned_frame_to_rgba8_uses_owned_rgba8888_pixels() {
        let frame = OwnedRgba8888Frame::packed(
            FrameId::new(3),
            RenderOwnership::new(
                1,
                AppMode::Game,
                "00000000-0000-4000-8000-000000000007"
                    .parse::<prometeu_hal::title_identity::AppId>()
                    .unwrap(),
            ),
            1,
            1,
            vec![0x10203040],
        )
        .expect("test frame should be valid");
        let mut dst = [0; 4];

        draw_owned_rgba8888_frame_to_rgba8(&frame, &mut dst);

        assert_eq!(dst, [0x10, 0x20, 0x30, 0x40]);
    }
}
