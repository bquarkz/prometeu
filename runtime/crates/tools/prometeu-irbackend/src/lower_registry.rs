//! Registry linking and stack effects for native IRVM lowering.
use crate::wire::irbackend::{
    type_declaration::Body, Backend, Function, RegistryOp, Signature, TypeDeclaration,
};
use crate::{fail, AdmissionError};
use prometeu_bytecode::isa::core::CoreOpCode as Op;
use std::collections::BTreeMap;

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
enum Structural {
    Builtin(u32),
    Array(u32),
    Function(Vec<u32>, Vec<u32>),
    Nominal(String),
}
#[derive(Debug, Clone)]
pub(crate) struct RegistryLayout {
    pub(crate) types: Vec<TypeDeclaration>,
    pub(crate) ids: BTreeMap<String, u32>,
}
impl RegistryLayout {
    pub(crate) fn new(graph: &Backend) -> Result<Self, AdmissionError> {
        let registry =
            graph.registry.as_ref().ok_or_else(|| fail("missing", "registry", "required"))?;
        let declarations: BTreeMap<_, _> =
            registry.types.iter().map(|t| (t.identity.clone(), t)).collect();
        let mut ordered: Vec<_> = declarations.values().copied().collect();
        ordered.sort_by_key(|t| t.identity.encode_utf16().collect::<Vec<_>>());
        let mut out = Self { types: Vec::new(), ids: BTreeMap::new() };
        let mut keys = BTreeMap::new();
        let mut pending = Vec::new();
        for d in ordered {
            match d.body.as_ref() {
                Some(Body::Builtin(id)) => out.assign(d, Structural::Builtin(*id), &mut keys),
                Some(Body::Struct(_) | Body::Trait(_)) => {
                    out.assign(d, Structural::Nominal(d.identity.clone()), &mut keys)
                }
                Some(Body::Array(_) | Body::Function(_)) => pending.push(d),
                _ => return Err(fail("registry", "types", "missing type body")),
            }
        }
        while !pending.is_empty() {
            let mut selected = None;
            for (i, d) in pending.iter().enumerate() {
                if out.structural(d)?.is_some() {
                    selected = Some(i);
                    break;
                }
            }
            let i = selected
                .ok_or_else(|| fail("registry", "types", "unresolved structural dependency"))?;
            let d = pending.remove(i);
            let key = out
                .structural(d)?
                .ok_or_else(|| fail("registry", "types", "unresolved structural dependency"))?;
            out.assign(d, key, &mut keys);
            pending.sort_by_key(|t| t.identity.encode_utf16().collect::<Vec<_>>());
        }
        Ok(out)
    }
    fn assign(
        &mut self,
        d: &TypeDeclaration,
        key: Structural,
        keys: &mut BTreeMap<Structural, u32>,
    ) {
        let id = *keys.entry(key).or_insert_with(|| {
            let n = self.types.len() as u32;
            self.types.push(d.clone());
            n
        });
        self.ids.insert(d.identity.clone(), id);
    }
    fn structural(&self, d: &TypeDeclaration) -> Result<Option<Structural>, AdmissionError> {
        match d.body.as_ref() {
            Some(Body::Array(a)) => Ok(self.ids.get(&a.element).copied().map(Structural::Array)),
            Some(Body::Function(s)) => {
                let params = s
                    .parameters
                    .iter()
                    .map(|p| self.ids.get(&p.type_).copied())
                    .collect::<Option<Vec<_>>>();
                let results =
                    s.results.iter().map(|p| self.ids.get(p).copied()).collect::<Option<Vec<_>>>();
                Ok(params.zip(results).map(|(a, b)| Structural::Function(a, b)))
            }
            _ => Err(fail("registry", "types", "expected structural type")),
        }
    }
    fn id(&self, key: &str) -> Result<u32, AdmissionError> {
        self.ids
            .get(key)
            .copied()
            .ok_or_else(|| fail("reference", "registry", format!("unknown type {key}")))
    }
    fn body(&self, key: &str) -> Result<&Body, AdmissionError> {
        self.types
            .get(self.id(key)? as usize)
            .and_then(|d| d.body.as_ref())
            .ok_or_else(|| fail("reference", "registry", "missing type"))
    }
    fn width(&self, key: &str) -> Result<u32, AdmissionError> {
        Ok(match self.body(key)? {
            Body::Builtin(2 | 21) | Body::Trait(_) => 2,
            Body::Builtin(3) => 3,
            _ => 1,
        })
    }
    fn sig(&self, s: &Signature) -> Result<(u32, u32), AdmissionError> {
        let mut a = 0u32;
        let mut r = 0u32;
        for p in &s.parameters {
            a = a
                .checked_add(self.width(&p.type_)?)
                .ok_or_else(|| fail("range", "registry", "width"))?;
        }
        for p in &s.results {
            r = r.checked_add(self.width(p)?).ok_or_else(|| fail("range", "registry", "width"))?;
        }
        Ok((a, r))
    }
}
/// Returns opcode, first and optional second image operands, consumed and produced slots.
pub(crate) fn lower(
    op: &RegistryOp,
    layout: &RegistryLayout,
    function: &Function,
    functions: &BTreeMap<i32, (&Function, u32)>,
) -> Result<(u16, u32, Option<u32>, u32, u32), AdmissionError> {
    let k = op.operation.value();
    let member = op.member.ok_or_else(|| fail("missing", "registry", "member"))?;
    let key = op.type_.as_deref().unwrap_or("");
    let mut first = if k == 3 { member } else { layout.id(key)? };
    let mut second = None;
    let (opcode, pops, pushes) = match k {
        1 => {
            let id = op.function_id.ok_or_else(|| fail("missing", "registry", "function"))?;
            let (f, image) =
                functions.get(&id).ok_or_else(|| fail("reference", "registry", "function"))?;
            second = Some(first);
            first = *image;
            let mut n = 0u32;
            for c in &f
                .metadata
                .as_ref()
                .ok_or_else(|| fail("missing", "registry", "metadata"))?
                .captures
            {
                n = n
                    .checked_add(layout.width(c)?)
                    .ok_or_else(|| fail("range", "registry", "width"))?;
            }
            (Op::MakeClosure as u16, n, 1)
        }
        2 => {
            let Body::Function(s) = layout.body(key)? else {
                return Err(fail("registry", "type", "expected Fn"));
            };
            let (a, r) = layout.sig(s)?;
            (Op::CallClosure as u16, a + 1, r)
        }
        3 => {
            let m = function
                .metadata
                .as_ref()
                .ok_or_else(|| fail("missing", "registry", "metadata"))?;
            let c = m
                .captures
                .get(member as usize)
                .ok_or_else(|| fail("reference", "registry", "capture"))?;
            (Op::GetCapture as u16, 0, layout.width(c)?)
        }
        4 => {
            let Body::Trait(t) = layout.body(key)? else {
                return Err(fail("registry", "type", "expected Trait"));
            };
            let m = t
                .methods
                .get(member as usize)
                .ok_or_else(|| fail("reference", "registry", "method"))?;
            let (a, r) = layout.sig(
                m.signature.as_ref().ok_or_else(|| fail("missing", "registry", "signature"))?,
            )?;
            second = Some(member);
            (Op::CallTrait as u16, a + 2, r)
        }
        5 => (Op::DynPack as u16, layout.width(key)?, 2),
        6 => (Op::DynUnpack as u16, 2, layout.width(key)?),
        7 => (Op::DynCanUnpack as u16, 2, 1),
        8..=11 => {
            second = Some(layout.id(
                op.target_type.as_deref().ok_or_else(|| fail("missing", "registry", "target"))?,
            )?);
            (
                match k {
                    8 => Op::RefIsExact,
                    9 => Op::RefImplements,
                    10 => Op::RefToTrait,
                    _ => Op::RefCast,
                } as u16,
                layout.width(key)?,
                if k == 10 { 2 } else { 1 },
            )
        }
        12 => (Op::RefIdentityHash as u16, layout.width(key)?, 1),
        13 => {
            let t =
                op.target_type.as_deref().ok_or_else(|| fail("missing", "registry", "target"))?;
            second = Some(layout.id(t)?);
            (Op::RefIdentityEq as u16, layout.width(key)? + layout.width(t)?, 1)
        }
        14 => (Op::StructNew as u16, 0, 1),
        15 | 16 => {
            let Body::Struct(s) = layout.body(key)? else {
                return Err(fail("registry", "type", "expected Struct"));
            };
            let f = s
                .fields
                .get(member as usize)
                .ok_or_else(|| fail("reference", "registry", "field"))?;
            let w = layout.width(&f.type_)?;
            second = Some(member);
            if k == 15 {
                (Op::StructGet as u16, 1, w)
            } else {
                (Op::StructSet as u16, 1 + w, 0)
            }
        }
        17..=20 => {
            let Body::Array(a) = layout.body(key)? else {
                return Err(fail("registry", "type", "expected Array"));
            };
            let w = layout.width(&a.element)?;
            match k {
                17 => (Op::ArrayNew as u16, 1, 1),
                18 => (Op::ArrayLen as u16, 1, 1),
                19 => (Op::ArrayGet as u16, 2, w),
                _ => (Op::ArraySet as u16, 2 + w, 0),
            }
        }
        21 => (Op::ArrayCopy as u16, 5, 0),
        _ => return Err(fail("registry", "operation", "unsupported")),
    };
    Ok((opcode, first, second, pops, pushes))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::wire::irbackend::{Registry, TypeArray};
    #[test]
    fn image_preserves_implementation_order_and_remaps_references() {
        use crate::wire::irbackend::{Implementation, TypeFields, TypeTrait};
        let mut graph = Backend::new();
        let mut registry = Registry::new();
        let mut owner = TypeDeclaration::new();
        owner.identity = "owner".into();
        owner.body = Some(Body::Struct(TypeFields::new()));
        registry.types.push(owner);
        let mut tr = TypeDeclaration::new();
        tr.identity = "trait".into();
        tr.body = Some(Body::Trait(TypeTrait::new()));
        registry.types.push(tr);
        for key in ["z", "a"] {
            let mut imp = Implementation::new();
            imp.identity = key.into();
            imp.owner = "owner".into();
            imp.trait_ = "trait".into();
            imp.methods.push(42);
            registry.implementations.push(imp);
        }
        graph.registry = protobuf::MessageField::some(registry);
        let layout = RegistryLayout::new(&graph).unwrap();
        let function = Function::new();
        let mut functions = BTreeMap::new();
        functions.insert(42, (&function, 7));
        let image = layout.image(&graph, &functions).unwrap();
        assert_eq!(
            image.implementations.iter().map(|x| x.declaration_key.as_str()).collect::<Vec<_>>(),
            vec!["z", "a"]
        );
        assert_eq!(image.implementations[0].owner, layout.ids["owner"]);
        assert_eq!(image.implementations[0].trait_id, layout.ids["trait"]);
        assert_eq!(image.implementations[0].methods, vec![7]);
    }
    #[test]
    fn array_get_retains_image_type_and_element_width() {
        use crate::wire::irbackend::RegistryOperation;
        let mut b = Backend::new();
        let mut r = Registry::new();
        let mut t = TypeDeclaration::new();
        t.identity = "wide".into();
        t.body = Some(Body::Builtin(2));
        r.types.push(t);
        let mut a = TypeDeclaration::new();
        a.identity = "items".into();
        let mut body = TypeArray::new();
        body.element = "wide".into();
        a.body = Some(Body::Array(body));
        r.types.push(a);
        b.registry = protobuf::MessageField::some(r);
        let layout = RegistryLayout::new(&b).unwrap();
        let mut op = RegistryOp::new();
        op.operation = RegistryOperation::ARRAY_GET.into();
        op.type_ = Some("items".into());
        op.member = Some(0);
        assert_eq!(
            lower(&op, &layout, &Function::new(), &BTreeMap::new()).unwrap(),
            (Op::ArrayGet as u16, layout.ids["items"], None, 2, 2)
        );
    }
    #[test]
    fn link_deduplicates_builtins_and_structural_array_aliases() {
        let mut b = Backend::new();
        let mut r = Registry::new();
        for name in ["a", "b"] {
            let mut t = TypeDeclaration::new();
            t.identity = name.into();
            t.body = Some(Body::Builtin(1));
            r.types.push(t);
        }
        for (name, element) in [("x", "a"), ("y", "b")] {
            let mut t = TypeDeclaration::new();
            t.identity = name.into();
            let mut a = TypeArray::new();
            a.element = element.into();
            t.body = Some(Body::Array(a));
            r.types.push(t);
        }
        b.registry = protobuf::MessageField::some(r);
        let layout = RegistryLayout::new(&b).unwrap();
        assert_eq!(layout.types.len(), 2);
        assert_eq!(layout.ids["a"], layout.ids["b"]);
        assert_eq!(layout.ids["x"], layout.ids["y"]);
    }

    #[test]
    fn function_aliases_ignore_parameter_names_but_nominal_structs_stay_distinct() {
        use crate::wire::irbackend::{NamedType, Signature, TypeFields};
        let mut graph = Backend::new();
        let mut registry = Registry::new();
        for key in ["a", "b"] {
            let mut ty = TypeDeclaration::new();
            ty.identity = key.into();
            ty.body = Some(Body::Builtin(2));
            registry.types.push(ty);
        }
        for (key, ty, name) in [("f1", "a", "left"), ("f2", "b", "right")] {
            let mut parameter = NamedType::new();
            parameter.type_ = ty.into();
            parameter.name = Some(name.into());
            let mut signature = Signature::new();
            signature.parameters.push(parameter);
            signature.results.push(ty.into());
            let mut declaration = TypeDeclaration::new();
            declaration.identity = key.into();
            declaration.body = Some(Body::Function(signature));
            registry.types.push(declaration);
        }
        for key in ["object1", "object2"] {
            let mut ty = TypeDeclaration::new();
            ty.identity = key.into();
            ty.name = Some("same name".into());
            ty.body = Some(Body::Struct(TypeFields::new()));
            registry.types.push(ty);
        }
        graph.registry = protobuf::MessageField::some(registry);
        let layout = RegistryLayout::new(&graph).unwrap();
        assert_eq!(layout.ids["f1"], layout.ids["f2"]);
        assert_ne!(layout.ids["object1"], layout.ids["object2"]);
        assert_eq!(layout.width("a").unwrap(), 2);
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ImageNamedType {
    pub type_id: u32,
    pub name: Option<String>,
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ImageSignature {
    pub parameters: Vec<ImageNamedType>,
    pub results: Vec<u32>,
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ImageMethod {
    pub name: Option<String>,
    pub signature: ImageSignature,
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ImageTypeBody {
    Builtin(u32),
    Struct(Vec<ImageNamedType>),
    Array(u32),
    Trait(Vec<ImageMethod>),
    Function(ImageSignature),
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ImageType {
    pub name: Option<String>,
    pub body: ImageTypeBody,
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ImageImplementation {
    pub declaration_key: String,
    pub owner: u32,
    pub trait_id: u32,
    pub methods: Vec<u32>,
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ImageRegistry {
    pub types: Vec<ImageType>,
    pub implementations: Vec<ImageImplementation>,
}
impl RegistryLayout {
    fn image_sig(&self, s: &Signature) -> Result<ImageSignature, AdmissionError> {
        Ok(ImageSignature {
            parameters: s
                .parameters
                .iter()
                .map(|p| Ok(ImageNamedType { type_id: self.id(&p.type_)?, name: p.name.clone() }))
                .collect::<Result<_, AdmissionError>>()?,
            results: s.results.iter().map(|t| self.id(t)).collect::<Result<_, _>>()?,
        })
    }
    pub(crate) fn image(
        &self,
        graph: &Backend,
        functions: &BTreeMap<i32, (&Function, u32)>,
    ) -> Result<ImageRegistry, AdmissionError> {
        let mut types = Vec::new();
        for t in &self.types {
            let body = match t
                .body
                .as_ref()
                .ok_or_else(|| fail("missing", "registry", "type body"))?
            {
                Body::Builtin(id) => ImageTypeBody::Builtin(*id),
                Body::Struct(s) => ImageTypeBody::Struct(
                    s.fields
                        .iter()
                        .map(|f| {
                            Ok(ImageNamedType { type_id: self.id(&f.type_)?, name: f.name.clone() })
                        })
                        .collect::<Result<_, AdmissionError>>()?,
                ),
                Body::Array(a) => ImageTypeBody::Array(self.id(&a.element)?),
                Body::Trait(t) => ImageTypeBody::Trait(
                    t.methods
                        .iter()
                        .map(|m| {
                            Ok(ImageMethod {
                                name: m.name.clone(),
                                signature: self.image_sig(m.signature.as_ref().ok_or_else(
                                    || fail("missing", "registry", "method signature"),
                                )?)?,
                            })
                        })
                        .collect::<Result<_, AdmissionError>>()?,
                ),
                Body::Function(f) => ImageTypeBody::Function(self.image_sig(f)?),
            };
            types.push(ImageType { name: t.name.clone(), body });
        }
        let registry =
            graph.registry.as_ref().ok_or_else(|| fail("missing", "registry", "required"))?;
        let mut implementations = Vec::new();
        for i in &registry.implementations {
            implementations.push(ImageImplementation {
                declaration_key: i.identity.clone(),
                owner: self.id(&i.owner)?,
                trait_id: self.id(&i.trait_)?,
                methods: i
                    .methods
                    .iter()
                    .map(|m| {
                        functions
                            .get(m)
                            .map(|(_, id)| *id)
                            .ok_or_else(|| fail("reference", "registry", "implementation method"))
                    })
                    .collect::<Result<_, _>>()?,
            });
        }
        Ok(ImageRegistry { types, implementations })
    }
}
