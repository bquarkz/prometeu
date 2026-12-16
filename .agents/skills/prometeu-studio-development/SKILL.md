---
name: prometeu-studio-development
description: "Develop Prometeu Studio workspaces, inspectors, JavaFX interfaces, editor integrations, MCP, ACP or integrated play."
---

# prometeu-studio-development

Read [Studio overview](../../../studio/README.md), the relevant [Studio specifications](../../../docs/specs/studio/README.md), and applicable accepted decisions. Use the Gradle wrapper in `studio/` with JDK 25. [settings.gradle.kts](../../../studio/settings.gradle.kts) lists the included modules. Keep JavaFX dependencies in UI adapters, shared contracts in the neutral API, and blocking work off the UI thread.

## Scene lifecycle and object behaviours

A live `Scene` coordinates bank loading, assembly, initialization, update, blit and cleanup. Arena objects carry attached behaviours; the Arena dispatches eligible hooks and publishes object and behaviour activation. Keep game-specific actions in the appropriate object behaviour and UI actions in `GameObjectUI`/`BehaviourUI` when those are the affected abstractions.

For native Scene changes, use the [platform architecture](../../../docs/architecture/platform.md#scene-objects-and-native-state) to trace authored objects and generated bindings into the session-owned [SceneArenaStore](../../../runtime/crates/console/prometeu-system/src/services/vm_runtime/scene_arena.rs). `GameObject` and `SpriteRenderer` are guest wrappers over separately managed native entities and renderers; session lifecycle, release and stale references matter. Arena paints resident sprites through the native store, while arbitrary behaviour blits remain PBS callbacks and UI blits separately. Select tests across authoring, generated ROM and installed play as the change requires.

For a background color, attach a background behaviour to an Arena object. In Pong, `ArenaBackground` owns the RGB fields and calls `Composer.set_background` in its blit hook. The Play composition records scene selection and order. [Pong implementation](../../../studio/test-projects/pong/src/game/court.pbs)

For interface changes, find the equivalent existing control before choosing its layout and interactions. [GameObjectInspector](../../../studio/prometeu-studio-ui-javafx/src/main/java/p/studio/ui/javafx/arenas/GameObjectInspector.java) is the starting point for the Arena and UI behaviour inspector, where both editors build the header through `behaviourRow`. Follow its source navigation, removal and ordering controls. Follow the actual data model when behavior differs between object types.

For Code's Learn panel, start with [CodeDocumentationBrowser](../../../studio/prometeu-studio-ui-javafx/src/main/java/p/studio/ui/javafx/code/CodeDocumentationBrowser.java), [CodeIcon](../../../studio/prometeu-studio-ui-javafx/src/main/java/p/studio/ui/javafx/code/CodeIcon.java) and the [component styles](../../../studio/prometeu-studio-ui-javafx/src/main/resources/p/studio/ui/javafx/styles/components.css). For a selected row, pair `-studio-accent` with `-studio-on-accent`. Check the row while the list has focus and again after focus moves to the search field in both themes. [FoundationDesktopTest](../../../studio/prometeu-studio-ui-javafx/src/test/java/p/studio/ui/javafx/FoundationDesktopTest.java) covers Learn navigation and selection colors. Its Recentes check moves focus to the Learn button. For a defect reported on a click in the search field, reproduce that exact gesture before typing. Run its Learn cases from `studio/` with `./gradlew :prometeu-studio-ui-javafx:desktopTest --tests "*FoundationDesktopTest.documentation*"` in a desktop session. Choose relevant module, desktop, architecture or integration tests for the changed behavior. Distinguish automated visual evidence from human QA.
