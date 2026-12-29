use crate::syscalls::{Syscall, SyscallRegistryEntry, caps};

pub(crate) const ENTRIES: &[SyscallRegistryEntry] = &[
    SyscallRegistryEntry::builder(Syscall::CameraRegister, "camera_queue", "register")
        .args(5)
        .rets(2)
        .caps(caps::SCENE)
        .may_allocate(),
    SyscallRegistryEntry::builder(Syscall::CameraUnregister, "camera_queue", "unregister")
        .args(1)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::CameraSetPriority, "camera_queue", "set_priority")
        .args(2)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::CameraSelected, "camera_queue", "selected")
        .args(0)
        .rets(2)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneEntityActiveRequest,
        "scene_arena",
        "entity_active_request",
    )
    .args(2)
    .rets(1)
    .caps(caps::SCENE)
    .may_allocate(),
    SyscallRegistryEntry::builder(
        Syscall::SceneEntityActivePublish,
        "scene_arena",
        "entity_active_publish",
    )
    .args(1)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneEntityActiveAdmit,
        "scene_arena",
        "entity_active_admit",
    )
    .args(1)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneEntityActiveLocalRead,
        "scene_arena",
        "entity_active_local_read",
    )
    .args(1)
    .rets(2)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneEntityActiveEffectiveRead,
        "scene_arena",
        "entity_active_effective_read",
    )
    .args(1)
    .rets(2)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneEntityActiveRetiredRead,
        "scene_arena",
        "entity_active_retired_read",
    )
    .args(1)
    .rets(2)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneEntityBelongs, "scene_arena", "entity_belongs")
        .args(2)
        .rets(2)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneEntitySetActive,
        "scene_arena",
        "entity_set_active",
    )
    .args(2)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::ScenePaint, "scene_arena", "paint")
        .args(1)
        .rets(1)
        .caps(caps::SCENE | caps::COMPOSER),
    SyscallRegistryEntry::builder(Syscall::SceneEntityRetire, "scene_arena", "entity_retire")
        .args(1)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneRendererSetImage,
        "scene_arena",
        "renderer_set_image",
    )
    .args(4)
    .rets(1)
    .caps(caps::SCENE)
    .may_allocate(),
    SyscallRegistryEntry::builder(
        Syscall::SceneRendererSnapshot,
        "scene_arena",
        "renderer_set_enabled",
    )
    .args(2)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneRendererActiveRead,
        "scene_arena",
        "renderer_active_read",
    )
    .args(1)
    .rets(2)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneRendererActiveWrite,
        "scene_arena",
        "renderer_active_write",
    )
    .args(2)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneLoadingEpoch, "scene_arena", "loading_epoch")
        .args(0)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneEntityRelease, "scene_arena", "entity_release")
        .args(1)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneWorldPosition, "scene_arena", "world_position")
        .args(1)
        .rets(3)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneTransformRead, "scene_arena", "transform_read")
        .args(1)
        .rets(3)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneTransformWrite, "scene_arena", "transform_write")
        .args(3)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneRendererCreate, "scene_arena", "renderer_create")
        .args(10)
        .rets(2)
        .caps(caps::SCENE)
        .may_allocate(),
    SyscallRegistryEntry::builder(Syscall::SceneRendererRead, "scene_arena", "renderer_read")
        .args(1)
        .rets(7)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneRendererSetPivot,
        "scene_arena",
        "renderer_set_pivot",
    )
    .args(3)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneRendererSetOffset,
        "scene_arena",
        "renderer_set_offset",
    )
    .args(3)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneRendererSetLayer,
        "scene_arena",
        "renderer_set_layer",
    )
    .args(2)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(
        Syscall::SceneRendererSetPriority,
        "scene_arena",
        "renderer_set_priority",
    )
    .args(2)
    .rets(1)
    .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneRendererRelease, "scene_arena", "renderer_release")
        .args(1)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneRendererEmit, "scene_arena", "renderer_emit_world")
        .args(6)
        .rets(1)
        .caps(caps::SCENE | caps::COMPOSER),
    SyscallRegistryEntry::builder(Syscall::SceneBeginManaged, "scene_arena", "begin_managed")
        .rets(2)
        .caps(caps::SCENE)
        .may_allocate(),
    SyscallRegistryEntry::builder(Syscall::ScenePublishManaged, "scene_arena", "publish_managed")
        .args(1)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneCreateRoot, "scene_arena", "entity_create_root")
        .args(4)
        .rets(2)
        .caps(caps::SCENE)
        .may_allocate(),
    SyscallRegistryEntry::builder(Syscall::SceneOpen, "scene_arena", "open")
        .rets(2)
        .caps(caps::SCENE)
        .may_allocate(),
    SyscallRegistryEntry::builder(Syscall::SceneCreate, "scene_arena", "entity_create")
        .args(5)
        .rets(2)
        .caps(caps::SCENE)
        .may_allocate(),
    SyscallRegistryEntry::builder(Syscall::SceneSetPosition, "scene_arena", "position_set")
        .args(3)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneReadPosition, "scene_arena", "position_read")
        .args(1)
        .rets(3)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneSetSprite, "scene_arena", "sprite_set")
        .args(13)
        .rets(1)
        .caps(caps::SCENE)
        .may_allocate(),
    SyscallRegistryEntry::builder(Syscall::SceneReadSprite, "scene_arena", "sprite_read")
        .args(1)
        .rets(13)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneClose, "scene_arena", "close")
        .args(1)
        .rets(1)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneQuerySprites, "scene_arena", "query_sprites")
        .args(1)
        .rets(2)
        .caps(caps::SCENE)
        .may_allocate(),
    SyscallRegistryEntry::builder(Syscall::SceneCountSprites, "scene_arena", "count_sprites")
        .args(2)
        .rets(2)
        .caps(caps::SCENE),
    SyscallRegistryEntry::builder(Syscall::SceneReleaseResult, "scene_arena", "result_release")
        .args(1)
        .rets(1)
        .caps(caps::SCENE),
];
