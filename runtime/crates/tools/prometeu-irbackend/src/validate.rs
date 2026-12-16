use crate::wire::irbackend::{self as w, instruction, value};
use crate::{fail, AdmissionError, CONSTANTS, INTRINSICS};
use std::collections::{BTreeMap, BTreeSet};

type Result<T> = std::result::Result<T, AdmissionError>;
fn check(condition: bool, path: &str, message: &str) -> Result<()> {
    if condition {
        Ok(())
    } else {
        Err(fail("LOWER_IRVM_INVALID_EXECUTABLE_GRAPH", path, message))
    }
}
fn present<T: Copy>(value: Option<T>, path: &str) -> Result<T> {
    value.ok_or_else(|| fail("missing", path, "required value"))
}
fn id(value: Option<i32>, path: &str, absent_allowed: bool) -> Result<i32> {
    let v = present(value, path)?;
    check(v >= if absent_allowed { -1 } else { 0 }, path, "invalid id")?;
    Ok(v)
}
fn count(value: Option<u32>, path: &str) -> Result<u32> {
    let v = present(value, path)?;
    check(v <= i32::MAX as u32, path, "outside signed range")?;
    Ok(v)
}
fn optional_count(value: Option<u32>, path: &str) -> Result<()> {
    if value.is_some() {
        count(value, path)?;
    }
    Ok(())
}
fn global_metadata(g: &w::Global, path: &str) -> Result<()> {
    check(
        matches!(g.visibility.as_str(), "MODULE" | "PUBLIC")
            && matches!(g.hidden_kind.as_str(), "NONE" | "BOOT_GUARD")
            && g.hidden.is_some()
            && (g.hidden_kind != "BOOT_GUARD" || g.hidden == Some(true)),
        path,
        "invalid global metadata",
    )
}
fn span(
    value: &protobuf::MessageField<w::Span>,
    path: &str,
    required: bool,
    executable: bool,
) -> Result<()> {
    let Some(s) = value.as_ref() else {
        return check(!required, path, "missing span");
    };
    let f = present(s.file_id, path)?;
    let start = present(s.start, path)?;
    let end = present(s.end, path)?;
    if f == -1 {
        return check(start == 0 && end == 0, path, "invalid absent span");
    }
    check(
        f >= 0 && start >= 0 && end >= start && (!executable || end <= i32::MAX as i64),
        path,
        "invalid span",
    )
}
fn name(value: &str, path: &str) -> Result<()> {
    check(!value.trim().is_empty(), path, "blank name")
}
fn module(v: Option<i32>, b: &w::Backend, path: &str) -> Result<i32> {
    let id = id(v, path, true)?;
    if id >= 0 && !b.modules.is_empty() {
        check((id as usize) < b.modules.len(), path, "module outside pool")?;
    }
    Ok(id)
}
fn host(h: &w::HostCall, path: &str, executable: bool) -> Result<()> {
    name(&h.module, path)?;
    name(&h.name, path)?;
    check(
        present(h.version, path)? <= if executable { 65535 } else { i64::MAX as u64 },
        path,
        "host version outside supported range",
    )?;
    count(h.arg_slots, path)?;
    count(h.ret_slots, path)?;
    Ok(())
}
fn facts(object: &w::ValueObject, path: &str) -> Result<()> {
    let mut keys = BTreeSet::new();
    for entry in &object.entries {
        let key = entry.key.as_ref().ok_or_else(|| fail("missing", path, "fact key"))?;
        check(keys.insert(key), path, "duplicate fact key")?;
        let v = entry.value.as_ref().ok_or_else(|| fail("missing", path, "fact value"))?;
        match v.kind.as_ref().ok_or_else(|| fail("missing", path, "fact kind"))? {
            value::Kind::NullValue(v) => check(*v, path, "invalid null marker")?,
            value::Kind::ByteValue(v) => {
                check(i8::try_from(*v).is_ok(), path, "byte out of range")?
            }
            value::Kind::ShortValue(v) => {
                check(i16::try_from(*v).is_ok(), path, "short out of range")?
            }
            value::Kind::BigInteger(v) => check(!v.is_empty(), path, "empty integer")?,
            value::Kind::BigDecimal(v) => {
                check(!v.unscaled.is_empty() && v.scale.is_some(), path, "invalid decimal")?
            }
            value::Kind::List(v) => {
                for item in &v.values {
                    let e = w::ObjectEntry {
                        key: Some("item".into()),
                        value: protobuf::MessageField::some(item.clone()),
                        ..Default::default()
                    };
                    facts(&w::ValueObject { entries: vec![e], ..Default::default() }, path)?;
                }
            }
            value::Kind::Object(v) => facts(v, path)?,
            value::Kind::Boolean(_)
            | value::Kind::StringValue(_)
            | value::Kind::IntValue(_)
            | value::Kind::LongValue(_)
            | value::Kind::FloatBits(_)
            | value::Kind::DoubleBits(_) => {}
        }
    }
    Ok(())
}
fn reserved(r: &w::ReservedMetadata) -> Result<()> {
    for h in &r.host_bindings {
        let p = "backend.reserved_metadata.host_bindings";

        present(h.version, p)?;
        count(h.ret_slots, p)?;
        optional_count(h.asset_param, p)?;
        present(h.capability_declared, p)?;
        span(&h.span, p, true, false)?;
    }
    for t in &r.builtin_types {
        let p = "backend.reserved_metadata.builtin_types";

        present(t.version, p)?;
        span(&t.span, p, true, false)?;
        for f in &t.fields {
            present(f.slot_start, p)?;
            span(&f.span, p, true, false)?;
        }
        for i in &t.intrinsics {
            present(i.version, p)?;
            count(i.arg_slots, p)?;
            count(i.ret_slots, p)?;
            span(&i.span, p, true, false)?;
        }
    }
    for c in &r.builtin_constants {
        let p = "backend.reserved_metadata.builtin_constants";

        present(c.version, p)?;
        span(&c.span, p, true, false)?;
    }
    Ok(())
}
pub(crate) fn graph(b: &w::Backend) -> Result<()> {
    let root = "backend";
    let entry = id(b.entry_module_id, root, false)?;
    name(&b.entry_callable_name, root)?;
    check(!b.functions.is_empty(), root, "no executable functions")?;
    for m in &b.modules {
        name(&m.project, "backend.modules")?;
    }
    for c in &b.callables {
        module(c.module_id, b, "backend.callables")?;
        name(&c.name, "backend.callables")?;
        count(c.arity, "backend.callables")?;
    }
    for i in &b.intrinsics {
        name(&i.name, "backend.intrinsics")?;
        check(
            present(i.version, "backend.intrinsics")? <= i64::MAX as u64,
            "backend.intrinsics",
            "version range",
        )?;
    }
    let mut slots = BTreeSet::new();
    for (index, g) in b.globals.iter().enumerate() {
        let p = format!("backend.globals[{index}]");
        let p = p.as_str();
        id(g.file_id, p, true)?;
        module(g.module_id, b, p)?;
        let slot = count(g.slot, p)?;
        if !slots.insert(slot) {
            let mut error = fail("LOWER_IRVM_INVALID_EXECUTABLE_GRAPH", p, "duplicate global slot");
            let declared = g.span.as_ref().and_then(|s| match (s.file_id, s.start, s.end) {
                (Some(file_id), Some(start), Some(end))
                    if file_id >= 0 && start >= 0 && end >= start =>
                {
                    Some(crate::DiagnosticSpan { file_id, start, end })
                }
                _ => None,
            });
            error.diagnostic = Some(Box::new(crate::DiagnosticContext {
                attribution: crate::AttributionKind::Unknown,
                span: declared,
                function_name: String::new(),
                pc: None,
                semantic_facts: Default::default(),
                parameters: Default::default(),
                function_index: None,
                module_name: None,
                related_function_span: None,
                check_id: None,
            }));
            return Err(error);
        }
        global_metadata(g, p)?;
        span(&g.span, p, true, false)?;
        let origin = g.origin.as_ref().ok_or_else(|| fail("missing", p, "origin"))?;
        id(origin.file_id, p, true)?;
        id(origin.module_id, p, true)?;
        span(&origin.span, p, true, false)?;
    }
    let mut functions = BTreeMap::new();
    let mut entries = 0;
    for (n, f) in b.functions.iter().enumerate() {
        let p = format!("backend.functions[{n}]");
        id(f.file_id, &p, true)?;
        let m = module(f.module_id, b, &p)?;
        let id = id(f.callable_id, &p, false)?;
        name(&f.name, &p)?;
        let start = present(f.source_start, &p)?;
        let end = present(f.source_end, &p)?;
        check(start >= 0 && end >= start, &p, "invalid source bounds")?;
        let ps = count(f.param_slots, &p)?;
        let ls = count(f.local_slots, &p)?;
        let rs = count(f.return_slots, &p)?;
        let max = count(f.max_stack_slots, &p)?;
        check(max >= rs && ps.checked_add(ls).is_some(), &p, "invalid frame sizes")?;
        span(&f.span, &p, true, true)?;
        let meta = f.metadata.as_ref().ok_or_else(|| fail("missing", &p, "metadata"))?;
        check(
            meta.signature.is_some()
                && matches!(
                    meta.role.as_str(),
                    "NONE" | "BEFORE_PAUSE" | "BEFORE_RESUME" | "MEMCARD_BOOT"
                ),
            &p,
            "invalid metadata",
        )?;
        facts(f.semantic_facts.as_ref().ok_or_else(|| fail("missing", &p, "semantic facts"))?, &p)?;
        check(functions.insert(id, f).is_none(), &p, "duplicate callable id")?;
        if !b.callables.is_empty() {
            let c = b.callables.get(id as usize).ok_or_else(|| {
                fail("LOWER_IRVM_INVALID_EXECUTABLE_GRAPH", &p, "callable outside pool")
            })?;
            check(c.module_id == Some(m) && c.name == f.name, &p, "callable pool mismatch")?;
        }
        if m == entry && f.name == b.entry_callable_name {
            entries += 1;
        }
    }
    check(entries == 1, root, "entrypoint missing or ambiguous")?;
    for summary in &b.summaries {
        let p = "backend.summaries";
        if summary.file_id.is_some() {
            id(summary.file_id, p, true)?;
        }
        count(summary.parameter_count, p)?;
        present(summary.explicit_return_type, p)?;
        span(&summary.span, p, false, false)?;
    }
    reserved(
        b.reserved_metadata.as_ref().ok_or_else(|| fail("missing", root, "reserved metadata"))?,
    )?;
    for asset in &b.rom_assets {
        let p = "backend.rom_assets";
        let id = count(asset.id, p)?;
        check(id > 0, p, "invalid asset id")?;
        let payload = asset.payload.as_ref().ok_or_else(|| fail("missing", p, "payload"))?;
        let mut previous = None;
        for r in &asset.relocations {
            let at = count(r.offset, p)?;
            check(
                at % 4 == 0
                    && previous.is_none_or(|v| at > v)
                    && (at as usize).checked_add(4).is_some_and(|end| end <= payload.len()),
                p,
                "invalid relocation",
            )?;
            previous = Some(at);
        }
    }
    let mut asset_ids = BTreeSet::new();
    for a in &b.rom_assets {
        check(asset_ids.insert(a.id), "backend.rom_assets", "duplicate asset id")?;
    }
    lifecycle(b, &functions)?;
    let registry = crate::registry::RegistryIndex::new(b)?;
    for (index, f) in b.functions.iter().enumerate() {
        registry.validate_function(f, &format!("backend.functions[{index}]"))?;
    }
    registry.validate_implementations(&functions)?;
    for (index, f) in b.functions.iter().enumerate() {
        instructions(b, f, &functions, &slots, &registry, &format!("backend.functions[{index}]"))?;
    }
    Ok(())
}
fn lifecycle(b: &w::Backend, functions: &BTreeMap<i32, &w::Function>) -> Result<()> {
    let mut identities = BTreeSet::new();
    let mut wrapper = None;
    for s in &b.synthetic_functions {
        let p = "backend.synthetic_functions";
        let m = module(s.module_id, b, p)?;
        id(s.origin_file_id, p, true)?;
        name(&s.name, p)?;
        name(&s.anchor, p)?;
        span(&s.span, p, true, false)?;
        check(
            s.span.as_ref().is_some_and(|s| s.file_id != Some(-1)),
            p,
            "missing synthetic origin",
        )?;
        check(
            matches!(
                s.kind.as_str(),
                "FILE_INIT_FRAGMENT" | "MODULE_INIT" | "PROJECT_INIT" | "PUBLISHED_FRAME_WRAPPER"
            ),
            p,
            "unknown synthetic kind",
        )?;
        check(identities.insert((m, &s.name)), p, "duplicate synthetic identity")?;
        check(
            functions.values().filter(|f| f.module_id == Some(m) && f.name == s.name).count() == 1,
            p,
            "synthetic body missing or ambiguous",
        )?;
        if s.kind == "PUBLISHED_FRAME_WRAPPER" {
            check(wrapper.is_none(), p, "duplicate published wrapper")?;
            wrapper = Some((m, s.name.as_str()));
        }
    }
    if let Some((m, n)) = wrapper {
        let p = "backend.lifecycle";
        check(
            b.entry_module_id == Some(m) && b.entry_callable_name == n,
            p,
            "entry does not select wrapper",
        )?;
        let guards: Vec<_> = b.globals.iter().filter(|g| g.hidden_kind == "BOOT_GUARD").collect();
        check(
            guards.len() == 1 && guards[0].hidden == Some(true) && guards[0].module_id == Some(m),
            p,
            "missing or duplicate boot guard",
        )?;
    }
    if let Some(l) = b.lifecycle.as_ref() {
        let p = "backend.lifecycle";
        check(wrapper.is_some(), p, "published wrapper required")?;
        let mut refs = BTreeSet::new();
        let mut modules = BTreeSet::new();
        let frame = l.frame_root.as_ref().ok_or_else(|| fail("missing", p, "frame root"))?;
        lifecycle_ref(frame, "FRAME_ROOT", None, b, functions, &mut refs, p)?;
        if let Some(init) = l.project_init.as_ref() {
            lifecycle_ref(init, "PROJECT_INIT", None, b, functions, &mut refs, p)?;
        }
        for m in &l.modules {
            let module_id = module(m.module_id, b, p)?;
            check(modules.insert(module_id), p, "duplicate module")?;
            for f in &m.file_initializers {
                lifecycle_ref(
                    f,
                    "FILE_INIT_FRAGMENT",
                    Some(module_id),
                    b,
                    functions,
                    &mut refs,
                    p,
                )?;
            }
        }
        for h in &l.bootstrap_calls {
            host(h, p, false)?;
        }
    }
    Ok(())
}
fn lifecycle_ref(
    r: &w::LifecycleRef,
    role: &str,
    parent: Option<i32>,
    b: &w::Backend,
    functions: &BTreeMap<i32, &w::Function>,
    seen: &mut BTreeSet<i32>,
    path: &str,
) -> Result<()> {
    (|| -> Result<()> {
        let m = module(r.module_id, b, path)?;
        let file = id(r.file_id, path, true)?;
        let id = id(r.callable_id, path, false)?;
        check(
            r.role == role && parent.is_none_or(|p| m == p) && seen.insert(id),
            path,
            "lifecycle role/module or duplicate",
        )?;
        span(&r.origin, path, true, false)?;
        let f = functions
            .get(&id)
            .ok_or_else(|| fail("reference", path, "missing lifecycle callable"))?;
        check(
            f.module_id == Some(m) && f.file_id == Some(file),
            path,
            "lifecycle callable identity",
        )
    })()
    .map_err(|mut error| {
        let origin = r.origin.as_ref().and_then(|s| match (s.file_id, s.start, s.end) {
            (Some(file_id), Some(start), Some(end))
                if file_id >= 0 && start >= 0 && end >= start =>
            {
                Some(crate::DiagnosticSpan { file_id, start, end })
            }
            _ => None,
        });
        let function = r.callable_id.and_then(|id| functions.get(&id).copied());
        error.diagnostic = Some(Box::new(crate::DiagnosticContext {
            attribution: if origin.is_some() {
                crate::AttributionKind::SourceContext
            } else {
                crate::AttributionKind::Unknown
            },
            span: origin,
            function_name: function.map_or_else(String::new, |f| f.name.clone()),
            pc: None,
            semantic_facts: function
                .and_then(|f| f.semantic_facts.as_ref().cloned())
                .unwrap_or_default(),
            parameters: Default::default(),
            function_index: None,
            module_name: None,
            related_function_span: None,
            check_id: None,
        }));
        error
    })
}

fn instructions(
    b: &w::Backend,
    f: &w::Function,
    functions: &BTreeMap<i32, &w::Function>,
    globals: &BTreeSet<u32>,
    registry: &crate::registry::RegistryIndex<'_>,
    path: &str,
) -> Result<()> {
    let mut labels = BTreeSet::new();
    let mut jumps = Vec::new();
    for (n, i) in f.instructions.iter().enumerate() {
        let p = format!("{path}.instructions[{n}]");
        span(&i.span, &p, true, true)?;
        match i.operation.as_ref().ok_or_else(|| fail("missing", &p, "instruction variant"))? {
            instruction::Operation::Simple(x) => {
                let k = x.operation.value();
                check(matches!(k,7..=9|12..=14|19..=36|38), &p, "invalid simple operation")?;
            }
            instruction::Operation::PushI32(x) => {
                present(x.value, &p)?;
            }
            instruction::Operation::PushI64(x) => {
                present(x.value, &p)?;
            }
            instruction::Operation::PushF64(x) => {
                check(f64::from_bits(present(x.bits, &p)?).is_finite(), &p, "nonfinite f64")?;
            }
            instruction::Operation::PushBool(x) => {
                present(x.value, &p)?;
            }
            instruction::Operation::PushConst(x) => {
                check(x.value.is_some(), &p, "missing string value")?;
            }
            instruction::Operation::BuiltinConst(x) => {
                let width = count(x.ret_slots, &p)?;
                check(width > 0, &p, "invalid builtin width")?;
                let (key, version) = x.target.rsplit_once('@').ok_or_else(|| {
                    fail("LOWER_IRVM_INVALID_EXECUTABLE_GRAPH", &p, "invalid builtin identity")
                })?;
                let (target, name) = key.rsplit_once('.').ok_or_else(|| {
                    fail("LOWER_IRVM_INVALID_EXECUTABLE_GRAPH", &p, "invalid builtin identity")
                })?;
                let version = version.parse::<u64>().map_err(|_| {
                    fail("LOWER_IRVM_INVALID_EXECUTABLE_GRAPH", &p, "invalid builtin version")
                })?;
                let rows = std::str::from_utf8(CONSTANTS)
                    .map_err(|_| fail("catalog", &p, "invalid catalog encoding"))?
                    .lines()
                    .skip(1)
                    .filter(|line| {
                        let v: Vec<_> = line.split(',').collect();
                        v.len() >= 4
                            && v[0] == target
                            && v[1] == name
                            && v[2].parse::<u64>().ok() == Some(version)
                    })
                    .count();
                check(rows == width as usize, &p, "unknown builtin or width mismatch")?;
            }
            instruction::Operation::Indexed(x) => {
                let k = x.operation.value();
                check(matches!(k,1..=6|10..=11|15..=18|37), &p, "invalid indexed operation")?;
                let v = present(x.index, &p)?;
                if matches!(k, 15..=18) {
                    check(v >= 0, &p, "negative index")?;
                    if matches!(k, 15 | 17) {
                        let total =
                            f.param_slots.unwrap_or(0) as u64 + f.local_slots.unwrap_or(0) as u64;
                        check((v as u64) < total, &p, "local outside frame")?;
                    } else {
                        check(globals.contains(&(v as u32)), &p, "undefined global")?;
                    }
                }
                if k == 37 {
                    check((1..=65535).contains(&v), &p, "trap cause range")?;
                }
            }
            instruction::Operation::Branch(x) => {
                let k = x.operation.value();
                check((39..=42).contains(&k) && !x.label.trim().is_empty(), &p, "invalid branch")?;
                if k == 39 {
                    check(labels.insert(x.label.as_str()), &p, "duplicate label")?;
                } else {
                    jumps.push((x.label.as_str(), p.clone()));
                }
            }
            instruction::Operation::CallFunction(x) => {
                let id = id(x.callable_id, &p, false)?;
                let callee = functions
                    .get(&id)
                    .ok_or_else(|| fail("LOWER_IRVM_MISSING_CALLEE", &p, "missing callee"))?;
                if let Some(m) = x.module_id {
                    check(m >= 0 && callee.module_id == Some(m), &p, "callee module mismatch")?;
                }
                if let Some(name) = &x.name {
                    check(!name.is_empty() && name == &callee.name, &p, "callee name mismatch")?;
                }
                optional_count(x.arg_slots, &p)?;
                optional_count(x.ret_slots, &p)?;
                check(
                    x.arg_slots.is_none_or(|v| Some(v) == callee.param_slots)
                        && x.ret_slots.is_none_or(|v| Some(v) == callee.return_slots),
                    &p,
                    "call width mismatch",
                )?;
            }
            instruction::Operation::CallHost(x) => {
                let h = x.target.as_ref().ok_or_else(|| fail("missing", &p, "host target"))?;
                host(h, &p, true)?;
                optional_count(x.arg_slots, &p)?;
                optional_count(x.ret_slots, &p)?;
                check(
                    x.arg_slots.is_none_or(|v| Some(v) == h.arg_slots)
                        && x.ret_slots.is_none_or(|v| Some(v) == h.ret_slots),
                    &p,
                    "host width mismatch",
                )?;
            }
            instruction::Operation::CallIntrinsic(x) => {
                let index = id(x.id, &p, false)? as usize;
                let pool = b
                    .intrinsics
                    .get(index)
                    .ok_or_else(|| fail("reference", &p, "intrinsic pool id"))?;
                check(
                    !x.name.trim().is_empty()
                        && x.version.is_some()
                        && x.version == pool.version
                        && x.name == pool.name,
                    &p,
                    "intrinsic identity mismatch",
                )?;
                let version = present(x.version, &p)?;
                let rows = std::str::from_utf8(INTRINSICS)
                    .map_err(|_| fail("catalog", &p, "invalid catalog encoding"))?;
                let mut found = false;
                for line in rows.lines().skip(1) {
                    let v: Vec<_> = line.split(',').collect();
                    if v.len() > 7 && v[2] == x.name && v[3].parse::<u64>().ok() == Some(version) {
                        let a = v[6].parse::<u32>().ok();
                        let r = v[7].parse::<u32>().ok();
                        check(
                            x.arg_slots == a && x.ret_slots == r,
                            &p,
                            "intrinsic width mismatch",
                        )?;
                        found = true;
                        break;
                    }
                }
                check(found, &p, "unknown intrinsic")?;
            }
            instruction::Operation::Registry(x) => {
                registry.validate_operation(x, f, functions, &p)?
            }
        }
    }
    for (label, path) in jumps {
        check(labels.contains(label), &path, "missing jump target")?;
    }
    Ok(())
}

#[cfg(test)]
mod reserved_tests {
    use super::*;
    #[test]
    fn executable_host_binding_requires_identity_version_and_both_widths() {
        let valid = w::HostCall {
            module: "system".into(),
            name: "play_register".into(),
            version: Some(1),
            arg_slots: Some(0),
            ret_slots: Some(1),
            ..Default::default()
        };
        assert!(host(&valid, "instruction", true).is_ok());
        for invalid in [
            w::HostCall { module: String::new(), ..valid.clone() },
            w::HostCall { name: String::new(), ..valid.clone() },
            w::HostCall { version: None, ..valid.clone() },
            w::HostCall { arg_slots: None, ..valid.clone() },
            w::HostCall { ret_slots: None, ..valid.clone() },
        ] {
            assert!(host(&invalid, "instruction", true).is_err());
        }
    }
    #[test]
    fn bootstrap_host_version_is_metadata_not_an_emitted_import() {
        let host_call = w::HostCall {
            module: "host".into(),
            name: "method".into(),
            version: Some(65536),
            arg_slots: Some(0),
            ret_slots: Some(0),
            ..Default::default()
        };
        assert!(host(&host_call, "bootstrap", false).is_ok());
        assert!(host(&host_call, "instruction", true).is_err());
        let outside_java_range = w::HostCall { version: Some(u64::MAX), ..host_call };
        assert!(host(&outside_java_range, "bootstrap", false).is_err());
    }
    #[test]
    fn global_name_can_be_empty_but_guard_must_be_hidden() {
        let mut global = w::Global {
            name: String::new(),
            visibility: "MODULE".into(),
            hidden_kind: "NONE".into(),
            hidden: Some(false),
            ..Default::default()
        };
        assert!(global_metadata(&global, "global").is_ok());
        global.hidden_kind = "BOOT_GUARD".into();
        assert!(global_metadata(&global, "global").is_err());
        global.hidden = Some(true);
        assert!(global_metadata(&global, "global").is_ok());
    }
    #[test]
    fn preserves_empty_names_and_signed_version_bits() {
        let span =
            w::Span { file_id: Some(-1), start: Some(0), end: Some(0), ..Default::default() };
        let host = w::HostBinding {
            version: Some(u64::MAX),
            ret_slots: Some(0),
            capability_declared: Some(false),
            span: protobuf::MessageField::some(span.clone()),
            ..Default::default()
        };
        let builtin = w::BuiltinType {
            version: Some(u64::MAX),
            span: protobuf::MessageField::some(span.clone()),
            ..Default::default()
        };
        let constant = w::BuiltinConst {
            version: Some(u64::MAX),
            span: protobuf::MessageField::some(span),
            ..Default::default()
        };
        let metadata = w::ReservedMetadata {
            host_bindings: vec![host],
            builtin_types: vec![builtin],
            builtin_constants: vec![constant],
            ..Default::default()
        };
        assert!(reserved(&metadata).is_ok());
    }
}
