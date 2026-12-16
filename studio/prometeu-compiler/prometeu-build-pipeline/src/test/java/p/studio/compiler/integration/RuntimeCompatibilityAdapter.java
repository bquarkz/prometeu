package p.studio.compiler.integration;

import p.studio.compiler.backend.bytecode.BytecodeModule;

interface RuntimeCompatibilityAdapter {
    CompatibilityResult check(BytecodeModule module);
}
