use super::*;
use crate::fs::{FsState, VirtualFS};
use crate::services::memcard::MemcardService;
use prometeu_bytecode::{TRAP_INVALID_SYSCALL, TRAP_OOB, TRAP_TYPE, Value};
use prometeu_hal::app_mode::AppMode;
use prometeu_hal::asset::{AssetBacklogPosition, AssetId, AssetLeaseId, AssetOpStatus, BankType};
use prometeu_hal::audio_bridge::AudioControl;
use prometeu_hal::color::Color;
use prometeu_hal::glyph::Glyph;
use prometeu_hal::log::{GUEST_PACKET_BYTES, LogBody, LogLevel, LogSource, LogValue};
use prometeu_hal::primitives::Rect;
use prometeu_hal::sprite::{CoordinateSpace, Sprite};
use prometeu_hal::syscalls::Syscall;
use prometeu_hal::vm_fault::VmFault;
use prometeu_hal::{
    AudioOpStatus, ComposerOpStatus, Gfx2dCommand, GfxUiCommand, HostContext, HostReturn,
    NativeInterface, RuntimePlatform, SyscallId, expect_bool, expect_int,
};
use std::collections::HashMap;
use std::ops::{Deref, DerefMut};
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::atomic::Ordering;

pub(crate) struct VmRuntimeHost<'a> {
    pub runtime: &'a mut VirtualMachineRuntime,
    pub log_service: &'a mut LogService,
    pub fs: &'a mut VirtualFS,
    pub fs_state: &'a mut FsState,
    pub memcard: &'a mut MemcardService,
    pub open_files: &'a mut HashMap<u32, String>,
    pub next_handle: &'a mut u32,
}

impl Deref for VmRuntimeHost<'_> {
    type Target = VirtualMachineRuntime;

    fn deref(&self) -> &Self::Target {
        self.runtime
    }
}

impl DerefMut for VmRuntimeHost<'_> {
    fn deref_mut(&mut self) -> &mut Self::Target {
        self.runtime
    }
}

impl VmRuntimeHost<'_> {
    fn log_tilemap_failure(&mut self, operation: &str, first: i64, second: i64, reason: &str) {
        let body = LogBody::native(
            "tilemap.operation_failed",
            "composer",
            "Tilemap {operation} failed ({first}, {second}): {reason}",
            [
                ("operation", LogValue::String(operation.to_string())),
                ("first", LogValue::Int64(first)),
                ("second", LogValue::Int64(second)),
                ("reason", LogValue::String(reason.to_string())),
            ],
            0,
        );
        let elapsed = self.log_service.elapsed_ms();
        let frame = self.runtime.logical_frame_index;
        self.log_service.emit(elapsed, frame, LogLevel::Error, LogSource::Vm, body);
    }
    fn log_camera_registration_failure(&mut self, scene: &str, object: &str, code: i32) {
        let body = LogBody::native(
            "camera.register_failed",
            "camera",
            "Camera registration failed for {scene} / {object} (code {code})",
            [
                ("scene", LogValue::String(scene.chars().take(128).collect())),
                ("object", LogValue::String(object.chars().take(128).collect())),
                ("code", LogValue::Int32(code)),
            ],
            0,
        );
        let elapsed = self.log_service.elapsed_ms();
        let frame = self.runtime.logical_frame_index;
        self.log_service.emit(elapsed, frame, LogLevel::Error, LogSource::Vm, body);
    }
    fn emit_sprite_args_value(
        platform: &mut dyn RuntimePlatform,
        args: &[Value],
        space: CoordinateSpace,
    ) -> Result<i64, VmFault> {
        let glyph_id = match Self::int_arg_to_u16_status(expect_int(args, 0)?) {
            Ok(value) => value,
            Err(status) => {
                platform.game2d_frame_composer().record_invalid_sprite();
                return Ok(status as i64);
            }
        };
        let palette_id = match Self::int_arg_to_u8_status(expect_int(args, 1)?) {
            Ok(value) if value < 64 => value,
            _ => {
                platform.game2d_frame_composer().record_invalid_sprite();
                return Ok(ComposerOpStatus::ArgRangeInvalid as i64);
            }
        };
        let x = Self::int_arg_to_i32_trap(expect_int(args, 2)?, "sprite x")
            .inspect_err(|_| platform.game2d_frame_composer().record_invalid_sprite())?;
        let y = Self::int_arg_to_i32_trap(expect_int(args, 3)?, "sprite y")
            .inspect_err(|_| platform.game2d_frame_composer().record_invalid_sprite())?;
        let layer = match Self::int_arg_to_u8_status(expect_int(args, 4)?) {
            Ok(value) if value < 8 => value,
            Ok(_) => {
                platform.game2d_frame_composer().record_invalid_sprite();
                return Ok(ComposerOpStatus::LayerInvalid as i64);
            }
            Err(status) => {
                platform.game2d_frame_composer().record_invalid_sprite();
                return Ok(status as i64);
            }
        };
        let bank_id = match Self::int_arg_to_u8_status(expect_int(args, 5)?) {
            Ok(value) => value,
            Err(status) => {
                platform.game2d_frame_composer().record_invalid_sprite();
                return Ok(status as i64);
            }
        };
        let flip_x = expect_bool(args, 6)?;
        let flip_y = expect_bool(args, 7)?;
        let priority = match Self::int_arg_to_u8_status(expect_int(args, 8)?) {
            Ok(value) => value,
            Err(status) => {
                platform.game2d_frame_composer().record_invalid_sprite();
                return Ok(status as i64);
            }
        };

        let status = platform.game2d_frame_composer().emit_sprite(
            Sprite {
                glyph: Glyph { glyph_id, palette_id },
                x,
                y,
                layer,
                bank_id,
                active: false,
                flip_x,
                flip_y,
                priority,
            },
            space,
        );
        Ok(status as i64)
    }

    fn emit_sprite_args(
        platform: &mut dyn RuntimePlatform,
        args: &[Value],
        space: CoordinateSpace,
        ret: &mut HostReturn<'_>,
    ) -> Result<(), VmFault> {
        let status = Self::emit_sprite_args_value(platform, args, space)?;
        ret.push_int(status);
        Ok(())
    }

    fn panic_payload_to_string(payload: Box<dyn std::any::Any + Send>) -> String {
        if let Some(message) = payload.downcast_ref::<String>() {
            return message.clone();
        }
        if let Some(message) = payload.downcast_ref::<&str>() {
            return (*message).to_string();
        }
        "host panic without string payload".to_string()
    }

    fn log_attempt(&mut self, legacy: bool) -> bool {
        let app_id = self.current_app_id;
        let count = self.logs_written_this_frame.entry(app_id).or_default();
        if *count >= VirtualMachineRuntime::MAX_LOGS_PER_FRAME {
            let warn = legacy && *count == VirtualMachineRuntime::MAX_LOGS_PER_FRAME;
            if warn {
                *count += 1;
                self.runtime.emit_log(
                    self.log_service,
                    LogLevel::Warn,
                    LogSource::App { app_id },
                    LogBody::native(
                        "app.log.quota",
                        "app",
                        "App exceeded log limit per frame",
                        [],
                        0,
                    ),
                );
            }
            self.log_service.health.quota = self.log_service.health.quota.saturating_add(1);
            return false;
        }
        *count += 1;
        true
    }

    fn reject_log_payload(&mut self) {
        self.log_service.health.rejected_payload =
            self.log_service.health.rejected_payload.saturating_add(1);
    }

    fn syscall_log_write(&mut self, level_val: i64, tag: u16, msg: &str) -> Result<(), VmFault> {
        let level = LogLevel::from_guest(level_val)
            .ok_or_else(|| VmFault::Trap(TRAP_TYPE, format!("Invalid log level: {level_val}")))?;
        let mut end = msg.len().min(VirtualMachineRuntime::MAX_LOG_LEN);
        while !msg.is_char_boundary(end) {
            end -= 1;
        }
        let body = LogBody::native(
            "app.log.write",
            "app",
            "{text}",
            [("text", LogValue::String(msg[..end].into()))],
            tag,
        );
        self.runtime.emit_log(
            self.log_service,
            level,
            LogSource::App { app_id: self.runtime.current_app_id },
            body,
        );
        Ok(())
    }

    fn syscall_log_emit(&mut self, args: &[Value], ret: &mut HostReturn) -> bool {
        if !self.log_attempt(false) {
            return false;
        }
        let Some(level) = expect_int(args, 0).ok().and_then(LogLevel::from_guest) else {
            self.reject_log_payload();
            return false;
        };
        if !self.log_service.enabled(level) {
            self.log_service.health.filtered = self.log_service.health.filtered.saturating_add(1);
            return false;
        }
        let Some(Value::String(packet)) = args.get(1) else {
            self.reject_log_payload();
            return false;
        };
        if packet.len() > GUEST_PACKET_BYTES {
            self.reject_log_payload();
            return false;
        }
        if let Ok(arrays) = ret.byte_arrays() {
            arrays.charge_work(packet.len() as u64);
        }
        self.runtime.emit_log(
            self.log_service,
            level,
            LogSource::App { app_id: self.runtime.current_app_id },
            LogBody::from_guest(packet),
        )
    }

    pub(crate) fn get_color(&self, value: i64) -> Result<Color, VmFault> {
        let raw = u32::try_from(value)
            .map_err(|_| VmFault::Trap(TRAP_OOB, "Color value out of bounds".into()))?;
        Ok(Color::from_raw(raw))
    }

    fn int_arg_to_i32_trap(value: i64, name: &str) -> Result<i32, VmFault> {
        i32::try_from(value)
            .map_err(|_| VmFault::Trap(TRAP_OOB, format!("{name} value out of bounds")))
    }

    fn int_arg_to_u8_status(value: i64) -> Result<u8, ComposerOpStatus> {
        u8::try_from(value).map_err(|_| ComposerOpStatus::ArgRangeInvalid)
    }

    fn int_arg_to_u16_status(value: i64) -> Result<u16, ComposerOpStatus> {
        u16::try_from(value).map_err(|_| ComposerOpStatus::ArgRangeInvalid)
    }

    fn is_game_profile_syscall(syscall: Syscall) -> bool {
        matches!(
            syscall,
            Syscall::ScenePaint
                | Syscall::CameraRegister
                | Syscall::CameraUnregister
                | Syscall::CameraSetPriority
                | Syscall::CameraSelected
                | Syscall::GfxClear
                | Syscall::GfxFillRect
                | Syscall::GfxDrawLine
                | Syscall::GfxDrawCircle
                | Syscall::GfxDrawDisc
                | Syscall::GfxDrawSquare
                | Syscall::GfxDrawText
                | Syscall::ComposerReserveTilemap
                | Syscall::ComposerEnableTilemap
                | Syscall::ComposerDisableTilemap
                | Syscall::ComposerReleaseTilemap
                | Syscall::ComposerSetCamera
                | Syscall::ComposerEmitWorldSprite
                | Syscall::ComposerEmitScreenSprite
                | Syscall::ComposerEmitHudGlyph
                | Syscall::ComposerSetBackground
                | Syscall::SystemPlayRegister
                | Syscall::SystemPlayStopRequested
                | Syscall::SystemPlayReportStop
                | Syscall::AssetAcquire
                | Syscall::AssetLeaseStatus
                | Syscall::AssetLeaseCommit
                | Syscall::AssetRelease
                | Syscall::AssetLoad
                | Syscall::AssetStatus
                | Syscall::AssetCommit
                | Syscall::AssetCancel
                | Syscall::BankInfo
                | Syscall::SceneOpen
                | Syscall::SceneCreate
                | Syscall::SceneSetPosition
                | Syscall::SceneReadPosition
                | Syscall::SceneSetSprite
                | Syscall::SceneReadSprite
                | Syscall::SceneClose
                | Syscall::SceneQuerySprites
                | Syscall::SceneCountSprites
                | Syscall::SceneReleaseResult
                | Syscall::SceneCreateRoot
                | Syscall::SceneBeginManaged
                | Syscall::ScenePublishManaged
                | Syscall::SceneRendererCreate
                | Syscall::SceneRendererRead
                | Syscall::SceneRendererSetPivot
                | Syscall::SceneRendererSetOffset
                | Syscall::SceneRendererSetLayer
                | Syscall::SceneRendererSetPriority
                | Syscall::SceneRendererRelease
                | Syscall::SceneRendererEmit
                | Syscall::SceneLoadingEpoch
                | Syscall::SceneEntityRelease
                | Syscall::SceneWorldPosition
                | Syscall::SceneTransformRead
                | Syscall::SceneTransformWrite
        )
    }

    fn ensure_game_profile_syscall(&self, syscall: Syscall) -> Result<(), VmFault> {
        if Self::is_game_profile_syscall(syscall)
            && self.current_cartridge_app_mode != AppMode::Game
        {
            return Err(VmFault::Trap(
                TRAP_INVALID_SYSCALL,
                format!("{} is only available to the Game profile", syscall.name()),
            ));
        }

        Ok(())
    }
}

impl NativeInterface for VmRuntimeHost<'_> {
    fn syscall(
        &mut self,
        id: SyscallId,
        args: &[Value],
        ret: &mut HostReturn,
        ctx: &mut HostContext,
    ) -> Result<(), VmFault> {
        self.atomic_telemetry.syscalls.fetch_add(1, Ordering::Relaxed);
        let syscall = Syscall::from_u32(id).ok_or_else(|| {
            VmFault::Trap(
                TRAP_INVALID_SYSCALL,
                if id == 0x1104 {
                    "Retired composer.emit_sprite ABI (0x1104); recompile the cartridge".into()
                } else {
                    format!("Unknown syscall: 0x{:08X}", id)
                },
            )
        })?;

        self.ensure_game_profile_syscall(syscall)?;

        // Scene state belongs to this VM session and has no platform dependency.
        if matches!(
            syscall,
            Syscall::SceneLoadingEpoch
                | Syscall::CameraRegister
                | Syscall::CameraUnregister
                | Syscall::CameraSetPriority
                | Syscall::CameraSelected
                | Syscall::SceneEntitySetActive
                | Syscall::SceneEntityActiveRequest
                | Syscall::SceneEntityActivePublish
                | Syscall::SceneEntityActiveAdmit
                | Syscall::SceneEntityActiveLocalRead
                | Syscall::SceneEntityActiveEffectiveRead
                | Syscall::SceneEntityActiveRetiredRead
                | Syscall::SceneEntityBelongs
                | Syscall::SceneEntityRetire
                | Syscall::SceneRendererSetImage
                | Syscall::SceneRendererSnapshot
                | Syscall::SceneRendererActiveRead
                | Syscall::SceneRendererActiveWrite
                | Syscall::SceneEntityRelease
                | Syscall::SceneOpen
                | Syscall::SceneCreate
                | Syscall::SceneSetPosition
                | Syscall::SceneReadPosition
                | Syscall::SceneSetSprite
                | Syscall::SceneReadSprite
                | Syscall::SceneClose
                | Syscall::SceneQuerySprites
                | Syscall::SceneCountSprites
                | Syscall::SceneReleaseResult
                | Syscall::SceneCreateRoot
                | Syscall::SceneBeginManaged
                | Syscall::ScenePublishManaged
                | Syscall::SceneRendererCreate
                | Syscall::SceneRendererRead
                | Syscall::SceneRendererSetPivot
                | Syscall::SceneRendererSetOffset
                | Syscall::SceneRendererSetLayer
                | Syscall::SceneRendererSetPriority
                | Syscall::SceneRendererRelease
                | Syscall::SceneWorldPosition
                | Syscall::SceneTransformRead
                | Syscall::SceneTransformWrite
        ) {
            let expected = usize::from(prometeu_hal::syscalls::meta_for(syscall).ret_slots);
            if !ret.can_write_exact(expected) {
                return Err(VmFault::Panic("scene return buffer is not reserved".into()));
            }
            let native_ref = |index: usize| match args.get(index) {
                Some(Value::NativeRef(value)) => Ok(*value),
                Some(Value::Null) => Ok(prometeu_bytecode::NativeRef::NULL),
                _ => Err(VmFault::Trap(TRAP_TYPE, "expected native scene reference".into())),
            };
            let float = |index: usize| match args.get(index) {
                Some(Value::Float(value)) => Ok(*value),
                _ => Err(VmFault::Trap(TRAP_TYPE, "expected float".into())),
            };
            let int32 = |index: usize| match args.get(index) {
                Some(Value::Int32(value)) => Ok(*value),
                _ => Err(VmFault::Trap(TRAP_TYPE, "expected int32".into())),
            };
            let boolean = |index: usize| match args.get(index) {
                Some(Value::Boolean(value)) => Ok(*value),
                _ => Err(VmFault::Trap(TRAP_TYPE, "expected boolean".into())),
            };
            match syscall {
                Syscall::CameraRegister => {
                    let owner = native_ref(0)?;
                    let priority = int32(1)?;
                    let scene_name = match args.get(2) {
                        Some(Value::String(value)) => value.as_ref(),
                        _ => return Err(VmFault::Trap(TRAP_TYPE, "expected scene name".into())),
                    };
                    let object_name = match args.get(3) {
                        Some(Value::String(value)) => value.as_ref(),
                        _ => return Err(VmFault::Trap(TRAP_TYPE, "expected object name".into())),
                    };
                    let scene_instance = int32(4)?;
                    if !self.scene_arena.entity_effective_active(owner).unwrap_or(false) {
                        self.log_camera_registration_failure(scene_name, object_name, 1);
                        ret.push_i32(1);
                        ret.push_int(0);
                    } else {
                        match self.camera_queue.register(
                            owner,
                            priority,
                            scene_name,
                            object_name,
                            scene_instance,
                        ) {
                            Ok(registration) => {
                                ret.push_i32(0);
                                ret.push_int(registration as i64);
                            }
                            Err(error) => {
                                let status = error.status();
                                self.log_camera_registration_failure(
                                    scene_name,
                                    object_name,
                                    status,
                                );
                                ret.push_i32(status);
                                ret.push_int(0);
                            }
                        }
                    }
                }
                Syscall::CameraUnregister => {
                    let registration = u64::try_from(expect_int(args, 0)?).unwrap_or(0);
                    ret.push_i32(
                        self.camera_queue
                            .unregister(registration)
                            .map_or_else(|e| e.status(), |_| 0),
                    );
                }
                Syscall::CameraSetPriority => {
                    let registration = u64::try_from(expect_int(args, 0)?).unwrap_or(0);
                    ret.push_i32(
                        self.camera_queue
                            .set_priority(registration, int32(1)?)
                            .map_or_else(|e| e.status(), |_| 0),
                    );
                }
                Syscall::CameraSelected => match self.camera_queue.selected() {
                    Some(owner) if self.scene_arena.entity_effective_active(owner).is_ok() => {
                        ret.push_i32(0);
                        ret.push_native_ref(owner);
                    }
                    Some(_) => {
                        ret.push_i32(2);
                        ret.push_null();
                    }
                    None => {
                        ret.push_i32(1);
                        ret.push_null();
                    }
                },
                Syscall::SceneEntityActiveRequest => {
                    let status = self
                        .scene_arena
                        .entity_request_active(native_ref(0)?, boolean(1)?)
                        .map_or_else(|e| e.status(), |_| 0);
                    ret.push_i32(status);
                }
                Syscall::SceneEntityActivePublish => {
                    let status = self
                        .scene_arena
                        .publish_activation(native_ref(0)?)
                        .map_or_else(|e| e.status(), |_| 0);
                    ret.push_i32(status);
                }
                Syscall::SceneEntityActiveAdmit => {
                    let status = self
                        .scene_arena
                        .entity_active_admit(native_ref(0)?)
                        .map_or_else(|e| e.status(), |_| 0);
                    ret.push_i32(status);
                }
                Syscall::SceneEntityActiveLocalRead => {
                    let (status, value) = self
                        .scene_arena
                        .entity_local_active(native_ref(0)?)
                        .map_or_else(|e| (e.status(), false), |v| (0, v));
                    ret.push_i32(status);
                    ret.push_bool(value);
                }
                Syscall::SceneEntityActiveEffectiveRead => {
                    let (status, value) = self
                        .scene_arena
                        .entity_effective_active(native_ref(0)?)
                        .map_or_else(|e| (e.status(), false), |v| (0, v));
                    ret.push_i32(status);
                    ret.push_bool(value);
                }
                Syscall::SceneEntityActiveRetiredRead => {
                    let (status, value) = self
                        .scene_arena
                        .entity_retired(native_ref(0)?)
                        .map_or_else(|e| (e.status(), false), |v| (0, v));
                    ret.push_i32(status);
                    ret.push_bool(value);
                }
                Syscall::SceneEntityBelongs => {
                    let (status, value) = self
                        .scene_arena
                        .entity_belongs(native_ref(0)?, native_ref(1)?)
                        .map_or_else(|e| (e.status(), false), |v| (0, v));
                    ret.push_i32(status);
                    ret.push_bool(value);
                }
                Syscall::SceneEntitySetActive => {
                    let status = self
                        .scene_arena
                        .entity_set_active(native_ref(0)?, boolean(1)?)
                        .map_or_else(|e| e.status(), |_| 0);
                    ret.push_i32(status);
                }
                Syscall::SceneEntityRetire => {
                    let status = self
                        .scene_arena
                        .resident_retire(native_ref(0)?)
                        .map_or_else(|e| e.status(), |_| 0);
                    ret.push_i32(status);
                }
                Syscall::SceneRendererSetImage => {
                    let status = self
                        .scene_arena
                        .renderer_set_image(native_ref(0)?, int32(1)?, int32(2)?, int32(3)?)
                        .map_or_else(|e| e.status(), |_| 0);
                    ret.push_i32(status);
                }
                Syscall::SceneRendererSnapshot => {
                    let status = self
                        .scene_arena
                        .renderer_set_enabled(native_ref(0)?, boolean(1)?)
                        .map_or_else(|e| e.status(), |_| 0);
                    ret.push_i32(status);
                }
                Syscall::SceneRendererActiveRead => {
                    let (status, active) = self
                        .scene_arena
                        .renderer_active(native_ref(0)?)
                        .map_or_else(|e| (e.status(), false), |v| (0, v));
                    ret.push_i32(status);
                    ret.push_bool(active);
                }
                Syscall::SceneRendererActiveWrite => {
                    let status = self
                        .scene_arena
                        .renderer_resident_snapshot(native_ref(0)?, boolean(1)?)
                        .map_or_else(|e| e.status(), |_| 0);
                    ret.push_i32(status);
                }
                Syscall::SceneWorldPosition => {
                    let position = self.scene_arena.world_position_native(native_ref(0)?).map_err(
                        |error| match error {
                            scene_arena::Error::Numeric(error) => {
                                VmFault::Trap(error.code, "world position".into())
                            }
                            _ => VmFault::Trap(
                                prometeu_bytecode::TRAP_INVALID_HANDLE,
                                "invalid transform reference during world position read".into(),
                            ),
                        },
                    )?;
                    ret.push_i32(0);
                    ret.push_f64(position[0]);
                    ret.push_f64(position[1]);
                }
                Syscall::SceneTransformRead | Syscall::SceneTransformWrite => {
                    let reference = native_ref(0)?;
                    if syscall == Syscall::SceneTransformRead {
                        let position =
                            self.scene_arena.read_position_native(reference).map_err(|_| {
                                VmFault::Trap(
                                    prometeu_bytecode::TRAP_INVALID_HANDLE,
                                    "invalid transform reference during read".into(),
                                )
                            })?;
                        ret.push_i32(0);
                        ret.push_f64(position[0]);
                        ret.push_f64(position[1]);
                    } else {
                        let position = [float(1)?, float(2)?];
                        let status = match self.scene_arena.set_position_native(reference, position)
                        {
                            Ok(()) => 0,
                            Err(
                                scene_arena::Error::InvalidArena
                                | scene_arena::Error::InvalidEntity,
                            ) => {
                                return Err(VmFault::Trap(
                                    prometeu_bytecode::TRAP_INVALID_HANDLE,
                                    "invalid transform reference during write".into(),
                                ));
                            }
                            Err(error) => error.status(),
                        };
                        ret.push_i32(status);
                    }
                }
                Syscall::SceneLoadingEpoch => {
                    ret.push_int(self.scene_arena.loading_epoch());
                }
                Syscall::SceneEntityRelease => {
                    let reference = native_ref(0)?;
                    ret.push_i32(
                        self.scene_arena
                            .release_entity_native(reference)
                            .map_or_else(|e| e.status(), |_| 0),
                    );
                }
                Syscall::SceneOpen | Syscall::SceneBeginManaged => {
                    match if syscall == Syscall::SceneOpen {
                        self.scene_arena.open_native()
                    } else {
                        self.scene_arena.begin_managed_native()
                    } {
                        Ok(handle) => {
                            ret.push_i32(0);
                            ret.push_native_ref(handle);
                        }
                        Err(error) => {
                            ret.push_i32(error.status());
                            ret.push_null();
                        }
                    }
                }
                Syscall::SceneCreate => {
                    let arena = native_ref(0)?;
                    let ordinal = match args.get(1) {
                        Some(Value::Int32(v)) if *v >= 0 => *v as u32,
                        Some(Value::Int32(_)) => {
                            ret.push_i32(2);
                            ret.push_null();
                            return Ok(());
                        }
                        _ => return Err(VmFault::Trap(TRAP_TYPE, "expected int32 ordinal".into())),
                    };
                    let parent = match args.get(2) {
                        Some(Value::Null) => Some(prometeu_bytecode::NativeRef::NULL),
                        Some(Value::NativeRef(v)) => Some(*v),
                        _ => {
                            return Err(VmFault::Trap(
                                TRAP_TYPE,
                                "expected optional parent reference".into(),
                            ));
                        }
                    };
                    let position = [float(3)?, float(4)?];
                    match self.scene_arena.create_entity_native(arena, ordinal, parent, position) {
                        Ok(handle) => {
                            ret.push_i32(0);
                            ret.push_native_ref(handle);
                        }
                        Err(error) => {
                            ret.push_i32(error.status());
                            ret.push_null();
                        }
                    }
                }
                Syscall::SceneCreateRoot => {
                    let arena = native_ref(0)?;
                    let ordinal = match args.get(1) {
                        Some(Value::Int32(v)) if *v >= 0 => *v as u32,
                        Some(Value::Int32(_)) => {
                            ret.push_i32(2);
                            ret.push_null();
                            return Ok(());
                        }
                        _ => return Err(VmFault::Trap(TRAP_TYPE, "expected int32 ordinal".into())),
                    };
                    let position = [float(2)?, float(3)?];
                    match self.scene_arena.create_entity_native(arena, ordinal, None, position) {
                        Ok(handle) => {
                            ret.push_i32(0);
                            ret.push_native_ref(handle);
                        }
                        Err(error) => {
                            ret.push_i32(error.status());
                            ret.push_null();
                        }
                    }
                }
                Syscall::SceneSetPosition => {
                    let handle = native_ref(0)?;
                    let position = [float(1)?, float(2)?];
                    ret.push_i32(
                        self.scene_arena
                            .set_position_native(handle, position)
                            .map_or_else(|error| error.status(), |_| 0),
                    );
                }
                Syscall::SceneReadPosition => {
                    let handle = native_ref(0)?;
                    match self.scene_arena.read_position_native(handle) {
                        Ok([x, y]) => {
                            ret.push_i32(0);
                            ret.push_f64(x);
                            ret.push_f64(y);
                        }
                        Err(error) => {
                            ret.push_i32(error.status());
                            ret.push_f64(0.0);
                            ret.push_f64(0.0);
                        }
                    }
                }
                Syscall::SceneSetSprite => {
                    let handle = native_ref(0)?;
                    let present = boolean(1)?;
                    let sprite = scene_arena::Sprite {
                        glyph: int32(2)?,
                        palette: int32(3)?,
                        bank: int32(4)?,
                        layer: int32(5)?,
                        priority: int32(6)?,
                        pivot: [float(7)?, float(8)?],
                        offset: [float(9)?, float(10)?],
                        flip_x: boolean(11)?,
                        flip_y: boolean(12)?,
                    };
                    ret.push_i32(
                        self.scene_arena
                            .set_sprite_native(handle, present.then_some(sprite))
                            .map_or_else(|error| error.status(), |_| 0),
                    );
                }
                Syscall::SceneReadSprite => {
                    let handle = native_ref(0)?;
                    let result = self.scene_arena.read_sprite_native(handle);
                    let status = result.as_ref().map_or_else(|error| error.status(), |_| 0);
                    let sprite = result.ok().flatten();
                    ret.push_i32(status);
                    ret.push_bool(sprite.is_some());
                    let sprite = sprite.unwrap_or(scene_arena::Sprite {
                        glyph: 0,
                        palette: 0,
                        bank: 0,
                        layer: 0,
                        priority: 0,
                        pivot: [0.0; 2],
                        offset: [0.0; 2],
                        flip_x: false,
                        flip_y: false,
                    });
                    for value in
                        [sprite.glyph, sprite.palette, sprite.bank, sprite.layer, sprite.priority]
                    {
                        ret.push_i32(value);
                    }
                    for value in
                        [sprite.pivot[0], sprite.pivot[1], sprite.offset[0], sprite.offset[1]]
                    {
                        ret.push_f64(value);
                    }
                    ret.push_bool(sprite.flip_x);
                    ret.push_bool(sprite.flip_y);
                }
                Syscall::SceneClose => {
                    let handle = native_ref(0)?;
                    ret.push_i32(
                        self.scene_arena.close_native(handle).map_or_else(|e| e.status(), |_| 0),
                    );
                }
                Syscall::ScenePublishManaged => {
                    let handle = native_ref(0)?;
                    ret.push_i32(
                        self.scene_arena
                            .publish_managed_native(handle)
                            .map_or_else(|e| e.status(), |_| 0),
                    );
                }
                Syscall::SceneRendererCreate => {
                    let state = scene_arena::RendererState {
                        pivot: [float(1)?, float(2)?],
                        offset: [float(3)?, float(4)?],
                        layer: int32(5)?,
                        priority: int32(6)?,
                    };
                    let owner = native_ref(0)?;
                    let result = self.scene_arena.create_sprite_renderer_native(
                        owner,
                        state,
                        int32(7)?,
                        int32(8)?,
                        int32(9)?,
                    );
                    match result {
                        Ok(handle) => {
                            ret.push_i32(0);
                            ret.push_native_ref(handle);
                        }
                        Err(error) => {
                            ret.push_i32(error.status());
                            ret.push_null();
                        }
                    }
                }
                Syscall::SceneRendererRead => {
                    let handle = native_ref(0)?;
                    let state = self.scene_arena.renderer_state_native(handle);
                    let status = state.as_ref().map_or_else(|error| error.status(), |_| 0);
                    let state = state.unwrap_or(scene_arena::RendererState {
                        pivot: [0.0; 2],
                        offset: [0.0; 2],
                        layer: 0,
                        priority: 0,
                    });
                    ret.push_i32(status);
                    for value in [state.pivot[0], state.pivot[1], state.offset[0], state.offset[1]]
                    {
                        ret.push_f64(value);
                    }
                    ret.push_i32(state.layer);
                    ret.push_i32(state.priority);
                }
                Syscall::SceneRendererSetPivot | Syscall::SceneRendererSetOffset => {
                    let handle = native_ref(0)?;
                    let value = [float(1)?, float(2)?];
                    let result = self.scene_arena.update_renderer_native(handle, |state| {
                        if syscall == Syscall::SceneRendererSetPivot {
                            state.pivot = value;
                        } else {
                            state.offset = value;
                        }
                    });
                    ret.push_i32(result.map_or_else(|error| error.status(), |_| 0));
                }
                Syscall::SceneRendererSetLayer | Syscall::SceneRendererSetPriority => {
                    let handle = native_ref(0)?;
                    let value = int32(1)?;
                    let result = self.scene_arena.update_renderer_native(handle, |state| {
                        if syscall == Syscall::SceneRendererSetLayer {
                            state.layer = value;
                        } else {
                            state.priority = value;
                        }
                    });
                    ret.push_i32(result.map_or_else(|error| error.status(), |_| 0));
                }
                Syscall::SceneRendererRelease => {
                    let handle = native_ref(0)?;
                    ret.push_i32(
                        self.scene_arena
                            .release_renderer_native(handle)
                            .map_or_else(|error| error.status(), |_| 0),
                    );
                }
                Syscall::SceneQuerySprites => {
                    let handle = native_ref(0)?;
                    match self.scene_arena.query_native(handle) {
                        Ok(result) => {
                            ret.push_i32(0);
                            ret.push_native_ref(result);
                        }
                        Err(error) => {
                            ret.push_i32(error.status());
                            ret.push_null();
                        }
                    }
                }
                Syscall::SceneCountSprites => {
                    let handle = native_ref(0)?;
                    let bank = int32(1)?;
                    match self.scene_arena.count_sprites_native(handle, bank) {
                        Ok(count) => {
                            ret.push_i32(0);
                            ret.push_i32(count as i32);
                        }
                        Err(error) => {
                            ret.push_i32(error.status());
                            ret.push_i32(0);
                        }
                    }
                }
                Syscall::SceneReleaseResult => {
                    let handle = native_ref(0)?;
                    ret.push_i32(
                        self.scene_arena
                            .release_result_native(handle)
                            .map_or_else(|e| e.status(), |_| 0),
                    );
                }
                _ => unreachable!(),
            }
            return Ok(());
        }

        if matches!(syscall, Syscall::SceneRendererEmit) && !ret.can_write_exact(1) {
            return Err(VmFault::Panic("renderer return buffer is not reserved".into()));
        }
        if matches!(syscall, Syscall::ScenePaint) && !ret.can_write_exact(1) {
            return Err(VmFault::Panic("scene paint return buffer is not reserved".into()));
        }
        let platform = ctx.require_platform()?;

        match syscall {
            Syscall::ScenePaint => {
                let reference = match args.first() {
                    Some(Value::NativeRef(value)) => *value,
                    _ => {
                        return Err(VmFault::Trap(
                            TRAP_TYPE,
                            "expected native arena reference".into(),
                        ));
                    }
                };
                let mut status = 0i64;
                let visit = self.scene_arena.resident_visit(reference, |position, sprite| {
                    let coordinate = |position, offset, pivot| {
                        use prometeu_vm::numeric::{add, round, sub, to_i64};
                        (|| -> Result<i32, prometeu_vm::NumericError> {
                            Ok(to_i64(round(sub(add(position, offset)?, pivot)?)?, 32)? as i32)
                        })()
                        .map_err(|error| {
                            VmFault::Trap(error.code, "resident sprite coordinates".into())
                        })
                    };
                    let x = coordinate(position[0], sprite.offset[0], sprite.pivot[0])?;
                    let y = coordinate(position[1], sprite.offset[1], sprite.pivot[1])?;
                    let values = [
                        Value::Int32(sprite.glyph),
                        Value::Int32(sprite.palette),
                        Value::Int32(x),
                        Value::Int32(y),
                        Value::Int32(sprite.layer),
                        Value::Int32(sprite.bank),
                        Value::Boolean(sprite.flip_x),
                        Value::Boolean(sprite.flip_y),
                        Value::Int32(sprite.priority),
                    ];
                    let current =
                        Self::emit_sprite_args_value(platform, &values, CoordinateSpace::World)?;
                    if status == 0 {
                        status = current;
                    }
                    Ok::<(), VmFault>(())
                });
                match visit {
                    Ok(result) => result?,
                    Err(scene_arena::Error::Numeric(error)) => {
                        return Err(VmFault::Trap(error.code, "resident world position".into()));
                    }
                    Err(error) => {
                        ret.push_i32(error.status());
                        return Ok(());
                    }
                }
                ret.push_i32(status as i32);
                Ok(())
            }
            Syscall::SceneLoadingEpoch
            | Syscall::SceneEntitySetActive
            | Syscall::SceneEntityActiveRequest
            | Syscall::SceneEntityActivePublish
            | Syscall::SceneEntityActiveAdmit
            | Syscall::SceneEntityActiveLocalRead
            | Syscall::SceneEntityActiveEffectiveRead
            | Syscall::SceneEntityActiveRetiredRead
            | Syscall::SceneEntityBelongs
            | Syscall::SceneEntityRetire
            | Syscall::SceneRendererSetImage
            | Syscall::SceneRendererSnapshot
            | Syscall::SceneRendererActiveRead
            | Syscall::SceneRendererActiveWrite
            | Syscall::SceneEntityRelease
            | Syscall::SceneOpen
            | Syscall::SceneCreate
            | Syscall::SceneSetPosition
            | Syscall::SceneReadPosition
            | Syscall::SceneSetSprite
            | Syscall::SceneReadSprite
            | Syscall::SceneClose
            | Syscall::SceneQuerySprites
            | Syscall::SceneCountSprites
            | Syscall::SceneReleaseResult
            | Syscall::SceneCreateRoot
            | Syscall::SceneBeginManaged
            | Syscall::ScenePublishManaged
            | Syscall::SceneRendererCreate
            | Syscall::SceneRendererRead
            | Syscall::SceneRendererSetPivot
            | Syscall::SceneRendererSetOffset
            | Syscall::SceneRendererSetLayer
            | Syscall::SceneRendererSetPriority
            | Syscall::SceneRendererRelease
            | Syscall::SceneTransformRead
            | Syscall::SceneWorldPosition
            | Syscall::CameraRegister
            | Syscall::CameraUnregister
            | Syscall::CameraSetPriority
            | Syscall::CameraSelected
            | Syscall::SceneTransformWrite => unreachable!(),
            Syscall::SystemPlayRegister => {
                if self.play_stop == PlayStopState::Unregistered {
                    self.play_stop = PlayStopState::Registered;
                    ret.push_int(0);
                } else {
                    ret.push_int(1);
                }
                Ok(())
            }
            Syscall::SystemPlayStopRequested => {
                ret.push_int(i64::from(
                    self.play_stop != PlayStopState::Unregistered
                        && self.play_stop != PlayStopState::Registered,
                ));
                Ok(())
            }
            Syscall::SystemPlayReportStop => {
                let report = expect_int(args, 0)?;
                if self.play_stop == PlayStopState::Requested && matches!(report, 1 | 2) {
                    self.play_stop =
                        if report == 1 { PlayStopState::Completed } else { PlayStopState::Failed };
                    ret.push_int(0);
                } else {
                    ret.push_int(1);
                }
                Ok(())
            }
            Syscall::GfxClear => {
                let color = self.get_color(expect_int(args, 0)?)?;
                self.gfx2d_commands.push(Gfx2dCommand::Clear { color });
                Ok(())
            }
            Syscall::GfxUiClear => {
                if self.current_cartridge_app_mode != AppMode::Shell {
                    return Err(VmFault::Trap(
                        TRAP_INVALID_SYSCALL,
                        format!("{} is only available to the Shell profile", syscall.name()),
                    ));
                }
                let color = self.get_color(expect_int(args, 0)?)?;
                self.gfxui_commands.push(GfxUiCommand::Clear { color });
                Ok(())
            }
            Syscall::GfxFillRect => {
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let w = expect_int(args, 2)? as i32;
                let h = expect_int(args, 3)? as i32;
                let color = self.get_color(expect_int(args, 4)?)?;
                self.gfx2d_commands
                    .push(Gfx2dCommand::FillRect { rect: Rect { x, y, w, h }, color });
                Ok(())
            }
            Syscall::GfxUiFillRect => {
                if self.current_cartridge_app_mode != AppMode::Shell {
                    return Err(VmFault::Trap(
                        TRAP_INVALID_SYSCALL,
                        format!("{} is only available to the Shell profile", syscall.name()),
                    ));
                }
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let w = expect_int(args, 2)? as i32;
                let h = expect_int(args, 3)? as i32;
                let color = self.get_color(expect_int(args, 4)?)?;
                self.gfxui_commands
                    .push(GfxUiCommand::FillRect { rect: Rect { x, y, w, h }, color });
                Ok(())
            }
            Syscall::GfxDrawLine => {
                let x1 = expect_int(args, 0)? as i32;
                let y1 = expect_int(args, 1)? as i32;
                let x2 = expect_int(args, 2)? as i32;
                let y2 = expect_int(args, 3)? as i32;
                let color = self.get_color(expect_int(args, 4)?)?;
                self.gfx2d_commands.push(Gfx2dCommand::DrawLine {
                    x0: x1,
                    y0: y1,
                    x1: x2,
                    y1: y2,
                    color,
                });
                Ok(())
            }
            Syscall::GfxUiDrawLine => {
                if self.current_cartridge_app_mode != AppMode::Shell {
                    return Err(VmFault::Trap(
                        TRAP_INVALID_SYSCALL,
                        format!("{} is only available to the Shell profile", syscall.name()),
                    ));
                }
                let x1 = expect_int(args, 0)? as i32;
                let y1 = expect_int(args, 1)? as i32;
                let x2 = expect_int(args, 2)? as i32;
                let y2 = expect_int(args, 3)? as i32;
                let color = self.get_color(expect_int(args, 4)?)?;
                self.gfxui_commands.push(GfxUiCommand::DrawLine {
                    x0: x1,
                    y0: y1,
                    x1: x2,
                    y1: y2,
                    color,
                });
                Ok(())
            }
            Syscall::GfxDrawCircle => {
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let r = expect_int(args, 2)? as i32;
                let color = self.get_color(expect_int(args, 3)?)?;
                self.gfx2d_commands.push(Gfx2dCommand::DrawCircle { x, y, radius: r, color });
                Ok(())
            }
            Syscall::GfxUiDrawCircle => {
                if self.current_cartridge_app_mode != AppMode::Shell {
                    return Err(VmFault::Trap(
                        TRAP_INVALID_SYSCALL,
                        format!("{} is only available to the Shell profile", syscall.name()),
                    ));
                }
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let r = expect_int(args, 2)? as i32;
                let color = self.get_color(expect_int(args, 3)?)?;
                self.gfxui_commands.push(GfxUiCommand::DrawCircle { x, y, radius: r, color });
                Ok(())
            }
            Syscall::GfxDrawDisc => {
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let r = expect_int(args, 2)? as i32;
                let border_color = self.get_color(expect_int(args, 3)?)?;
                let fill_color = self.get_color(expect_int(args, 4)?)?;
                self.gfx2d_commands.push(Gfx2dCommand::DrawDisc {
                    x,
                    y,
                    radius: r,
                    border_color,
                    fill_color,
                });
                Ok(())
            }
            Syscall::GfxUiDrawDisc => {
                if self.current_cartridge_app_mode != AppMode::Shell {
                    return Err(VmFault::Trap(
                        TRAP_INVALID_SYSCALL,
                        format!("{} is only available to the Shell profile", syscall.name()),
                    ));
                }
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let r = expect_int(args, 2)? as i32;
                let border_color = self.get_color(expect_int(args, 3)?)?;
                let fill_color = self.get_color(expect_int(args, 4)?)?;
                self.gfxui_commands.push(GfxUiCommand::DrawDisc {
                    x,
                    y,
                    radius: r,
                    border_color,
                    fill_color,
                });
                Ok(())
            }
            Syscall::GfxDrawSquare => {
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let w = expect_int(args, 2)? as i32;
                let h = expect_int(args, 3)? as i32;
                let border_color = self.get_color(expect_int(args, 4)?)?;
                let fill_color = self.get_color(expect_int(args, 5)?)?;
                self.gfx2d_commands.push(Gfx2dCommand::DrawSquare {
                    rect: Rect { x, y, w, h },
                    border_color,
                    fill_color,
                });
                Ok(())
            }
            Syscall::GfxUiDrawSquare => {
                if self.current_cartridge_app_mode != AppMode::Shell {
                    return Err(VmFault::Trap(
                        TRAP_INVALID_SYSCALL,
                        format!("{} is only available to the Shell profile", syscall.name()),
                    ));
                }
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let w = expect_int(args, 2)? as i32;
                let h = expect_int(args, 3)? as i32;
                let border_color = self.get_color(expect_int(args, 4)?)?;
                let fill_color = self.get_color(expect_int(args, 5)?)?;
                self.gfxui_commands.push(GfxUiCommand::DrawSquare {
                    rect: Rect { x, y, w, h },
                    border_color,
                    fill_color,
                });
                Ok(())
            }
            Syscall::GfxDrawText => {
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let msg = expect_string(args, 2, "message")?;
                let color = self.get_color(expect_int(args, 3)?)?;
                self.gfx2d_commands.push(Gfx2dCommand::DrawText { x, y, text: msg.clone(), color });
                Ok(())
            }
            Syscall::GfxUiDrawText => {
                if self.current_cartridge_app_mode != AppMode::Shell {
                    return Err(VmFault::Trap(
                        TRAP_INVALID_SYSCALL,
                        format!("{} is only available to the Shell profile", syscall.name()),
                    ));
                }
                let x = expect_int(args, 0)? as i32;
                let y = expect_int(args, 1)? as i32;
                let msg = expect_string(args, 2, "message")?;
                let color = self.get_color(expect_int(args, 3)?)?;
                self.gfxui_commands.push(GfxUiCommand::DrawText { x, y, text: msg.clone(), color });
                Ok(())
            }
            Syscall::ComposerReserveTilemap => {
                let layer = expect_int(args, 0)?;
                let slot = expect_int(args, 1)?;
                let x = expect_int(args, 2)?;
                let y = expect_int(args, 3)?;
                let result = match (
                    usize::try_from(layer),
                    usize::try_from(slot),
                    i32::try_from(x),
                    i32::try_from(y),
                ) {
                    (Ok(layer), Ok(slot), Ok(x), Ok(y)) => catch_unwind(AssertUnwindSafe(|| {
                        platform.game2d_frame_composer().reserve_tilemap(layer, slot, x, y)
                    }))
                    .map_err(Self::panic_payload_to_string)
                    .and_then(|result| result.map_err(|status| format!("{status:?}"))),
                    _ => Err("invalid layer, slot or origin".to_string()),
                };
                match result {
                    Ok(id) => {
                        ret.push_int(id as i64);
                        Ok(())
                    }
                    Err(reason) => {
                        self.log_tilemap_failure("reserve", layer, slot, &reason);
                        Err(VmFault::Trap(
                            TRAP_OOB,
                            format!("tilemap reserve layer {layer} slot {slot}: {reason}"),
                        ))
                    }
                }
            }
            Syscall::ComposerEnableTilemap
            | Syscall::ComposerDisableTilemap
            | Syscall::ComposerReleaseTilemap => {
                let id = expect_int(args, 0)?;
                let status = match u64::try_from(id) {
                    Ok(id) if syscall == Syscall::ComposerReleaseTilemap => {
                        platform.game2d_frame_composer().release_tilemap(id)
                    }
                    Ok(id) => platform
                        .game2d_frame_composer()
                        .set_tilemap_enabled(id, syscall == Syscall::ComposerEnableTilemap),
                    Err(_) => ComposerOpStatus::TilemapBindingInvalid,
                };
                if status != ComposerOpStatus::Ok {
                    self.log_tilemap_failure(syscall.name(), id, -1, &format!("{status:?}"));
                }
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::ComposerSetCamera => {
                let x = Self::int_arg_to_i32_trap(expect_int(args, 0)?, "camera x")?;
                let y = Self::int_arg_to_i32_trap(expect_int(args, 1)?, "camera y")?;
                platform.game2d_frame_composer().set_camera(x, y);
                Ok(())
            }
            Syscall::ComposerSetBackground => {
                let color = self.get_color(expect_int(args, 0)?)?;
                platform.game2d_frame_composer().set_background(color);
                Ok(())
            }
            Syscall::ComposerEmitHudGlyph => {
                let bank = expect_int(args, 0)?;
                let glyph = expect_int(args, 1)?;
                let palette = expect_int(args, 2)?;
                let x = expect_int(args, 3)?;
                let y = expect_int(args, 4)?;
                let status =
                    platform.game2d_frame_composer().emit_hud_glyph(bank, glyph, palette, x, y);
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::ComposerEmitWorldSprite | Syscall::ComposerEmitScreenSprite => {
                let space = if syscall == Syscall::ComposerEmitWorldSprite {
                    CoordinateSpace::World
                } else {
                    CoordinateSpace::Screen
                };
                Self::emit_sprite_args(platform, args, space, ret)
            }
            Syscall::SceneRendererEmit => {
                let reference = match args.first() {
                    Some(Value::NativeRef(reference)) => *reference,
                    _ => {
                        return Err(VmFault::Trap(
                            TRAP_TYPE,
                            "expected native renderer reference".into(),
                        ));
                    }
                };
                let state = self.scene_arena.renderer_state_native(reference).map_err(|_| {
                    VmFault::Trap(
                        prometeu_bytecode::TRAP_INVALID_HANDLE,
                        "invalid renderer reference".into(),
                    )
                })?;
                let values = args
                    .get(1..6)
                    .ok_or_else(|| VmFault::Trap(TRAP_TYPE, "missing renderer arguments".into()))?;
                let sprite_args = [
                    values[0].clone(),
                    values[1].clone(),
                    values[2].clone(),
                    values[3].clone(),
                    Value::Int32(state.layer),
                    values[4].clone(),
                    Value::Boolean(false),
                    Value::Boolean(false),
                    Value::Int32(state.priority),
                ];
                Self::emit_sprite_args(platform, &sprite_args, CoordinateSpace::World, ret)
            }
            Syscall::AudioPlaySample => {
                let sample_id_raw = expect_int(args, 0)?;
                let voice_id_raw = expect_int(args, 1)?;
                let volume_raw = expect_int(args, 2)?;
                let pan_raw = expect_int(args, 3)?;
                let pitch = expect_number(args, 4, "pitch")?;

                if !(0..8).contains(&voice_id_raw) {
                    ret.push_int(AudioOpStatus::VoiceInvalid as i64);
                    return Ok(());
                }

                if sample_id_raw < 0
                    || sample_id_raw > u16::MAX as i64
                    || !(0..=255).contains(&volume_raw)
                    || !(0..=255).contains(&pan_raw)
                    || !pitch.is_finite()
                    || pitch <= 0.0
                {
                    ret.push_int(AudioOpStatus::ArgRangeInvalid as i64);
                    return Ok(());
                }

                let status = platform.audio_mut().play(
                    0,
                    sample_id_raw as u16,
                    voice_id_raw as usize,
                    volume_raw as u8,
                    pan_raw as u8,
                    pitch,
                    0,
                    prometeu_hal::LoopMode::Off,
                );
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::AudioPlay => {
                let bank_id_raw = expect_int(args, 0)?;
                let sample_id_raw = expect_int(args, 1)?;
                let voice_id_raw = expect_int(args, 2)?;
                let volume_raw = expect_int(args, 3)?;
                let pan_raw = expect_int(args, 4)?;
                let pitch = expect_number(args, 5, "pitch")?;
                let loop_raw = expect_int(args, 6)?;
                let loop_mode = if loop_raw == 0 {
                    prometeu_hal::LoopMode::Off
                } else {
                    prometeu_hal::LoopMode::On
                };

                if !(0..8).contains(&voice_id_raw) {
                    ret.push_int(AudioOpStatus::VoiceInvalid as i64);
                    return Ok(());
                }

                if !(0..16).contains(&bank_id_raw) {
                    ret.push_int(AudioOpStatus::BankInvalid as i64);
                    return Ok(());
                }
                let bank_id = bank_id_raw as u8;
                if sample_id_raw < 0
                    || sample_id_raw > u16::MAX as i64
                    || !(0..=255).contains(&volume_raw)
                    || !(0..=255).contains(&pan_raw)
                    || !pitch.is_finite()
                    || pitch <= 0.0
                    || !(0..=1).contains(&loop_raw)
                {
                    ret.push_int(AudioOpStatus::ArgRangeInvalid as i64);
                    return Ok(());
                }

                let status = platform.audio_mut().play(
                    bank_id,
                    sample_id_raw as u16,
                    voice_id_raw as usize,
                    volume_raw as u8,
                    pan_raw as u8,
                    pitch,
                    0,
                    loop_mode,
                );
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::AudioStop
            | Syscall::AudioSetVolume
            | Syscall::AudioSetPan
            | Syscall::AudioSetPitch => {
                let voice = expect_int(args, 0)?;
                // Decode all types before reporting operational validation failures.
                let value = match syscall {
                    Syscall::AudioSetVolume | Syscall::AudioSetPan => expect_int(args, 1)?,
                    _ => 0,
                };
                let pitch = if syscall == Syscall::AudioSetPitch {
                    expect_number(args, 1, "pitch")?
                } else {
                    1.0
                };
                let status = if !(0..8).contains(&voice) {
                    AudioOpStatus::VoiceInvalid
                } else if !(0..=255).contains(&value) || !pitch.is_finite() || pitch <= 0.0 {
                    AudioOpStatus::ArgRangeInvalid
                } else {
                    let audio = platform.audio_mut();
                    match syscall {
                        Syscall::AudioStop => audio.stop(voice as usize),
                        Syscall::AudioSetVolume => audio.set_volume(voice as usize, value as u8),
                        Syscall::AudioSetPan => audio.set_pan(voice as usize, value as u8),
                        Syscall::AudioSetPitch => audio.set_pitch(voice as usize, pitch),
                        _ => unreachable!(),
                    }
                };
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::MusicPlay
            | Syscall::MusicStop
            | Syscall::MusicPause
            | Syscall::MusicResume
            | Syscall::MusicSetVolume
            | Syscall::MusicFadeTo
            | Syscall::MusicCrossfade
            | Syscall::AudioSetBusVolume
            | Syscall::AudioSetEffect
            | Syscall::AudioSetSend
            | Syscall::AudioUnloadBank
            | Syscall::AudioSetGroupVolume => {
                macro_rules! uint {
                    ($i:expr, $max:expr) => {{
                        let n = expect_int(args, $i)?;
                        if !(0..=$max).contains(&n) {
                            ret.push_int(AudioOpStatus::ArgRangeInvalid as i64);
                            return Ok(());
                        }
                        n as u32
                    }};
                }
                let status = match syscall {
                    Syscall::MusicPlay => {
                        let group = uint!(0, 1);
                        let bank = uint!(1, 15);
                        let looping = uint!(2, 1);
                        platform.audio_mut().music_play(group as usize, bank as usize, looping != 0)
                    }
                    Syscall::AudioUnloadBank => {
                        let music = uint!(0, 1);
                        let slot = uint!(1, 15);
                        let result = platform.assets().unload_audio(music != 0, slot as usize);
                        ret.push_int(if result == AssetOpStatus::Ok {
                            AudioOpStatus::Ok
                        } else {
                            AudioOpStatus::BankInvalid
                        } as i64);
                        return Ok(());
                    }
                    _ => {
                        let control = match syscall {
                            Syscall::MusicStop => {
                                AudioControl::MusicStop { group: uint!(0, 1) as usize }
                            }
                            Syscall::MusicPause | Syscall::MusicResume => {
                                AudioControl::MusicPause {
                                    group: uint!(0, 1) as usize,
                                    paused: syscall == Syscall::MusicPause,
                                }
                            }
                            Syscall::MusicSetVolume => AudioControl::MusicVolume {
                                group: uint!(0, 1) as usize,
                                gain: uint!(1, 255) as u8,
                            },
                            Syscall::MusicFadeTo => {
                                let group = uint!(0, 1) as usize;
                                let gain = uint!(1, 255) as u8;
                                let ms = uint!(2, (u32::MAX / 48) as i64);
                                let curve = uint!(3, 1);
                                AudioControl::MusicFade {
                                    group,
                                    gain,
                                    frames: ms * 48,
                                    smooth: curve != 0,
                                }
                            }
                            Syscall::MusicCrossfade => {
                                let source = uint!(0, 1) as usize;
                                let target = uint!(1, 1) as usize;
                                let ms = uint!(2, (u32::MAX / 48) as i64);
                                let curve = uint!(3, 1);
                                AudioControl::Crossfade {
                                    source,
                                    target,
                                    frames: ms * 48,
                                    smooth: curve != 0,
                                }
                            }
                            Syscall::AudioSetGroupVolume => AudioControl::GroupVolume {
                                group: uint!(0, 2) as usize,
                                gain: uint!(1, 255) as u8,
                            },
                            Syscall::AudioSetBusVolume => AudioControl::BusVolume {
                                bus: uint!(0, 2) as usize,
                                gain: uint!(1, 255) as u8,
                            },
                            Syscall::AudioSetSend => AudioControl::SfxSend {
                                voice: uint!(0, 7) as usize,
                                gain: uint!(1, 255) as u8,
                            },
                            Syscall::AudioSetEffect => AudioControl::Effect {
                                group: uint!(0, 2) as usize,
                                cutoff_hz: uint!(1, 24_000),
                                delay_frames: uint!(2, 2000) * 48,
                                feedback: expect_number(args, 3, "feedback")? as f32,
                                wet: expect_number(args, 4, "wet")? as f32,
                                dry: expect_number(args, 5, "dry")? as f32,
                            },
                            _ => unreachable!(),
                        };
                        platform.audio_mut().control(control)
                    }
                };
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::FsOpen => {
                let path = expect_string(args, 0, "path")?;
                if *self.fs_state != FsState::Mounted {
                    ret.push_int(-1);
                    return Ok(());
                }
                let handle = *self.next_handle;
                self.open_files.insert(handle, path);
                *self.next_handle += 1;
                ret.push_int(handle as i64);
                Ok(())
            }
            Syscall::FsRead => {
                let handle = expect_int(args, 0)? as u32;
                let path = self
                    .open_files
                    .get(&handle)
                    .ok_or_else(|| VmFault::Panic("Invalid handle".into()))?
                    .clone();
                match self.fs.read_file(&path) {
                    Ok(data) => ret.push_utf8_lossy(&data)?,
                    Err(_) => ret.push_null(),
                }
                Ok(())
            }
            Syscall::FsWrite => {
                let handle = expect_int(args, 0)? as u32;
                let content = expect_string(args, 1, "content")?.into_bytes();
                let path = self
                    .open_files
                    .get(&handle)
                    .ok_or_else(|| VmFault::Panic("Invalid handle".into()))?
                    .clone();
                match self.fs.write_file(&path, &content) {
                    Ok(_) => ret.push_bool(true),
                    Err(_) => ret.push_bool(false),
                }
                Ok(())
            }
            Syscall::FsClose => {
                self.open_files.remove(&(expect_int(args, 0)? as u32));
                Ok(())
            }
            Syscall::FsListDir => {
                let path = expect_string(args, 0, "path")?;
                match self.fs.list_dir(&path) {
                    Ok(entries) => {
                        ret.push_joined(entries.iter().map(|entry| entry.name.as_str()), ";")?;
                    }
                    Err(_) => ret.push_null(),
                }
                Ok(())
            }
            Syscall::FsExists => {
                ret.push_bool(self.fs.exists(&expect_string(args, 0, "path")?));
                Ok(())
            }
            Syscall::FsDelete => {
                match self.fs.delete(&expect_string(args, 0, "path")?) {
                    Ok(_) => ret.push_bool(true),
                    Err(_) => ret.push_bool(false),
                }
                Ok(())
            }
            Syscall::MemBootstrap
            | Syscall::MemSlotCount
            | Syscall::MemSlotStat
            | Syscall::MemSlotRead
            | Syscall::MemSlotWrite
            | Syscall::MemSlotCommit
            | Syscall::MemSlotClear
            | Syscall::MemQuery
            | Syscall::MemRelease
            | Syscall::MemInfo
            | Syscall::MemMetadata
            | Syscall::MemPresentation
            | Syscall::MemDiagnostic
            | Syscall::MemPublishPresentation => {
                let timestamp = platform.wall_clock().utc_unix_seconds();
                let app_id = self.current_app_id;
                let game_profile = self.current_cartridge_app_mode == AppMode::Game;
                self.memcard.guest(syscall, args, ret, app_id, timestamp, game_profile)
            }
            Syscall::LogWrite | Syscall::LogWriteTag => {
                if !self.log_attempt(true) {
                    return Ok(());
                }
                let (tag, index) = if syscall == Syscall::LogWriteTag {
                    (expect_int(args, 1)? as u16, 2)
                } else {
                    (0, 1)
                };
                let Some(Value::String(message)) = args.get(index) else {
                    return Err(VmFault::Trap(TRAP_TYPE, "Expected string message".into()));
                };
                self.syscall_log_write(expect_int(args, 0)?, tag, message)
            }
            Syscall::LogEmit => {
                let admitted = self.syscall_log_emit(args, ret);
                ret.push_bool(admitted);
                Ok(())
            }
            Syscall::LogEnabled => {
                let enabled = expect_int(args, 0)
                    .ok()
                    .and_then(LogLevel::from_guest)
                    .is_some_and(|level| self.log_service.enabled(level));
                ret.push_bool(enabled);
                Ok(())
            }
            Syscall::LogEncodeField => super::log_encode::encode_field(args, ret),
            Syscall::LogEncodeEvent => super::log_encode::encode_event(args, ret),
            Syscall::AssetLoad | Syscall::AssetAcquire => {
                let raw_asset_id = expect_int(args, 0)?;
                let asset_id = AssetId::try_from(raw_asset_id).map_err(|_| {
                    VmFault::Trap(TRAP_TYPE, format!("asset_id out of i32 range: {}", raw_asset_id))
                })?;
                let slot_index = expect_int(args, 1)? as usize;

                let result = if syscall == Syscall::AssetAcquire {
                    platform.assets().acquire(asset_id, slot_index)
                } else {
                    platform.assets().load(asset_id, slot_index)
                };
                match result {
                    Ok(handle) => {
                        ret.push_int(AssetOpStatus::Ok as i64);
                        ret.push_int(handle as i64);
                        Ok(())
                    }
                    Err(status) => {
                        ret.push_int(status as i64);
                        ret.push_int(0);
                        Ok(())
                    }
                }
            }
            Syscall::AssetLeaseStatus => {
                let position = AssetLeaseId::try_from(expect_int(args, 0)?).map_or_else(
                    |_| AssetBacklogPosition::unknown_handle(),
                    |lease| platform.assets().lease_status(lease),
                );
                ret.push_int(position.status as i64);
                ret.push_int(position.state as i64);
                ret.push_int(position.position as i64);
                ret.push_int(position.progress as i64);
                Ok(())
            }
            Syscall::AssetLeaseCommit | Syscall::AssetRelease => {
                let lease = AssetLeaseId::try_from(expect_int(args, 0)?);
                let assets = platform.assets();
                let status = if syscall == Syscall::AssetLeaseCommit {
                    lease.map_or(AssetOpStatus::UnknownHandle, |lease| assets.lease_commit(lease))
                } else {
                    lease.map_or(AssetOpStatus::Ok, |lease| assets.release_lease(lease))
                };
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::AssetStatus => {
                ret.push_int(platform.assets().status(expect_int(args, 0)? as u32) as i64);
                Ok(())
            }
            Syscall::AssetCommit => {
                let status = platform.assets().commit(expect_int(args, 0)? as u32);
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::AssetCancel => {
                let status = platform.assets().cancel(expect_int(args, 0)? as u32);
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::AssetBacklogInfo => {
                let info = platform.assets().backlog_info();
                ret.push_int(info.status as i64);
                ret.push_int(info.pending_count as i64);
                ret.push_int(info.active_handle as i64);
                ret.push_int(info.active_asset_id.unwrap_or(0) as i64);
                ret.push_int(info.active_bank_type.map(|bank| bank as i64).unwrap_or(0));
                ret.push_int(info.active_slot.map(|slot| slot as i64).unwrap_or(0));
                ret.push_int(info.active_progress as i64);
                Ok(())
            }
            Syscall::AssetBacklogPosition => {
                let position = platform.assets().backlog_position(expect_int(args, 0)? as u32);
                ret.push_int(position.status as i64);
                ret.push_int(position.state as i64);
                ret.push_int(position.position as i64);
                ret.push_int(position.progress as i64);
                Ok(())
            }
            Syscall::AssetBacklogMove => {
                let new_position = expect_non_negative_usize(args, 1, "new_position")?;
                let status =
                    platform.assets().backlog_move(expect_int(args, 0)? as u32, new_position);
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::AssetBacklogPromote => {
                let status = platform.assets().backlog_promote(expect_int(args, 0)? as u32);
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::AssetBacklogDemote => {
                let status = platform.assets().backlog_demote(expect_int(args, 0)? as u32);
                ret.push_int(status as i64);
                Ok(())
            }
            Syscall::AssetTargetStatus => {
                let bank_type = match expect_int(args, 0)? {
                    0 => BankType::GLYPH,
                    1 => BankType::SOUNDS,
                    2 => BankType::TILEMAP,
                    3 => BankType::MUSIC,
                    other => {
                        return Err(VmFault::Trap(
                            TRAP_TYPE,
                            format!("Invalid asset bank type: {}", other),
                        ));
                    }
                };
                let slot = expect_non_negative_usize(args, 1, "slot")?;
                let target = platform.assets().target_status(bank_type, slot);
                ret.push_int(target.status as i64);
                ret.push_int(target.asset_id.unwrap_or(0) as i64);
                ret.push_int(target.handle as i64);
                ret.push_int(target.state as i64);
                ret.push_int(target.position as i64);
                ret.push_int(target.progress as i64);
                Ok(())
            }
            Syscall::BankInfo => {
                let asset_type = match expect_int(args, 0)? as u32 {
                    0 => BankType::GLYPH,
                    1 => BankType::SOUNDS,
                    2 => BankType::TILEMAP,
                    3 => BankType::MUSIC,
                    _ => return Err(VmFault::Trap(TRAP_TYPE, "Invalid asset type".to_string())),
                };
                let telemetry = platform
                    .assets()
                    .bank_telemetry()
                    .into_iter()
                    .find(|entry| entry.bank_type == asset_type)
                    .unwrap_or(prometeu_hal::asset::BankTelemetry {
                        bank_type: asset_type,
                        used_slots: 0,
                        total_slots: 0,
                    });
                ret.push_int(telemetry.used_slots as i64);
                ret.push_int(telemetry.total_slots as i64);
                Ok(())
            }
        }
    }
}

fn expect_string(args: &[Value], index: usize, field: &str) -> Result<String, VmFault> {
    match args.get(index).ok_or_else(|| VmFault::Trap(TRAP_TYPE, format!("Missing {}", field)))? {
        Value::String(value) => Ok(value.to_string()),
        _ => Err(VmFault::Trap(TRAP_TYPE, format!("Expected string {}", field))),
    }
}

fn expect_number(args: &[Value], index: usize, field: &str) -> Result<f64, VmFault> {
    match args.get(index).ok_or_else(|| VmFault::Trap(TRAP_TYPE, format!("Missing {}", field)))? {
        Value::Float(f) => Ok(*f),
        Value::Int32(i) => Ok(*i as f64),
        Value::Int64(i) => Ok(*i as f64),
        _ => Err(VmFault::Trap(TRAP_TYPE, format!("Expected number for {}", field))),
    }
}

fn expect_non_negative_usize(args: &[Value], index: usize, field: &str) -> Result<usize, VmFault> {
    let val = expect_int(args, index)?;
    if val < 0 {
        return Err(VmFault::Trap(TRAP_OOB, format!("{} must be non-negative", field)));
    }
    Ok(val as usize)
}

#[cfg(test)]
mod log_tests {
    use super::*;
    use prometeu_drivers::TestPlatform;
    use prometeu_hal::InputSignals;
    use prometeu_hal::host_return::GuestStringAllocator;

    struct NoStrings;

    impl GuestStringAllocator for NoStrings {
        fn byte_limit(&self) -> u64 {
            0
        }
        fn build(
            &mut self,
            _: usize,
            _: &mut dyn FnMut(&mut dyn std::fmt::Write) -> std::fmt::Result,
        ) -> Result<Arc<str>, VmFault> {
            unreachable!("emit does not return guest strings")
        }
    }

    #[test]
    fn camera_selection_returns_entity_and_rejects_stale_scene_reference() {
        let mut runtime = VirtualMachineRuntime::new(None);
        runtime.current_cartridge_app_mode = AppMode::Game;
        let arena = runtime.scene_arena.open_native().unwrap();
        let owner = runtime.scene_arena.create_entity_native(arena, 0, None, [2.0, 3.0]).unwrap();
        let mut logs = LogService::new(4096);
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut files = HashMap::new();
        let mut next = 1;
        let mut host = VmRuntimeHost {
            runtime: &mut runtime,
            log_service: &mut logs,
            fs: &mut fs,
            fs_state: &mut fs_state,
            memcard: &mut memcard,
            open_files: &mut files,
            next_handle: &mut next,
        };
        let mut platform = TestPlatform::new();
        let mut context = HostContext::new(Some(&mut platform));
        let mut strings = NoStrings;
        let mut stack = Vec::with_capacity(2);
        let mut result = HostReturn::new(&mut stack, 2, &mut strings);
        host.syscall(
            Syscall::CameraRegister as u32,
            &[
                Value::NativeRef(owner),
                Value::Int32(5),
                Value::String(Arc::from("room")),
                Value::String(Arc::from("camera")),
                Value::Int32(1),
            ],
            &mut result,
            &mut context,
        )
        .unwrap();
        assert_eq!(stack.len(), 2);
        stack.clear();
        let mut result = HostReturn::new(&mut stack, 2, &mut strings);
        host.syscall(Syscall::CameraSelected as u32, &[], &mut result, &mut context).unwrap();
        assert!(stack.contains(&Value::NativeRef(owner)));
        assert_eq!(platform.local_hardware().frame_composer.camera(), (0, 0));
        let mut context = HostContext::new(Some(&mut platform));
        host.runtime.scene_arena.close_native(arena).unwrap();
        stack.clear();
        let mut result = HostReturn::new(&mut stack, 2, &mut strings);
        host.syscall(Syscall::CameraSelected as u32, &[], &mut result, &mut context).unwrap();
        assert!(stack.contains(&Value::Int32(2)));
        assert!(stack.contains(&Value::Null));
        stack.clear();
        let mut result = HostReturn::new(&mut stack, 2, &mut strings);
        host.syscall(
            Syscall::CameraRegister as u32,
            &[
                Value::NativeRef(owner),
                Value::Int32(5),
                Value::String(Arc::from("room")),
                Value::String(Arc::from("camera")),
                Value::Int32(1),
            ],
            &mut result,
            &mut context,
        )
        .unwrap();
        assert!(stack.contains(&Value::Int32(1)));
        assert_eq!(host.log_service.get_recent(1)[0].body.name(), "camera.register_failed");
    }

    #[test]
    fn resident_binding_shares_renderer_state() {
        let mut runtime = VirtualMachineRuntime::new(None);
        runtime.current_cartridge_app_mode = AppMode::Game;
        let arena = runtime.scene_arena.open_native().unwrap();
        let owner = runtime.scene_arena.create_entity_native(arena, 0, None, [1.0, 2.0]).unwrap();
        let sprite = scene_arena::Sprite {
            glyph: 0,
            palette: 0,
            bank: 0,
            layer: 1,
            priority: 2,
            pivot: [0.0; 2],
            offset: [0.0; 2],
            flip_x: false,
            flip_y: false,
        };
        let state =
            scene_arena::RendererState { pivot: [0.0; 2], offset: [0.0; 2], layer: 1, priority: 2 };
        let renderer = runtime.scene_arena.create_renderer_native(owner, state).unwrap();
        runtime.scene_arena.set_sprite_native(renderer, Some(sprite)).unwrap();
        let mut logs = LogService::new(4096);
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut open_files = HashMap::new();
        let mut next_handle = 1;
        let host = VmRuntimeHost {
            runtime: &mut runtime,
            log_service: &mut logs,
            fs: &mut fs,
            fs_state: &mut fs_state,
            memcard: &mut memcard,
            open_files: &mut open_files,
            next_handle: &mut next_handle,
        };
        host.runtime.scene_arena.initialize_sprite_renderer(owner, renderer, 0, 0, 0).unwrap();
        host.runtime.scene_arena.entity_set_active(owner, true).unwrap();
        host.runtime
            .scene_arena
            .update_renderer_native(renderer, |state| state.offset = [3.0, 4.0])
            .unwrap();
        assert_eq!(
            host.runtime.scene_arena.read_sprite_native(renderer).unwrap().unwrap().offset,
            [3.0, 4.0]
        );
        let mut painted = None;
        host.runtime
            .scene_arena
            .resident_visit(arena, |_, sprite| {
                painted = Some(sprite.offset);
                Ok::<_, ()>(())
            })
            .unwrap()
            .unwrap();
        assert_eq!(painted, Some([3.0, 4.0]));
        let mut sprite = host.runtime.scene_arena.read_sprite_native(renderer).unwrap().unwrap();
        sprite.glyph = 7;
        sprite.palette = 3;
        sprite.bank = 2;
        host.runtime.scene_arena.set_sprite_native(renderer, Some(sprite)).unwrap();
        let mut ids = None;
        host.runtime
            .scene_arena
            .resident_visit(arena, |_, sprite| {
                ids = Some((sprite.glyph, sprite.palette, sprite.bank));
                Ok::<_, ()>(())
            })
            .unwrap()
            .unwrap();
        assert_eq!(ids, Some((7, 3, 2)));
        host.runtime.scene_arena.set_sprite_native(renderer, None).unwrap();
        assert!(host.runtime.scene_arena.renderer_resident_owned(renderer).unwrap());
        host.runtime.scene_arena.renderer_resident_remove(renderer).unwrap();
        assert!(host.runtime.scene_arena.renderer_resident_owned(renderer).unwrap());
        host.runtime.scene_arena.release_renderer_native(renderer).unwrap();
        assert!(host.runtime.scene_arena.read_sprite_native(renderer).is_err());
    }

    #[test]
    fn resident_paint_after_close_returns_invalid_status_without_emission() {
        let mut runtime = VirtualMachineRuntime::new(None);
        runtime.current_cartridge_app_mode = AppMode::Game;
        let arena = runtime.scene_arena.open_native().unwrap();
        runtime.scene_arena.close_native(arena).unwrap();
        let mut logs = LogService::new(4096);
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut open_files = HashMap::new();
        let mut next_handle = 1;
        let mut platform = TestPlatform::new();
        let mut stack = Vec::with_capacity(1);
        let mut strings = NoStrings;
        let mut ret = HostReturn::new(&mut stack, 1, &mut strings);
        let mut host = VmRuntimeHost {
            runtime: &mut runtime,
            log_service: &mut logs,
            fs: &mut fs,
            fs_state: &mut fs_state,
            memcard: &mut memcard,
            open_files: &mut open_files,
            next_handle: &mut next_handle,
        };
        host.syscall(
            Syscall::ScenePaint as u32,
            &[Value::NativeRef(arena)],
            &mut ret,
            &mut HostContext::new_platform(Some(&mut platform)),
        )
        .unwrap();
        assert_eq!(stack, vec![Value::Int32(1)]);
        assert_eq!(
            platform
                .game2d_frame_composer()
                .close_game2d_packet()
                .composer
                .sprite_metrics
                .submitted,
            0
        );
    }

    #[test]
    fn renderer_emit_with_no_return_space_has_no_composer_effect() {
        let mut runtime = VirtualMachineRuntime::new(None);
        runtime.current_cartridge_app_mode = AppMode::Game;
        let arena = runtime.scene_arena.open_native().unwrap();
        let owner = runtime.scene_arena.create_entity_native(arena, 0, None, [0.0; 2]).unwrap();
        let renderer = runtime
            .scene_arena
            .create_renderer_native(
                owner,
                scene_arena::RendererState {
                    pivot: [0.0; 2],
                    offset: [0.0; 2],
                    layer: 0,
                    priority: 0,
                },
            )
            .unwrap();
        let mut logs = LogService::new(4096);
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut open_files = HashMap::new();
        let mut next_handle = 1;
        let mut platform = TestPlatform::new();
        let before = platform.game2d_frame_composer().close_game2d_packet().composer.sprite_metrics;
        let mut stack = Vec::new();
        let mut strings = NoStrings;
        let mut ret = HostReturn::new(&mut stack, 0, &mut strings);
        let mut host = VmRuntimeHost {
            runtime: &mut runtime,
            log_service: &mut logs,
            fs: &mut fs,
            fs_state: &mut fs_state,
            memcard: &mut memcard,
            open_files: &mut open_files,
            next_handle: &mut next_handle,
        };
        let args = [
            Value::NativeRef(renderer),
            Value::Int32(0),
            Value::Int32(0),
            Value::Int32(0),
            Value::Int32(0),
            Value::Int32(0),
        ];
        let result = host.syscall(
            Syscall::SceneRendererEmit as u32,
            &args,
            &mut ret,
            &mut HostContext::new_platform(Some(&mut platform)),
        );
        assert!(matches!(result, Err(VmFault::Panic(_))));
        let after = platform.game2d_frame_composer().close_game2d_packet().composer.sprite_metrics;
        assert_eq!(before, after);
    }

    #[test]
    fn renderer_raw_float_transport_preserves_nonfinite_and_signed_zero() {
        let mut runtime = VirtualMachineRuntime::new(None);
        runtime.current_cartridge_app_mode = AppMode::Game;
        let arena = runtime.scene_arena.open_native().unwrap();
        let owner = runtime.scene_arena.create_entity_native(arena, 0, None, [0.0; 2]).unwrap();
        let renderer = runtime
            .scene_arena
            .create_renderer_native(
                owner,
                scene_arena::RendererState {
                    pivot: [0.0; 2],
                    offset: [0.0; 2],
                    layer: 0,
                    priority: 0,
                },
            )
            .unwrap();
        let mut logs = LogService::new(4096);
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut open_files = HashMap::new();
        let mut next_handle = 1;
        let mut strings = NoStrings;
        let mut stack = Vec::with_capacity(1);
        let mut ret = HostReturn::new(&mut stack, 1, &mut strings);
        let mut host = VmRuntimeHost {
            runtime: &mut runtime,
            log_service: &mut logs,
            fs: &mut fs,
            fs_state: &mut fs_state,
            memcard: &mut memcard,
            open_files: &mut open_files,
            next_handle: &mut next_handle,
        };
        let nan = f64::from_bits(0x7ff8_0000_0000_1234);
        let args = [Value::NativeRef(renderer), Value::Float(nan), Value::Float(-0.0)];
        host.syscall(
            Syscall::SceneRendererSetPivot as u32,
            &args,
            &mut ret,
            &mut HostContext::new(None),
        )
        .unwrap();
        assert_eq!(stack, vec![Value::Int32(0)]);
        let state = host.scene_arena.renderer_state_native(renderer).unwrap();
        assert_eq!(state.pivot[0].to_bits(), nan.to_bits());
        assert_eq!(state.pivot[1].to_bits(), (-0.0_f64).to_bits());
    }

    #[test]
    fn interleaved_apps_have_independent_frame_quota_and_one_native_sequence() {
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut logs = LogService::new(4096);
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut open_files = HashMap::new();
        let mut next_handle = 1;
        let mut platform = TestPlatform::new();
        let mut stack = Vec::new();
        let mut strings = NoStrings;
        let mut ret = HostReturn::new(&mut stack, 0, &mut strings);
        let mut host = VmRuntimeHost {
            runtime: &mut runtime,
            log_service: &mut logs,
            fs: &mut fs,
            fs_state: &mut fs_state,
            memcard: &mut memcard,
            open_files: &mut open_files,
            next_handle: &mut next_handle,
        };
        let args = [
            Value::Int32(2),
            Value::string(
                r#"{"name":"test.burst","category":"test","template":"burst","properties":{}}"#,
            ),
        ];
        let apps: [prometeu_hal::title_identity::AppId; 4] = [
            "00000000-0000-4000-8000-000000000029".parse().unwrap(),
            "00000000-0000-4000-8000-000000000034".parse().unwrap(),
            "00000000-0000-4000-8000-00000000003f".parse().unwrap(),
            "00000000-0000-4000-8000-00000000004a".parse().unwrap(),
        ];
        for frame in 0..3 {
            host.logical_frame_index = frame;
            host.begin_logical_frame(&InputSignals::default(), &mut platform);
            for attempt in 0..16 {
                for app_id in apps {
                    host.current_app_id = app_id;
                    assert_eq!(host.syscall_log_emit(&args, &mut ret), attempt < 10);
                }
            }
        }
        let events = logs.get_page(None, 4096);
        assert_eq!(events.len(), 120);
        assert_eq!(logs.health.quota, 72);
        assert_eq!(logs.health.rejected_payload, 0);
        for (index, event) in events.iter().enumerate() {
            assert_eq!(event.seq, index as u64);
            assert_eq!(event.frame, (index / 40) as u64);
            assert_eq!(event.source, LogSource::App { app_id: apps[index % 4] });
        }
    }

    #[test]
    fn structured_log_quota_admits_sustained_and_limits_bursts_per_frame() {
        let mut runtime = VirtualMachineRuntime::new(None);
        let mut logs = LogService::new(1_048_576);
        let mut fs = VirtualFS::new();
        let mut fs_state = FsState::Unmounted;
        let mut memcard = MemcardService::new();
        let mut open_files = HashMap::new();
        let mut next_handle = 1;
        let mut platform = TestPlatform::new();
        let mut stack = Vec::new();
        let mut strings = NoStrings;
        let mut ret = HostReturn::new(&mut stack, 0, &mut strings);
        let mut host = VmRuntimeHost {
            runtime: &mut runtime,
            log_service: &mut logs,
            fs: &mut fs,
            fs_state: &mut fs_state,
            memcard: &mut memcard,
            open_files: &mut open_files,
            next_handle: &mut next_handle,
        };
        let args = [
            Value::Int32(2),
            Value::string(
                r#"{"name":"test.quota","category":"test","template":"event","properties":{}}"#,
            ),
        ];
        let mut sustained = 0;
        let mut burst = 0;
        for frame in 0..90 {
            host.logical_frame_index = frame;
            host.begin_logical_frame(&InputSignals::default(), &mut platform);
            for _ in 0..if frame < 60 { 10 } else { 20 } {
                if host.syscall_log_emit(&args, &mut ret) {
                    if frame < 60 {
                        sustained += 1;
                    } else {
                        burst += 1;
                    }
                }
            }
        }
        assert_eq!((sustained, burst), (600, 300));
        assert_eq!(logs.health.quota, 300);
        assert_eq!(logs.health.rejected_payload, 0);
        let events = logs.get_page(None, 1_000);
        assert_eq!(events.len(), 900);
        assert!(events.iter().enumerate().all(|(i, event)| event.seq == i as u64));
    }
}
