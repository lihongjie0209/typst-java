use jni::{
    Env, EnvUnowned,
    errors::{Error, Result, ThrowRuntimeExAndDefault},
    objects::{JByteArray, JClass, JObjectArray},
    sys::jobjectArray,
};
use std::{
    collections::HashMap,
    sync::{
        Arc, LazyLock, Mutex,
        atomic::{AtomicI64, Ordering},
    },
};
use typst_java_core::{Diagnostic, Document, Engine, File};

type Rows<'a> = JObjectArray<'a, JByteArray<'a>>;
static ENGINES: LazyLock<Mutex<HashMap<i64, Arc<Engine>>>> = LazyLock::new(Default::default);
static NEXT: AtomicI64 = AtomicI64::new(1);

fn reject(env: &mut Env, class: &str, message: &str) -> Error {
    env.throw_new(
        jni::strings::JNIString::from(class),
        jni::strings::JNIString::from(message),
    )
    .err()
    .unwrap_or(Error::JavaException)
}
fn invalid(env: &mut Env, message: &str) -> Error {
    reject(env, "java/lang/IllegalArgumentException", message)
}

fn row(env: &mut Env, rows: &Rows, index: usize) -> Result<Vec<u8>> {
    let array = rows.get_element(env, index)?;
    let bytes = env.convert_byte_array(&array)?;
    env.delete_local_ref(array);
    Ok(bytes)
}
fn text(env: &mut Env, bytes: Vec<u8>) -> Result<String> {
    String::from_utf8(bytes).map_err(|_| invalid(env, "Invalid UTF-8"))
}

// Row zero contains big-endian counts and UTF-8 fields, followed by one row per artifact.
fn metadata(diagnostics: &[Diagnostic]) -> Vec<u8> {
    fn number(out: &mut Vec<u8>, n: usize) {
        out.extend((n as u32).to_be_bytes())
    }
    fn string(out: &mut Vec<u8>, s: &str) {
        number(out, s.len());
        out.extend(s.as_bytes())
    }
    let mut out = vec![];
    number(&mut out, diagnostics.len());
    for d in diagnostics {
        out.push(d.error as u8);
        string(&mut out, &d.message);
        string(&mut out, &d.file);
        for n in d.range {
            number(&mut out, n)
        }
        for list in [&d.hints, &d.trace] {
            number(&mut out, list.len());
            for s in list {
                string(&mut out, s)
            }
        }
    }
    out
}

static DOCUMENTS: LazyLock<Mutex<HashMap<i64, Arc<Document>>>> = LazyLock::new(Default::default);

fn engine(env: &mut Env, id: i64) -> Result<Arc<Engine>> {
    let value = ENGINES.lock().unwrap().get(&id).cloned();
    value.ok_or_else(|| reject(env, "java/lang/IllegalStateException", "Engine closed"))
}
fn document(env: &mut Env, id: i64) -> Result<Arc<Document>> {
    let value = DOCUMENTS.lock().unwrap().get(&id).cloned();
    value.ok_or_else(|| reject(env, "java/lang/IllegalStateException", "Document closed"))
}
fn files(env: &mut Env, packages: Rows, paths: Rows, contents: Rows) -> Result<Vec<File>> {
    let count = paths.len(env)?;
    if packages.len(env)? != count || contents.len(env)? != count {
        return Err(invalid(env, "File array length mismatch"));
    }
    let mut out = Vec::with_capacity(count);
    for i in 0..count {
        let package = row(env, &packages, i)?;
        let path = row(env, &paths, i)?;
        out.push(File::new(
            text(env, package)?,
            text(env, path)?,
            row(env, &contents, i)?,
        ));
    }
    Ok(out)
}

fn strings(env: &mut Env, values: &Rows) -> Result<Vec<String>> {
    (0..values.len(env)?)
        .map(|i| {
            let bytes = row(env, values, i)?;
            text(env, bytes)
        })
        .collect()
}
fn output(env: &mut Env, values: Vec<Vec<u8>>) -> Result<jobjectArray> {
    let rows = Rows::new(env, values.len(), JByteArray::null())?;
    for (i, data) in values.into_iter().enumerate() {
        let array = env.byte_array_from_slice(&data)?;
        rows.set_element(env, i, &array)?;
        env.delete_local_ref(array);
    }
    Ok(rows.into_raw())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_abiVersion(_: EnvUnowned, _: JClass) -> i32 {
    3
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_create(
    mut raw: EnvUnowned,
    _: JClass,
    fonts: Rows,
    aliases: Rows,
    limit: i32,
    defaults: Rows,
    packages: Rows,
    paths: Rows,
    contents: Rows,
) -> i64 {
    raw.with_env(|env| -> Result<_> {
        let data = (0..fonts.len(env)?)
            .map(|i| row(env, &fonts, i))
            .collect::<Result<_>>()?;
        let limit = usize::try_from(limit).map_err(|_| invalid(env, "Negative cache limit"))?;
        let engine = Engine::configured(
            data,
            strings(env, &aliases)?,
            limit,
            strings(env, &defaults)?,
            files(env, packages, paths, contents)?,
        )
        .map_err(|e| invalid(env, &e))?;
        let id = NEXT.fetch_add(1, Ordering::Relaxed);
        ENGINES.lock().unwrap().insert(id, engine);
        Ok(id)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_destroy(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
) {
    raw.with_env(|_| -> Result<()> {
        let removed = ENGINES.lock().unwrap().remove(&id);
        let doc = DOCUMENTS.lock().unwrap().remove(&id);
        drop((removed, doc));
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_layout(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
    entry: JByteArray,
    packages: Rows,
    paths: Rows,
    contents: Rows,
    inputs: JByteArray,
    project: bool,
) -> jobjectArray {
    raw.with_env(|env| -> Result<_> {
        let engine = engine(env, id)?;
        let entry = text(env, env.convert_byte_array(&entry)?)?;
        let files = files(env, packages, paths, contents)?;
        let (doc, diagnostics) = engine
            .layout(&entry, files, &env.convert_byte_array(&inputs)?, project)
            .map_err(|s| invalid(env, &s))?;
        let mut rows = vec![metadata(&diagnostics)];
        if let Some(doc) = doc {
            let id = NEXT.fetch_add(1, Ordering::Relaxed);
            rows.push(doc.describe(id));
            let result = output(env, rows)?;
            DOCUMENTS.lock().unwrap().insert(id, Arc::new(doc));
            Ok(result)
        } else {
            output(env, rows)
        }
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_export(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
    kind: i32,
    start: i32,
    end: i32,
    dpi: i32,
    options: Rows,
) -> jobjectArray {
    raw.with_env(|env| -> Result<_> {
        let doc = document(env, id)?;
        let result = doc
            .export(
                kind,
                start as usize,
                end as usize,
                dpi,
                &strings(env, &options)?,
            )
            .map_err(|s| invalid(env, &s))?;
        let mut rows = result.artifacts;
        rows.insert(0, metadata(&result.diagnostics));
        output(env, rows)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_query(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
    selector: JByteArray,
) -> jobjectArray {
    raw.with_env(|env| -> Result<_> {
        let doc = document(env, id)?;
        let query = text(env, env.convert_byte_array(&selector)?)?;
        let rows = if query.is_empty() {
            doc.headings()
        } else {
            vec![doc.query(&query).map_err(|e| invalid(env, &e))?]
        };
        output(env, rows)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_fonts(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
) -> jobjectArray {
    raw.with_env(|env| -> Result<_> {
        let rows = engine(env, id)?.families();
        output(env, rows)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_cache(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
    clear: bool,
) -> jni::sys::jbyteArray {
    raw.with_env(|env| -> Result<_> {
        let engine = engine(env, id)?;
        if clear {
            engine.clear()
        }
        let mut data = engine.cache.stats();
        for size in engine.retained_bytes() {
            data.extend(size.to_be_bytes());
        }
        Ok(env.byte_array_from_slice(&data)?.into_raw())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_unpack(
    mut raw: EnvUnowned,
    _: JClass,
    data: JByteArray,
) -> jobjectArray {
    raw.with_env(|env| -> Result<_> {
        let rows = typst_java_core::unpack(&env.convert_byte_array(&data)?)
            .map_err(|e| invalid(env, &e))?;
        output(env, rows)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_check(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
    entry: JByteArray,
    data: JByteArray,
) -> jobjectArray {
    raw.with_env(|env| -> Result<_> {
        let name = text(env, env.convert_byte_array(&entry)?)?;
        let diagnostics = engine(env, id)?
            .check(&name, env.convert_byte_array(&data)?)
            .map_err(|e| invalid(env, &e))?;
        output(env, vec![metadata(&diagnostics), vec![]])
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_dependencies(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
) -> jobjectArray {
    raw.with_env(|env| -> Result<_> {
        let rows = document(env, id)?.dependencies();
        output(env, rows)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_coverage(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
    name: JByteArray,
) -> jni::sys::jbyteArray {
    raw.with_env(|env| -> Result<_> {
        let name = text(env, env.convert_byte_array(&name)?)?;
        let bits = engine(env, id)?
            .coverage(&name)
            .map_err(|e| invalid(env, &e))?;
        Ok(env.byte_array_from_slice(&bits)?.into_raw())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_metadata_has_only_count() {
        assert_eq!(metadata(&[]), 0_u32.to_be_bytes());
    }

    #[test]
    fn diagnostics_use_standard_utf8_byte_lengths() {
        let data = metadata(&[Diagnostic {
            error: true,
            message: "中\0😀".into(),
            file: String::new(),
            range: [1, 2, 3, 4],
            hints: vec!["hint".into()],
            trace: vec![],
        }]);
        assert_eq!(&data[..9], &[0, 0, 0, 1, 1, 0, 0, 0, 8]);
        assert_eq!(&data[9..17], "中\0😀".as_bytes());
        assert_eq!(&data[17..21], &[0; 4]);
        assert_eq!(
            &data[21..37],
            &[0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, 3, 0, 0, 0, 4]
        );
        assert_eq!(&data[37..], b"\0\0\0\x01\0\0\0\x04hint\0\0\0\0");
    }
}
