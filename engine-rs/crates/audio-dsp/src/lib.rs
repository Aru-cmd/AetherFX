use std::collections::BTreeMap;
use std::sync::Arc;

use aether_scene_model::{uuid_to_key56, Composition, LayerSource};
use arc_swap::{ArcSwap, Guard};

/// 2.0 seconds of stereo 48kHz audio per immutable chunk (192_000 i16 samples = 384 KiB).
pub const AUDIO_CHUNK_FRAMES: usize = 96_000;
/// Cap decoded per-asset PCM storage at 20 minutes @ 48kHz to guard Tier-1 device RAM.
pub const MAX_DECODED_AUDIO_FRAMES: usize = 48_000 * 60 * 20;
/// 5ms boundary ramp to prevent hard-cut click/pop artifacts.
const DECLICK_RAMP_US: i64 = 5_000;

/// Immutable chunked stereo interleaved `i16` PCM buffer for a single media asset.
#[derive(Debug, Clone)]
pub struct DecodedAudioAsset {
    pub sample_rate: u32,
    pub channels: u16,
    pub total_frames: usize,
    pub chunks: Vec<Arc<[i16]>>,
}

impl DecodedAudioAsset {
    #[inline]
    pub fn sample_frame_lr(&self, frame_idx: usize) -> (f32, f32) {
        if frame_idx >= self.total_frames {
            return (0.0, 0.0);
        }
        let chunk_idx = frame_idx / AUDIO_CHUNK_FRAMES;
        let in_chunk = (frame_idx % AUDIO_CHUNK_FRAMES) * 2;
        let Some(chunk) = self.chunks.get(chunk_idx) else {
            return (0.0, 0.0);
        };
        if in_chunk + 1 >= chunk.len() {
            return (0.0, 0.0);
        }
        const INV_I16: f32 = 1.0 / 32768.0;
        (
            f32::from(chunk[in_chunk]) * INV_I16,
            f32::from(chunk[in_chunk + 1]) * INV_I16,
        )
    }

    #[inline]
    pub fn sample_linear_lr(&self, pos_frames: f64) -> (f32, f32) {
        if pos_frames < 0.0 || self.total_frames == 0 {
            return (0.0, 0.0);
        }
        let idx0 = pos_frames.floor() as usize;
        if idx0 >= self.total_frames {
            return (0.0, 0.0);
        }
        let frac = (pos_frames - idx0 as f64) as f32;
        let (l0, r0) = self.sample_frame_lr(idx0);
        if frac <= 1e-6 || idx0 + 1 >= self.total_frames {
            return (l0, r0);
        }
        let (l1, r1) = self.sample_frame_lr(idx0 + 1);
        (l0 + (l1 - l0) * frac, r0 + (r1 - r0) * frac)
    }
}

/// Lock-free decoded audio store shared via `ArcSwap` between background FFmpeg decoders
/// and the real-time 48kHz Google Oboe / Export audio threads (ADR-003).
pub struct AudioAssetStore {
    map: ArcSwap<BTreeMap<u64, Arc<DecodedAudioAsset>>>,
}

impl Default for AudioAssetStore {
    fn default() -> Self {
        Self::new()
    }
}

impl AudioAssetStore {
    pub fn new() -> Self {
        Self {
            map: ArcSwap::from_pointee(BTreeMap::new()),
        }
    }

    /// Wait-free snapshot load safe inside real-time Oboe `onAudioReady` callbacks.
    #[inline]
    pub fn load_map(&self) -> Guard<Arc<BTreeMap<u64, Arc<DecodedAudioAsset>>>> {
        self.map.load()
    }

    /// Appends interleaved stereo `i16` samples (`[L0, R0, L1, R1, ...]`) for `asset_key56`.
    /// Splits incoming data into fixed `AUDIO_CHUNK_FRAMES` chunks so prior chunks are never copied.
    pub fn append_interleaved_i16_chunk(
        &self,
        asset_key56: u64,
        sample_rate: u32,
        interleaved_lr: &[i16],
        reset_existing: bool,
    ) {
        let masked_key = asset_key56 & 0x00FF_FFFF_FFFF_FFFF;
        let sr = sample_rate.max(8_000);
        let incoming_frames = interleaved_lr.len() / 2;
        if incoming_frames == 0 && !reset_existing {
            return;
        }

        let current = self.map.load();
        let mut next_map = (**current).clone();

        let mut asset = if reset_existing {
            DecodedAudioAsset {
                sample_rate: sr,
                channels: 2,
                total_frames: 0,
                chunks: Vec::new(),
            }
        } else {
            next_map
                .get(&masked_key)
                .map(|a| (**a).clone())
                .unwrap_or(DecodedAudioAsset {
                    sample_rate: sr,
                    channels: 2,
                    total_frames: 0,
                    chunks: Vec::new(),
                })
        };

        let mut remaining_frames = incoming_frames;
        let mut src_frame_offset = 0usize;

        while remaining_frames > 0 && asset.total_frames < MAX_DECODED_AUDIO_FRAMES {
            let allowed = (MAX_DECODED_AUDIO_FRAMES - asset.total_frames).min(remaining_frames);
            let tail_used_frames = asset.total_frames % AUDIO_CHUNK_FRAMES;

            if tail_used_frames == 0 {
                let take = allowed.min(AUDIO_CHUNK_FRAMES);
                let slice = &interleaved_lr[src_frame_offset * 2..(src_frame_offset + take) * 2];
                asset.chunks.push(Arc::from(slice));
                asset.total_frames += take;
                src_frame_offset += take;
                remaining_frames -= take;
            } else {
                // Only the final partially-filled chunk is rebuilt to pack cleanly to AUDIO_CHUNK_FRAMES.
                let space = AUDIO_CHUNK_FRAMES - tail_used_frames;
                let take = allowed.min(space);
                let mut merged = Vec::with_capacity((tail_used_frames + take) * 2);
                if let Some(last) = asset.chunks.pop() {
                    merged.extend_from_slice(&last);
                }
                let slice = &interleaved_lr[src_frame_offset * 2..(src_frame_offset + take) * 2];
                merged.extend_from_slice(slice);
                asset.chunks.push(Arc::from(merged));
                asset.total_frames += take;
                src_frame_offset += take;
                remaining_frames -= take;
            }
        }

        next_map.insert(masked_key, Arc::new(asset));
        self.map.store(Arc::new(next_map));
    }

    pub fn remove(&self, asset_key56: u64) {
        let masked_key = asset_key56 & 0x00FF_FFFF_FFFF_FFFF;
        let current = self.map.load();
        if !current.contains_key(&masked_key) {
            return;
        }
        let mut next_map = (**current).clone();
        next_map.remove(&masked_key);
        self.map.store(Arc::new(next_map));
    }

    pub fn clear_all(&self) {
        self.map.store(Arc::new(BTreeMap::new()));
    }
}

/// Soft-knee master limiter keeping multi-track sums smoothly inside `[-1.0, 1.0]`.
#[inline]
fn soft_limit(x: f32) -> f32 {
    if !x.is_finite() {
        return 0.0;
    }
    let ax = x.abs();
    if ax <= 0.9 {
        return x;
    }
    let excess = ax - 0.9;
    let compressed = 0.9 + 0.1 * (excess / (0.1 + excess));
    x.signum() * compressed.min(1.0)
}

/// Mixes all active `Audio` and `Video` layers for `comp` into `out_interleaved_lr`.
///
/// **Hard Real-Time Contract (ADR-003):** Performs zero heap allocations, zero locks,
/// and zero syscalls; safe for direct invocation inside Google Oboe `onAudioReady`.
pub fn mix_composition_audio_lock_free(
    comp: &Composition,
    audio_map: &BTreeMap<u64, Arc<DecodedAudioAsset>>,
    start_time_us: i64,
    sample_rate: u32,
    out_interleaved_lr: &mut [f32],
) {
    out_interleaved_lr.fill(0.0);
    let num_frames = out_interleaved_lr.len() / 2;
    if num_frames == 0 || sample_rate == 0 || audio_map.is_empty() {
        return;
    }

    let sr_i64 = i64::from(sample_rate);
    let end_time_us = start_time_us + (num_frames as i64 * 1_000_000 + sr_i64 - 1) / sr_i64;

    for layer in &comp.layers {
        let (asset_id, source_in_us, speed) = match &layer.source {
            LayerSource::Audio {
                asset_id,
                source_in_us,
                speed,
                muted,
            } => {
                if *muted || *speed <= 0.0 {
                    continue;
                }
                (*asset_id, *source_in_us, *speed)
            }
            LayerSource::Video {
                asset_id,
                source_in_us,
                speed,
                reversed,
            } => {
                if !layer.visible || *reversed || *speed <= 0.0 {
                    continue;
                }
                (*asset_id, *source_in_us, *speed)
            }
            _ => continue,
        };

        // Fast range cull
        if layer.out_point_us.0 <= start_time_us || layer.in_point_us.0 >= end_time_us {
            continue;
        }

        let Some(asset) = audio_map.get(&uuid_to_key56(asset_id)) else {
            continue;
        };
        if asset.total_frames == 0 {
            continue;
        }

        let asset_sr = f64::from(asset.sample_rate);
        let src_in_sec = source_in_us.as_seconds_f64();
        let clip_dur_us = (layer.out_point_us.0 - layer.in_point_us.0).max(1);
        let ramp_us = DECLICK_RAMP_US.min(clip_dur_us / 2);

        for f in 0..num_frames {
            let t_us = start_time_us + (f as i64 * 1_000_000) / sr_i64;
            if t_us < layer.in_point_us.0 || t_us >= layer.out_point_us.0 {
                continue;
            }

            let mut gain = 1.0f32;
            if ramp_us > 0 {
                let from_in = t_us - layer.in_point_us.0;
                let to_out = layer.out_point_us.0 - t_us;
                if from_in < ramp_us {
                    gain *= from_in as f32 / ramp_us as f32;
                }
                if to_out < ramp_us {
                    gain *= to_out as f32 / ramp_us as f32;
                }
            }

            let local_sec = (t_us - layer.start_time_us.0) as f64 / 1_000_000.0;
            let media_sec = local_sec * speed + src_in_sec;
            if media_sec < 0.0 {
                continue;
            }

            let (l, r) = asset.sample_linear_lr(media_sec * asset_sr);
            let dst = f * 2;
            out_interleaved_lr[dst] += l * gain;
            out_interleaved_lr[dst + 1] += r * gain;
        }
    }

    for sample in out_interleaved_lr.iter_mut() {
        *sample = soft_limit(*sample);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use aether_core_types::{Rational, TimeUs};
    use aether_scene_model::Layer;
    use uuid::Uuid;

    fn make_dc_pcm(frames: usize, left: i16, right: i16) -> Vec<i16> {
        let mut buf = Vec::with_capacity(frames * 2);
        for _ in 0..frames {
            buf.push(left);
            buf.push(right);
        }
        buf
    }

    #[test]
    fn mixes_video_and_audio_tracks_with_speed_and_source_in_offset() {
        let store = AudioAssetStore::new();
        let vid_asset = Uuid::new_v4();
        let bgm_asset = Uuid::new_v4();

        // Video audio: constant +0.25 L / +0.50 R
        store.append_interleaved_i16_chunk(
            uuid_to_key56(vid_asset),
            48_000,
            &make_dc_pcm(48_000, 8192, 16384),
            true,
        );

        // BGM audio: ramp across 2 seconds (frame i => L = i/20000)
        let mut bgm_pcm = Vec::with_capacity(96_000 * 2);
        for i in 0..96_000usize {
            let v = ((i as f32 / 96_000.0) * 16384.0) as i16;
            bgm_pcm.push(v);
            bgm_pcm.push(-v);
        }
        store.append_interleaved_i16_chunk(uuid_to_key56(bgm_asset), 48_000, &bgm_pcm, true);

        let mut comp = Composition::new(
            "Mix",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(5_000),
        );
        comp.layers.push(Layer::new(
            "Video",
            LayerSource::Video {
                asset_id: vid_asset,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: false,
            },
            0,
            TimeUs::ZERO,
            TimeUs::from_millis(1_000),
        ));
        comp.layers.push(Layer::new(
            "BGM",
            LayerSource::Audio {
                asset_id: bgm_asset,
                source_in_us: TimeUs::from_millis(500),
                speed: 1.5,
                muted: false,
            },
            -1,
            TimeUs::ZERO,
            TimeUs::from_millis(1_000),
        ));

        let mut out = vec![0.0f32; 256 * 2];
        let map = store.load_map();
        // Mix well past 5ms anti-click ramp (at t = 200ms)
        mix_composition_audio_lock_free(&comp, &map, 200_000, 48_000, &mut out);

        // At t = 0.2s: bgm media_sec = 0.2 * 1.5 + 0.5 = 0.8s => idx = 38400 => v = 0.4 * 0.5 = 0.20
        // Video L = 0.25 => combined L ~= 0.45; Video R = 0.50, BGM R = -0.20 => combined R ~= 0.30
        assert!((out[0] - 0.45).abs() < 0.02, "unexpected L={}", out[0]);
        assert!((out[1] - 0.30).abs() < 0.02, "unexpected R={}", out[1]);
    }

    #[test]
    fn boundary_declick_ramp_starts_and_ends_smoothly() {
        let store = AudioAssetStore::new();
        let asset = Uuid::new_v4();
        store.append_interleaved_i16_chunk(
            uuid_to_key56(asset),
            48_000,
            &make_dc_pcm(48_000, 16384, 16384),
            true,
        );

        let mut comp = Composition::new(
            "Ramp",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(2_000),
        );
        comp.layers.push(Layer::new(
            "Clip",
            LayerSource::Audio {
                asset_id: asset,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                muted: false,
            },
            -1,
            TimeUs::from_millis(100),
            TimeUs::from_millis(500),
        ));

        let mut out = vec![0.0f32; 480 * 2]; // 10ms window starting right at 100ms
        let map = store.load_map();
        mix_composition_audio_lock_free(&comp, &map, 100_000, 48_000, &mut out);
        // Sample 0 at exact in_point has gain 0.0; sample at 6ms has full gain 0.5
        assert!(out[0].abs() < 1e-4);
        assert!((out[300 * 2] - 0.5).abs() < 0.01);
    }

    #[test]
    fn muted_hidden_and_reversed_layers_produce_silence() {
        let store = AudioAssetStore::new();
        let asset = Uuid::new_v4();
        store.append_interleaved_i16_chunk(
            uuid_to_key56(asset),
            48_000,
            &make_dc_pcm(48_000, 20000, 20000),
            true,
        );

        let mut comp = Composition::new(
            "Silent",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(2_000),
        );
        comp.layers.push(Layer::new(
            "Muted",
            LayerSource::Audio {
                asset_id: asset,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                muted: true,
            },
            -1,
            TimeUs::ZERO,
            TimeUs::from_millis(1_000),
        ));
        let mut hidden_vid = Layer::new(
            "Hidden",
            LayerSource::Video {
                asset_id: asset,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: false,
            },
            0,
            TimeUs::ZERO,
            TimeUs::from_millis(1_000),
        );
        hidden_vid.visible = false;
        comp.layers.push(hidden_vid);
        comp.layers.push(Layer::new(
            "Rev",
            LayerSource::Video {
                asset_id: asset,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: true,
            },
            1,
            TimeUs::ZERO,
            TimeUs::from_millis(1_000),
        ));

        let mut out = vec![1.0f32; 128 * 2];
        let map = store.load_map();
        mix_composition_audio_lock_free(&comp, &map, 100_000, 48_000, &mut out);
        assert!(out.iter().all(|&s| s == 0.0));
    }

    #[test]
    fn chunk_boundary_interpolation_is_continuous() {
        let store = AudioAssetStore::new();
        let asset = Uuid::new_v4();
        let key = uuid_to_key56(asset);

        // Push in irregular chunks crossing AUDIO_CHUNK_FRAMES (96_000)
        store.append_interleaved_i16_chunk(key, 48_000, &make_dc_pcm(50_000, 16384, -16384), true);
        store.append_interleaved_i16_chunk(key, 48_000, &make_dc_pcm(50_000, 16384, -16384), false);

        let map = store.load_map();
        let decoded = map.get(&key).unwrap();
        assert_eq!(decoded.total_frames, 100_000);
        assert_eq!(decoded.chunks.len(), 2);

        let (l, r) = decoded.sample_linear_lr(95_999.5);
        assert!((l - 0.5).abs() < 1e-4);
        assert!((r + 0.5).abs() < 1e-4);
    }
}
