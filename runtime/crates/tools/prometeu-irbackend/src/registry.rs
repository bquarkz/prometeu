//! Independent validation of registry declarations and references.
use crate::wire::irbackend::{
    type_declaration::Body, Backend, Function, RegistryOp, Signature, TypeDeclaration,
};
use crate::{fail, AdmissionError};
use std::collections::{BTreeMap, BTreeSet};

pub(crate) struct RegistryIndex<'a> {
    types: BTreeMap<&'a str, &'a TypeDeclaration>,
    implementations: &'a [crate::wire::irbackend::Implementation],
}
impl<'a> RegistryIndex<'a> {
    pub(crate) fn new(graph: &'a Backend) -> Result<Self, AdmissionError> {
        let registry = graph
            .registry
            .as_ref()
            .ok_or_else(|| fail("missing", "backend.registry", "required"))?;
        let mut types = BTreeMap::new();
        for (i, t) in registry.types.iter().enumerate() {
            if t.identity.trim().is_empty()
                || types.get(t.identity.as_str()).is_some_and(|old| *old != t)
                || t.body.is_none()
            {
                return Err(fail(
                    "registry",
                    format!("backend.registry.types[{i}]"),
                    "missing or duplicate type identity/body",
                ));
            }
            types.insert(t.identity.as_str(), t);
        }
        let index = Self { types, implementations: &registry.implementations };
        for (i, t) in registry.types.iter().enumerate() {
            let path = format!("backend.registry.types[{i}]");
            match t.body.as_ref() {
                Some(Body::Builtin(id)) if !matches!(*id, 1..=3 | 16..=28) => {
                    return Err(fail("registry", path, "unsupported builtin"))
                }
                Some(Body::Struct(s)) => {
                    for f in &s.fields {
                        index.reference(&f.type_, &path)?;
                    }
                }
                Some(Body::Array(a)) => {
                    index.reference(&a.element, &path)?;
                }
                Some(Body::Trait(t)) => {
                    for m in &t.methods {
                        index.signature(
                            m.signature
                                .as_ref()
                                .ok_or_else(|| fail("missing", &path, "method signature"))?,
                            &path,
                        )?;
                    }
                }
                Some(Body::Function(s)) => index.signature(s, &path)?,
                _ => {}
            }
        }
        // Array and function types are structural; unlike nominal Struct/Trait,
        // they cannot be linked through a cycle without a nominal anchor.
        let mut pending = BTreeMap::new();
        let mut dependents: BTreeMap<&str, Vec<&str>> = BTreeMap::new();
        for (key, declaration) in &index.types {
            let references: Vec<&str> = match declaration.body.as_ref() {
                Some(Body::Array(a)) => vec![a.element.as_str()],
                Some(Body::Function(s)) => s
                    .parameters
                    .iter()
                    .map(|p| p.type_.as_str())
                    .chain(s.results.iter().map(String::as_str))
                    .collect(),
                _ => continue,
            };
            let deps: BTreeSet<&str> = references
                .into_iter()
                .filter(|r| {
                    matches!(
                        index.types.get(r).and_then(|d| d.body.as_ref()),
                        Some(Body::Array(_) | Body::Function(_))
                    )
                })
                .collect();
            pending.insert(*key, deps.len());
            for dep in deps {
                dependents.entry(dep).or_default().push(*key);
            }
        }
        let mut ready: BTreeSet<&str> =
            pending.iter().filter_map(|(key, n)| (*n == 0).then_some(*key)).collect();
        while let Some(key) = ready.pop_first() {
            pending.remove(key);
            if let Some(users) = dependents.get(key) {
                for user in users {
                    if let Some(count) = pending.get_mut(user) {
                        *count -= 1;
                        if *count == 0 {
                            ready.insert(*user);
                        }
                    }
                }
            }
        }
        if !pending.is_empty() {
            return Err(fail("registry", "backend.registry.types", "cyclic structural type"));
        }
        let mut ids = BTreeMap::new();
        for imp in &registry.implementations {
            if imp.identity.trim().is_empty()
                || ids.get(&imp.identity).is_some_and(|old| *old != imp)
            {
                return Err(fail(
                    "registry",
                    "backend.registry.implementations",
                    "missing or duplicate identity",
                ));
            }
            ids.insert(&imp.identity, imp);
            index.reference(&imp.owner, "backend.registry.implementations.owner")?;
            let trait_decl =
                index.reference(&imp.trait_, "backend.registry.implementations.trait")?;
            if let Some(t) = trait_decl {
                if !matches!(t.body, Some(Body::Trait(_))) {
                    return Err(fail(
                        "registry",
                        "backend.registry.implementations.trait",
                        "not a trait",
                    ));
                }
            }
        }
        Ok(index)
    }
    fn reference(&self, key: &str, path: &str) -> Result<Option<&TypeDeclaration>, AdmissionError> {
        if let Some(t) = self.types.get(key) {
            return Ok(Some(*t));
        }
        Err(fail("reference", path, format!("unknown type {key}")))
    }
    fn signature(&self, s: &Signature, path: &str) -> Result<(), AdmissionError> {
        for p in &s.parameters {
            self.reference(&p.type_, path)?;
        }
        for r in &s.results {
            self.reference(r, path)?;
        }
        Ok(())
    }
    fn same_type(&self, a: &str, b: &str, seen: &mut BTreeSet<(String, String)>) -> bool {
        let mut pending = vec![(a.to_owned(), b.to_owned())];
        while let Some((left, right)) = pending.pop() {
            if left == right || !seen.insert((left.clone(), right.clone())) {
                continue;
            }
            match (
                self.types.get(left.as_str()).and_then(|x| x.body.as_ref()),
                self.types.get(right.as_str()).and_then(|x| x.body.as_ref()),
            ) {
                (Some(Body::Builtin(x)), Some(Body::Builtin(y))) if x == y => {}
                (Some(Body::Array(x)), Some(Body::Array(y))) => {
                    pending.push((x.element.clone(), y.element.clone()))
                }
                (Some(Body::Function(x)), Some(Body::Function(y))) => {
                    if x.parameters.len() != y.parameters.len()
                        || x.results.len() != y.results.len()
                    {
                        return false;
                    }
                    pending.extend(
                        x.parameters
                            .iter()
                            .zip(&y.parameters)
                            .map(|(p, q)| (p.type_.clone(), q.type_.clone())),
                    );
                    pending.extend(
                        x.results.iter().zip(&y.results).map(|(p, q)| (p.clone(), q.clone())),
                    );
                }
                _ => return false,
            }
        }
        true
    }
    fn same_signature_inner(
        &self,
        a: &Signature,
        b: &Signature,
        active: &mut BTreeSet<(String, String)>,
    ) -> bool {
        a.parameters.len() == b.parameters.len()
            && a.results.len() == b.results.len()
            && a.parameters
                .iter()
                .zip(&b.parameters)
                .all(|(x, y)| self.same_type(&x.type_, &y.type_, active))
            && a.results.iter().zip(&b.results).all(|(x, y)| self.same_type(x, y, active))
    }
    fn same_signature(&self, a: &Signature, b: &Signature) -> bool {
        self.same_signature_inner(a, b, &mut BTreeSet::new())
    }
    fn width(&self, key: &str, path: &str) -> Result<u32, AdmissionError> {
        let decl =
            self.reference(key, path)?.ok_or_else(|| fail("reference", path, "missing type"))?;
        Ok(match decl.body.as_ref() {
            Some(Body::Builtin(2 | 21)) | Some(Body::Trait(_)) => 2,
            Some(Body::Builtin(3)) => 3,
            _ => 1,
        })
    }
    pub(crate) fn validate_function(
        &self,
        function: &Function,
        path: &str,
    ) -> Result<(), AdmissionError> {
        let m =
            function.metadata.as_ref().ok_or_else(|| fail("missing", path, "function metadata"))?;
        if !matches!(m.role.as_str(), "NONE" | "BEFORE_PAUSE" | "BEFORE_RESUME" | "MEMCARD_BOOT") {
            return Err(fail("registry", path, "unknown function role"));
        }
        self.signature(
            m.signature.as_ref().ok_or_else(|| fail("missing", path, "function signature"))?,
            path,
        )?;
        for c in &m.captures {
            self.reference(c, path)?;
        }
        let sig = m.signature.as_ref().ok_or_else(|| fail("missing", path, "signature"))?;
        let mut args = 0u32;
        for p in &sig.parameters {
            args = args
                .checked_add(self.width(&p.type_, path)?)
                .ok_or_else(|| fail("range", path, "signature width"))?;
        }
        let mut ret = 0u32;
        for r in &sig.results {
            ret = ret
                .checked_add(self.width(r, path)?)
                .ok_or_else(|| fail("range", path, "signature width"))?;
        }
        if function.param_slots != Some(args) || function.return_slots != Some(ret) {
            return Err(fail("registry", path, "signature slot count mismatch"));
        }
        Ok(())
    }
    pub(crate) fn validate_operation(
        &self,
        op: &RegistryOp,
        function: &Function,
        functions: &BTreeMap<i32, &Function>,
        path: &str,
    ) -> Result<(), AdmissionError> {
        let kind = op.operation.value();
        if !(1..=21).contains(&kind) || op.member.is_none() {
            return Err(fail("registry", path, "unknown operation or missing member"));
        }
        if !matches!(kind, 3 | 4 | 15 | 16) && op.member != Some(0) {
            return Err(fail("registry", path, "unused member must be zero"));
        }
        if kind == 3 {
            if op.type_.is_some() || op.target_type.is_some() || op.function_id.is_some() {
                return Err(fail("registry", path, "invalid capture operands"));
            }
            let captures = &function
                .metadata
                .as_ref()
                .ok_or_else(|| fail("missing", path, "function metadata"))?
                .captures;
            if op.member.unwrap_or(u32::MAX) as usize >= captures.len() {
                return Err(fail("reference", path, "capture index out of bounds"));
            }
        } else {
            let key = op.type_.as_deref().ok_or_else(|| fail("missing", path, "registry type"))?;
            let decl = self
                .reference(key, path)?
                .ok_or_else(|| fail("reference", path, "missing type"))?;
            let body = decl.body.as_ref();
            let valid = match kind {
                1 | 2 => matches!(body, Some(Body::Function(_))),
                4 => matches!(body, Some(Body::Trait(_))),
                14..=16 => matches!(body, Some(Body::Struct(_))),
                17..=21 => matches!(body, Some(Body::Array(_))),
                8..=11 => matches!(body, Some(Body::Struct(_) | Body::Array(_) | Body::Trait(_))),
                12 | 13 => matches!(
                    body,
                    Some(
                        Body::Struct(_)
                            | Body::Array(_)
                            | Body::Trait(_)
                            | Body::Function(_)
                            | Body::Builtin(22)
                    )
                ),
                _ => true,
            };
            if !valid {
                return Err(fail("registry", path, "invalid registry type category"));
            }
            if kind == 1 {
                if let Some(Body::Function(sig)) = body {
                    let id =
                        op.function_id.ok_or_else(|| fail("missing", path, "closure function"))?;
                    let target = functions
                        .get(&id)
                        .ok_or_else(|| fail("reference", path, "closure function not found"))?;
                    let actual = target
                        .metadata
                        .as_ref()
                        .and_then(|m| m.signature.as_ref())
                        .ok_or_else(|| fail("missing", path, "closure signature"))?;
                    if !self.same_signature(sig, actual) {
                        return Err(fail("registry", path, "closure signature mismatch"));
                    }
                }
            }
            if let Some(Body::Struct(st)) = body {
                if matches!(kind, 15 | 16)
                    && op.member.unwrap_or(u32::MAX) as usize >= st.fields.len()
                {
                    return Err(fail("reference", path, "field index out of bounds"));
                }
            }
            if let Some(Body::Trait(tr)) = body {
                if kind == 4 && op.member.unwrap_or(u32::MAX) as usize >= tr.methods.len() {
                    return Err(fail("reference", path, "method index out of bounds"));
                }
            }
            let pair = matches!(kind, 8..=11 | 13);
            if pair {
                let target = self
                    .reference(
                        op.target_type
                            .as_deref()
                            .ok_or_else(|| fail("missing", path, "target type"))?,
                        path,
                    )?
                    .ok_or_else(|| fail("reference", path, "missing target type"))?;
                let target_body = target.body.as_ref();
                let valid_target = match kind {
                    8 | 11 => matches!(target_body, Some(Body::Struct(_) | Body::Array(_))),
                    9 | 10 => matches!(target_body, Some(Body::Trait(_))),
                    13 => matches!(
                        target_body,
                        Some(
                            Body::Struct(_)
                                | Body::Array(_)
                                | Body::Trait(_)
                                | Body::Function(_)
                                | Body::Builtin(22)
                        )
                    ),
                    _ => false,
                };
                if !valid_target {
                    return Err(fail("registry", path, "invalid target type category"));
                }
            } else if op.target_type.is_some() {
                return Err(fail("registry", path, "unexpected target type"));
            }
            if kind == 1 {
                let id = op.function_id.ok_or_else(|| fail("missing", path, "closure function"))?;
                if !functions.contains_key(&id) {
                    return Err(fail("reference", path, "closure function not found"));
                }
            } else if op.function_id.is_some() {
                return Err(fail("registry", path, "unexpected function operand"));
            }
        }
        let effect = if kind == 3 {
            let captures = &function
                .metadata
                .as_ref()
                .ok_or_else(|| fail("missing", path, "metadata"))?
                .captures;
            (0, self.width(&captures[op.member.unwrap_or(0) as usize], path)?)
        } else {
            let key = op.type_.as_deref().ok_or_else(|| fail("missing", path, "type"))?;
            let body = self
                .types
                .get(key)
                .and_then(|d| d.body.as_ref())
                .ok_or_else(|| fail("reference", path, "type"))?;
            match (kind, body) {
                (1, Body::Function(_)) => {
                    let f = functions
                        .get(&op.function_id.unwrap_or(-1))
                        .ok_or_else(|| fail("reference", path, "closure"))?;
                    let mut n = 0u32;
                    for c in &f
                        .metadata
                        .as_ref()
                        .ok_or_else(|| fail("missing", path, "metadata"))?
                        .captures
                    {
                        n = n
                            .checked_add(self.width(c, path)?)
                            .ok_or_else(|| fail("range", path, "capture width"))?;
                    }
                    (n, 1)
                }
                (2, Body::Function(sig)) => {
                    let (a, r) = self.signature_widths(sig, path)?;
                    (a.checked_add(1).ok_or_else(|| fail("range", path, "width"))?, r)
                }
                (4, Body::Trait(tr)) => {
                    let sig = tr.methods[op.member.unwrap_or(0) as usize]
                        .signature
                        .as_ref()
                        .ok_or_else(|| fail("missing", path, "signature"))?;
                    let (a, r) = self.signature_widths(sig, path)?;
                    (a.checked_add(2).ok_or_else(|| fail("range", path, "width"))?, r)
                }
                (5, _) => (self.width(key, path)?, 2),
                (6, _) => (2, self.width(key, path)?),
                (7, _) => (2, 1),
                (8..=11, _) => (self.width(key, path)?, if kind == 10 { 2 } else { 1 }),
                (12, _) => (self.width(key, path)?, 1),
                (13, _) => (
                    self.width(key, path)?
                        .checked_add(self.width(op.target_type.as_deref().unwrap_or(""), path)?)
                        .ok_or_else(|| fail("range", path, "width"))?,
                    1,
                ),
                (14, Body::Struct(_)) => (0, 1),
                (15 | 16, Body::Struct(st)) => {
                    let width =
                        self.width(&st.fields[op.member.unwrap_or(0) as usize].type_, path)?;
                    if kind == 15 {
                        (1, width)
                    } else {
                        (width.checked_add(1).ok_or_else(|| fail("range", path, "width"))?, 0)
                    }
                }
                (17 | 18, Body::Array(_)) => (1, 1),
                (19, Body::Array(a)) => (2, self.width(&a.element, path)?),
                (20, Body::Array(a)) => (
                    2u32.checked_add(self.width(&a.element, path)?)
                        .ok_or_else(|| fail("range", path, "width"))?,
                    0,
                ),
                (21, Body::Array(_)) => (5, 0),
                _ => return Err(fail("registry", path, "unsupported operation category")),
            }
        };
        if op.arg_slots.is_some_and(|x| x != effect.0)
            || op.ret_slots.is_some_and(|x| x != effect.1)
        {
            return Err(fail("registry", path, "stack effect mismatch"));
        }
        Ok(())
    }
    fn signature_widths(&self, sig: &Signature, path: &str) -> Result<(u32, u32), AdmissionError> {
        let mut a = 0u32;
        for p in &sig.parameters {
            a = a
                .checked_add(self.width(&p.type_, path)?)
                .ok_or_else(|| fail("range", path, "width"))?;
        }
        let mut r = 0u32;
        for p in &sig.results {
            r = r.checked_add(self.width(p, path)?).ok_or_else(|| fail("range", path, "width"))?;
        }
        Ok((a, r))
    }
    pub(crate) fn validate_implementations(
        &self,
        functions: &BTreeMap<i32, &Function>,
    ) -> Result<(), AdmissionError> {
        let mut pairs = BTreeSet::new();
        let mut seen = BTreeSet::new();
        for imp in self.implementations {
            if !seen.insert(&imp.identity) {
                continue;
            }
            let owner = self.types.get(imp.owner.as_str()).ok_or_else(|| {
                fail("reference", "backend.registry.implementations.owner", "unknown owner")
            })?;
            if !matches!(owner.body, Some(Body::Struct(_)))
                || !pairs.insert((&imp.owner, &imp.trait_))
            {
                return Err(fail(
                    "registry",
                    "backend.registry.implementations",
                    "invalid or duplicate owner/trait pair",
                ));
            }
            for id in &imp.methods {
                if !functions.contains_key(id) {
                    return Err(fail(
                        "reference",
                        "backend.registry.implementations.methods",
                        "unknown function",
                    ));
                }
            }
            if let Some(t) = self.types.get(imp.trait_.as_str()) {
                if let Some(Body::Trait(tr)) = &t.body {
                    if tr.methods.len() != imp.methods.len() {
                        return Err(fail(
                            "registry",
                            "backend.registry.implementations.methods",
                            "trait method count mismatch",
                        ));
                    }
                    for (id, method) in imp.methods.iter().zip(&tr.methods) {
                        let f = functions.get(id).ok_or_else(|| {
                            fail(
                                "reference",
                                "backend.registry.implementations.methods",
                                "unknown function",
                            )
                        })?;
                        let meta = f.metadata.as_ref().ok_or_else(|| {
                            fail("missing", "backend.registry.implementations.methods", "metadata")
                        })?;
                        let actual = meta.signature.as_ref().ok_or_else(|| {
                            fail("missing", "backend.registry.implementations.methods", "signature")
                        })?;
                        let expected = method.signature.as_ref().ok_or_else(|| {
                            fail(
                                "missing",
                                "backend.registry.implementations.methods",
                                "trait signature",
                            )
                        })?;
                        if !meta.captures.is_empty()
                            || !actual.parameters.first().is_some_and(|p| {
                                self.same_type(&p.type_, &imp.owner, &mut BTreeSet::new())
                            })
                            || actual.parameters.len() != expected.parameters.len() + 1
                            || !actual.parameters.iter().skip(1).zip(&expected.parameters).all(
                                |(x, y)| self.same_type(&x.type_, &y.type_, &mut BTreeSet::new()),
                            )
                            || actual.results.len() != expected.results.len()
                            || !actual
                                .results
                                .iter()
                                .zip(&expected.results)
                                .all(|(x, y)| self.same_type(x, y, &mut BTreeSet::new()))
                        {
                            return Err(fail(
                                "registry",
                                "backend.registry.implementations.methods",
                                "receiver or signature mismatch",
                            ));
                        }
                    }
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::wire::irbackend::{Registry, TypeArray};
    #[test]
    fn rejects_structural_type_cycle() {
        let mut graph = Backend::new();
        let mut registry = Registry::new();
        let mut t = TypeDeclaration::new();
        t.identity = "loop".into();
        let mut a = TypeArray::new();
        a.element = "loop".into();
        t.body = Some(Body::Array(a));
        registry.types.push(t);
        graph.registry = protobuf::MessageField::some(registry);
        assert_eq!(RegistryIndex::new(&graph).err().unwrap().code, "registry");
    }
    #[test]
    fn builtin_and_array_aliases_share_structural_identity() {
        let mut graph = Backend::new();
        let mut registry = Registry::new();
        for name in ["a", "b"] {
            let mut t = TypeDeclaration::new();
            t.identity = name.into();
            t.body = Some(Body::Builtin(1));
            registry.types.push(t);
        }
        for (name, element) in [("array_a", "a"), ("array_b", "b")] {
            let mut t = TypeDeclaration::new();
            t.identity = name.into();
            let mut a = TypeArray::new();
            a.element = element.into();
            t.body = Some(Body::Array(a));
            registry.types.push(t);
        }
        graph.registry = protobuf::MessageField::some(registry);
        let index = RegistryIndex::new(&graph).unwrap();
        assert!(index.same_type("a", "b", &mut BTreeSet::new()));
        assert!(index.same_type("array_a", "array_b", &mut BTreeSet::new()));
    }
    #[test]
    fn rejects_dangling_type_reference() {
        let mut graph = Backend::new();
        let mut registry = Registry::new();
        let mut decl = TypeDeclaration::new();
        decl.identity = "array".into();
        let mut arr = TypeArray::new();
        arr.element = "missing".into();
        decl.body = Some(Body::Array(arr));
        registry.types.push(decl);
        graph.registry = protobuf::MessageField::some(registry);
        assert_eq!(RegistryIndex::new(&graph).err().unwrap().code, "reference");
    }
    #[test]
    fn rejects_conflicting_duplicate_declaration() {
        let mut graph = Backend::new();
        let mut registry = Registry::new();
        let mut a = TypeDeclaration::new();
        a.identity = "x".into();
        a.body = Some(Body::Builtin(1));
        let mut b = a.clone();
        b.body = Some(Body::Builtin(2));
        registry.types.extend([a, b]);
        graph.registry = protobuf::MessageField::some(registry);
        assert_eq!(RegistryIndex::new(&graph).err().unwrap().code, "registry");
    }
}
