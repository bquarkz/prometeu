package p.studio.compiler.services;

/** Generated project code references the same typed ROM definitions as a game behaviour. */
final class PbsScenePlayBootstrap {
    static String generate() {
        return """
                import { start_play, advance_play, play_stop_diagnostic, scenes, LifecycleDiagnostic, LifecycleStage } from @core:scene;
                import { PlayLifecycle } from @sdk:play_lifecycle;
                import { Log } from @sdk:log;
                import { scene_binder } from @core:scene/bindings;
                import { install_scene_bank_loader } from @core:scene/bank_loader;
                declare struct PlayReportedFailures(pub mut original: int, pub mut cleanup: int);
                declare global reportedFailures: PlayReportedFailures = new PlayReportedFailures(-1, -1);

                fn lifecycle_stage_name(stage: LifecycleStage) -> str {
                    if stage == LifecycleStage.Banks { return "Banks"; }
                    if stage == LifecycleStage.Validate { return "Validate"; }
                    if stage == LifecycleStage.Construct { return "Construct"; }
                    if stage == LifecycleStage.Link { return "Link"; }
                    if stage == LifecycleStage.Initialize { return "Initialize"; }
                    if stage == LifecycleStage.Prepare { return "Prepare"; }
                    return "Cleanup";
                }

                fn report_scene_failure(problem: LifecycleDiagnostic, cleanup: bool) {
                    if !Log.enabled(4) { return; }
                    let fields = new array<str>(7);
                    fields[0] = Log.int32_field("instance", problem.instance);
                    fields[1] = Log.int32_field("code", problem.code);
                    fields[2] = Log.text_field("stage", lifecycle_stage_name(problem.stage));
                    fields[3] = Log.text_field("scene", problem.definition);
                    fields[4] = Log.text_field("object", problem.objectId);
                    fields[5] = Log.text_field("behaviour", problem.behaviour);
                    fields[6] = Log.text_field("field", problem.field);
                    if cleanup {
                        let _emitted = Log.event(4, "scene.cleanup_failed", "scene",
                                  "Scene cleanup failed at {stage} (code {code})", 0, fields);
                    } else {
                        let _emitted = Log.event(4, "scene.prepare_failed", "scene",
                                  "Scene preparation failed at {stage} (code {code})", 0, fields);
                    }
                }

                fn report_bootstrap_failures() {
                    if let problem = scenes.bootstrap_diagnostic() {
                        if reportedFailures.original != problem.instance {
                            report_scene_failure(problem, false);
                            reportedFailures.original = problem.instance;
                        }
                    }
                    if let problem = scenes.bootstrap_cleanup_diagnostic() {
                        if reportedFailures.cleanup != problem.instance {
                            report_scene_failure(problem, true);
                            reportedFailures.cleanup = problem.instance;
                        }
                    }
                }

                [Init]
                fn init_scene_play() -> void {
                    install_scene_bank_loader();
                    let started = start_play(assets.generated.scenePlay, scene_binder());
                    if started != 0 {
                        if Log.enabled(4) {
                            let _emitted = Log.event(4, "scene.play_start_failed", "scene",
                                      "Play session already started (code {code})", 0, Log.int32_field("code", started));
                        }
                        return;
                    }
                }
                [Frame]
                fn frame_scene_play() -> void {
                    let stopping = PlayLifecycle.stop_requested();
                    advance_play();
                    report_bootstrap_failures();
                    if stopping {
                        if let failure = play_stop_diagnostic() {
                            if reportedFailures.cleanup != failure.instance {
                                report_scene_failure(failure, true);
                                reportedFailures.cleanup = failure.instance;
                            }
                        }
                    }
                }
                """;
    }

    static String generate(boolean nativeScene) {
        return (nativeScene ? "import { NativeScene } from @core:scene/native;\n" : "") + generate();
    }
}
