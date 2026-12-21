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
use typst_java_core::{Diagnostic, Engine, File, Format};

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

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_abiVersion(_: EnvUnowned, _: JClass) -> i32 {
    1
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_create(
    mut raw: EnvUnowned,
    _: JClass,
    fonts: Rows,
) -> i64 {
    raw.with_env(|env| -> Result<_> {
        let data = (0..fonts.len(env)?)
            .map(|i| row(env, &fonts, i))
            .collect::<Result<_>>()?;
        let engine = Engine::new(data).map_err(|e| invalid(env, &e))?;
        let id = NEXT.fetch_add(1, Ordering::Relaxed);
        ENGINES.lock().unwrap().insert(id, Arc::new(engine));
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
        drop(removed);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_typstjava_NativeBridge_compile(
    mut raw: EnvUnowned,
    _: JClass,
    id: i64,
    kind: i32,
    entry: JByteArray,
    packages: Rows,
    paths: Rows,
    contents: Rows,
) -> jobjectArray {
    raw.with_env(|env| -> Result<_> {
        let engine = ENGINES.lock().unwrap().get(&id).cloned();
        let engine = engine
            .ok_or_else(|| reject(env, "java/lang/IllegalStateException", "Engine closed"))?;
        let format = match kind {
            0 => Format::Pdf,
            1 => Format::Png,
            2 => Format::Svg,
            _ => return Err(invalid(env, "Invalid format")),
        };
        let count = paths.len(env)?;
        if packages.len(env)? != count || contents.len(env)? != count {
            return Err(invalid(env, "File array length mismatch"));
        }
        let entry = text(env, env.convert_byte_array(&entry)?)?;
        let mut files = Vec::with_capacity(count);
        for i in 0..count {
            let package = row(env, &packages, i)?;
            let path = row(env, &paths, i)?;
            files.push(File {
                package: text(env, package)?,
                path: text(env, path)?,
                data: row(env, &contents, i)?,
            });
        }
        let result = engine
            .compile(&entry, files, format)
            .map_err(|s| invalid(env, &s))?;
        let rows = Rows::new(env, result.artifacts.len() + 1, JByteArray::null())?;
        for (i, data) in std::iter::once(metadata(&result.diagnostics))
            .chain(result.artifacts)
            .enumerate()
        {
            let array = env.byte_array_from_slice(&data)?;
            rows.set_element(env, i, &array)?;
            env.delete_local_ref(array);
        }
        Ok(rows.into_raw())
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
