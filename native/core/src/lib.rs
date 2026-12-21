mod cache;
mod document;
mod inputs;
mod packages;
use chrono::{DateTime, Datelike, Utc};
pub use document::Document;
pub use packages::unpack;
use std::sync::{
    Arc, LazyLock, Mutex, Weak,
    atomic::{AtomicBool, Ordering},
};
use std::{collections::HashMap, sync::OnceLock};
use typst::{
    Library, LibraryExt, World, WorldExt,
    diag::{FileError, FileResult, Severity, SourceDiagnostic},
    foundations::{Binding, Bytes, Datetime, Duration, sys},
    syntax::{FileId, RootedPath, Source, VirtualPath, VirtualRoot},
    text::{Font, FontBook, FontFamily, FontList, TextElem},
    utils::LazyHash,
};
use typst_layout::PagedDocument;

pub struct Engine {
    library: LazyHash<Library>,
    book: LazyHash<FontBook>,
    fonts: Vec<Font>,
    _shared: Vec<Arc<Vec<Font>>>,
    project: Vec<File>,
    pub cache: cache::Cache,
}

#[derive(Clone)]
pub struct File {
    pub package: String,
    pub path: String,
    pub data: Bytes,
}

impl File {
    pub fn new(package: String, path: String, data: Vec<u8>) -> Self {
        Self {
            package,
            path,
            data: Bytes::new(data),
        }
    }
}
struct Resource {
    used: AtomicBool,
    data: Bytes,
    source: OnceLock<FileResult<Source>>,
}

struct MemoryWorld {
    engine: Arc<Engine>,
    configured: Option<LazyHash<Library>>,
    files: HashMap<RootedPath, Resource>,
    entry: FileId,
    now: DateTime<Utc>,
}

fn path(package: &str, name: &str) -> Result<RootedPath, String> {
    if name.contains(['\\', ':', '\0'])
        || name.split('/').any(|part| matches!(part, "" | "." | ".."))
    {
        return Err(format!("Invalid virtual path: {name}"));
    }
    let root = if package.is_empty() {
        VirtualRoot::Project
    } else {
        VirtualRoot::Package(
            package
                .parse()
                .map_err(|_| format!("Invalid package: {package}"))?,
        )
    };
    Ok(RootedPath::new(
        root,
        VirtualPath::new(name).map_err(|e| e.to_string())?,
    ))
}

impl World for MemoryWorld {
    fn library(&self) -> &LazyHash<Library> {
        self.configured.as_ref().unwrap_or(&self.engine.library)
    }
    fn book(&self) -> &LazyHash<FontBook> {
        &self.engine.book
    }
    fn main(&self) -> FileId {
        self.entry
    }
    fn font(&self, index: usize) -> Option<Font> {
        self.engine.fonts.get(index).cloned()
    }
    fn file(&self, id: FileId) -> FileResult<Bytes> {
        Ok(self.resource(id)?.data.clone())
    }
    fn source(&self, id: FileId) -> FileResult<Source> {
        let file = self.resource(id)?;
        file.source
            .get_or_init(|| {
                let text = std::str::from_utf8(&file.data).map_err(|_| FileError::InvalidUtf8)?;
                Ok(self
                    .engine
                    .cache
                    .parse(id, text.strip_prefix('\u{feff}').unwrap_or(text)))
            })
            .clone()
    }
    fn today(&self, offset: Option<Duration>) -> Option<Datetime> {
        let secs = offset.map_or(0, |d| d.seconds() as i64);
        let date = self
            .now
            .checked_add_signed(chrono::Duration::try_seconds(secs)?)?;
        Datetime::from_ymd(date.year(), date.month() as u8, date.day() as u8)
    }
}

pub struct Diagnostic {
    pub error: bool,
    pub message: String,
    pub file: String,
    pub range: [usize; 4],
    pub hints: Vec<String>,
    pub trace: Vec<String>,
}

impl MemoryWorld {
    fn resource(&self, id: FileId) -> FileResult<&Resource> {
        self.files
            .get(id.get())
            .inspect(|r| r.used.store(true, Ordering::Relaxed))
            .ok_or_else(|| FileError::NotFound(id.get().vpath().get_with_slash().into()))
    }

    fn diagnostic(&self, d: &SourceDiagnostic) -> Diagnostic {
        let file = d
            .span
            .id()
            .map(|id| {
                let p = id.get();
                let name = p.vpath().get_without_slash();
                match p.root() {
                    VirtualRoot::Project => name.to_owned(),
                    VirtualRoot::Package(pkg) => format!("{pkg}/{name}"),
                }
            })
            .unwrap_or_default();
        let range = (|| {
            let src = self.source(d.span.id()?).ok()?;
            let r = self.range(d.span)?;
            let pos = |b| {
                let lines = src.lines();
                let line = lines.byte_to_line(b)?;
                let col = lines
                    .byte_to_utf16(b)?
                    .checked_sub(lines.byte_to_utf16(lines.line_to_byte(line)?)?)?;
                Some((line + 1, col + 1))
            };
            let (l, c) = pos(r.start)?;
            let (el, ec) = pos(r.end)?;
            Some([l, c, el, ec])
        })()
        .unwrap_or_default();
        Diagnostic {
            error: d.severity == Severity::Error,
            message: d.message.to_string(),
            file,
            range,
            hints: d.hints.iter().map(|h| h.v.to_string()).collect(),
            trace: d.trace.iter().map(|t| t.v.to_string()).collect(),
        }
    }
}

pub struct Output {
    pub artifacts: Vec<Vec<u8>>,
    pub diagnostics: Vec<Diagnostic>,
}

impl Document {
    pub fn dependencies(&self) -> Vec<Vec<u8>> {
        let mut names: Vec<_> = self
            .world
            .files
            .iter()
            .filter(|(_, r)| r.used.load(Ordering::Relaxed))
            .map(|(path, _)| {
                let name = path.vpath().get_without_slash();
                match path.root() {
                    VirtualRoot::Project => name.as_bytes().to_vec(),
                    VirtualRoot::Package(pkg) => format!("{pkg}/{name}").into_bytes(),
                }
            })
            .collect();
        names.sort();
        names
    }
}

// Keep shared font faces alive only while an engine uses them.
fn shared_fonts(data: Vec<u8>) -> Arc<Vec<Font>> {
    static FACES: Mutex<Vec<Weak<Vec<Font>>>> = Mutex::new(Vec::new());
    let mut faces = FACES.lock().unwrap();
    faces.retain(|w| w.strong_count() > 0);
    if let Some(found) = faces
        .iter()
        .filter_map(Weak::upgrade)
        .find(|set| set[0].data().as_slice() == data)
    {
        return found;
    }
    let set = Arc::new(Font::iter(Bytes::new(data)).collect::<Vec<_>>());
    if !set.is_empty() {
        faces.push(Arc::downgrade(&set));
    }
    set
}

impl Engine {
    pub fn new(
        custom: Vec<Vec<u8>>,
        aliases: Vec<String>,
        limit: usize,
    ) -> Result<Arc<Self>, String> {
        Self::configured(custom, aliases, limit, vec![], vec![])
    }
    pub fn configured(
        custom: Vec<Vec<u8>>,
        aliases: Vec<String>,
        limit: usize,
        defaults: Vec<String>,
        project: Vec<File>,
    ) -> Result<Arc<Self>, String> {
        let mut fonts = Vec::new();
        let mut shared = Vec::new();
        for (index, bytes) in custom.into_iter().enumerate() {
            let count = fonts.len();
            let faces = shared_fonts(bytes);
            fonts.extend(faces.iter().cloned());
            shared.push(faces);
            if fonts.len() == count {
                return Err(format!("Invalid font at index {index}"));
            }
        }
        static BUILTIN: LazyLock<Vec<Font>> = LazyLock::new(|| {
            typst_assets::fonts()
                .flat_map(|b| Font::iter(Bytes::new(b)))
                .collect()
        });
        fonts.extend(BUILTIN.iter().cloned());
        let mut book = FontBook::from_fonts(&fonts);
        if !aliases.len().is_multiple_of(2) {
            return Err("Missing alias target".into());
        }
        for pair in aliases.chunks_exact(2) {
            let indices: Vec<_> = book
                .families()
                .filter(|(family, _)| family.eq_ignore_ascii_case(&pair[1]))
                .flat_map(|(_, ids)| ids)
                .collect();
            if indices.is_empty() {
                return Err(format!("Unknown font family: {}", pair[1]));
            }
            for i in indices {
                let mut info = fonts[i].info().clone();
                info.family = pair[0].as_str().into();
                book.push(info);
                fonts.push(fonts[i].clone());
            }
        }
        let mut library = Library::default();
        if !defaults.is_empty() {
            let mut families = Vec::new();
            for family in defaults {
                if !book.contains_family(&family.to_lowercase()) {
                    return Err(format!("Unknown default font: {family}"));
                }
                families.push(FontFamily::new(&family));
            }
            library.styles.set(TextElem::font, FontList(families));
        }
        Ok(Arc::new(Self {
            _shared: shared,
            project,
            library: LazyHash::new(library),
            book: LazyHash::new(book),
            fonts,
            cache: cache::Cache::new(limit),
        }))
    }

    pub fn families(&self) -> Vec<Vec<u8>> {
        self.book
            .families()
            .map(|(s, _)| s.as_bytes().to_vec())
            .collect()
    }

    pub fn coverage(&self, family: &str) -> Result<Vec<u8>, String> {
        let mut bits = vec![0u8; 0x110000 / 8];
        let mut found = false;
        for (name, indices) in self.book.families() {
            if !family.is_empty() && !name.eq_ignore_ascii_case(family) {
                continue;
            }
            found = true;
            for i in indices {
                for code in self.fonts[i]
                    .info()
                    .coverage
                    .iter()
                    .filter(|&c| c < 0x110000)
                {
                    bits[code as usize / 8] |= 1 << (code % 8);
                }
            }
        }
        if !found {
            return Err(format!("Unknown family: {family}"));
        }
        Ok(bits)
    }
    pub fn retained_bytes(&self) -> [u64; 2] {
        let fonts = self
            .fonts
            .iter()
            .map(|f| (f.data().as_slice().as_ptr(), f.data().len() as u64))
            .collect::<HashMap<_, _>>();
        [
            fonts.values().sum(),
            self.project.iter().map(|f| f.data.len() as u64).sum(),
        ]
    }
    pub fn clear(&self) {
        self.cache.clear();
        comemo::evict(0);
    }

    pub fn compile(
        self: &Arc<Self>,
        entry: &str,
        input: Vec<File>,
        bindings: &[u8],
    ) -> Result<(Option<Document>, Vec<Diagnostic>), String> {
        self.layout(entry, input, bindings, false)
    }
    pub fn check(self: &Arc<Self>, entry: &str, data: Vec<u8>) -> Result<Vec<Diagnostic>, String> {
        let world = self.world(
            entry,
            vec![File {
                package: String::new(),
                path: entry.to_owned(),
                data: Bytes::new(data),
            }],
            &[],
            false,
        )?;
        let source = world.source(world.main()).map_err(|e| e.to_string())?;
        let (errors, warnings) = source.root().errors_and_warnings();
        Ok(errors
            .into_iter()
            .chain(warnings)
            .map(|e| world.diagnostic(&e.into()))
            .collect())
    }
    fn world(
        self: &Arc<Self>,
        entry: &str,
        input: Vec<File>,
        bindings: &[u8],
        project: bool,
    ) -> Result<MemoryWorld, String> {
        let configured = if bindings.is_empty() {
            None
        } else {
            // Copy on write only the global scope. Both paths to sys.inputs
            // must observe this request's dictionary.
            let mut lib = (*self.library).clone();
            let slot = lib
                .global
                .scope_mut()
                .get_mut("sys")
                .ok_or("Missing sys module")?;
            *slot = Binding::detached(sys::module(inputs::decode(bindings)?));
            lib.std = Binding::detached(lib.global.clone());
            Some(LazyHash::new(lib))
        };
        let mut files = HashMap::new();
        let base = if project {
            self.project.as_slice()
        } else {
            &[]
        };
        for file in input.into_iter().chain(base.iter().cloned()) {
            let key = path(&file.package, &file.path)?;
            let resource = Resource {
                used: AtomicBool::new(false),
                data: file.data,
                source: OnceLock::new(),
            };
            if files.insert(key, resource).is_some() {
                return Err("Duplicate file".into());
            }
        }
        let main = path("", entry)?;
        if !files.contains_key(&main) {
            return Err("Missing entry".into());
        }
        Ok(MemoryWorld {
            engine: self.clone(),
            configured,
            files,
            entry: main.intern(),
            now: Utc::now(),
        })
    }

    pub fn layout(
        self: &Arc<Self>,
        entry: &str,
        input: Vec<File>,
        bindings: &[u8],
        project: bool,
    ) -> Result<(Option<Document>, Vec<Diagnostic>), String> {
        let world = self.world(entry, input, bindings, project)?;
        let result = typst::compile::<PagedDocument>(&world);
        let mut diagnostics: Vec<_> = result
            .warnings
            .iter()
            .map(|d| world.diagnostic(d))
            .collect();
        let doc = match result.output {
            Ok(paged) => Some(Document { world, paged }),
            Err(errors) => {
                diagnostics.extend(errors.iter().map(|d| world.diagnostic(d)));
                None
            }
        };
        comemo::evict(5);
        Ok((doc, diagnostics))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn file(name: &str, data: &str) -> File {
        File {
            package: String::new(),
            path: name.into(),
            data: Bytes::new(data.as_bytes().to_vec()),
        }
    }

    #[test]
    fn virtual_paths_are_canonical() {
        for name in [
            "", ".", "..", "x/../y", "/test", "c:/a", "a\\b", "a//b", "a\0b",
        ] {
            assert!(path("", name).is_err());
        }
        assert!(path("invalid", "file").is_err());
        assert_ne!(
            path("@local/pkg:1.0.0", "文件").unwrap(),
            path("", "文件").unwrap()
        );
    }

    #[test]
    fn duplicate_files_are_rejected() {
        let engine = Engine::new(vec![], vec![], 1024).unwrap();
        assert!(
            engine
                .compile("x", vec![file("x", ""), file("x", "")], &[])
                .is_err()
        );
    }

    #[test]
    fn builtin_fonts_and_custom_collections() {
        assert!(Engine::new(vec![vec![]], vec![], 1024).is_err());
        let font = typst_assets::fonts().next().unwrap();
        let engine = Engine::new(vec![font.to_vec()], vec![], 1024).unwrap();
        assert!(engine.fonts.len() > 1);
        assert_eq!(engine.fonts[0].data().as_slice(), font);
    }

    #[test]
    fn date_respects_offset() {
        let engine = Engine::new(vec![], vec![], 1024).unwrap();
        let world = MemoryWorld {
            engine,
            configured: None,
            files: HashMap::new(),
            entry: path("", "main.typ").unwrap().intern(),
            now: "2025-12-31T23:59:00Z".parse().unwrap(),
        };
        assert_eq!(world.today(None), Datetime::from_ymd(2025, 12, 31));
        assert_eq!(
            world.today(Some(Duration::construct(3600, 0, 0, 0, 0))),
            Datetime::from_ymd(2026, 1, 1)
        );
    }

    #[test]
    fn errors_do_not_affect_subsequent_compilation() {
        let engine = Engine::new(vec![], vec![], 1024).unwrap();
        let output = engine.compile("x", vec![file("x", "#oops")], &[]).unwrap();
        assert!(output.0.is_none());
        assert_eq!(output.1[0].range, [1, 2, 1, 6]);
        let ok = engine
            .compile("x", vec![file("x", "\u{feff}Hello")], &[])
            .unwrap();
        assert!(
            ok.0.unwrap().export(0, 0, 0, 144, &[]).unwrap().artifacts[0].starts_with(b"%PDF-")
        );
    }
    #[test]
    fn fonts_share_data_but_aliases_stay_local() {
        let bytes = typst_assets::fonts().next().unwrap().to_vec();
        let a = Engine::new(
            vec![bytes.clone()],
            vec!["Body".into(), "Libertinus Serif".into()],
            512,
        )
        .unwrap();
        let b = Engine::new(vec![bytes], vec![], 512).unwrap();
        assert!(Arc::ptr_eq(&a._shared[0], &b._shared[0]));
        assert!(a.coverage("Body").is_ok());
        assert!(b.coverage("Body").is_err());
    }

    #[test]
    fn syntax_validation_does_not_evaluate_inputs() {
        let engine = Engine::new(vec![], vec![], 1024).unwrap();
        assert!(
            engine
                .check("x", b"#sys.inputs.missing".to_vec())
                .unwrap()
                .is_empty()
        );
        assert!(engine.check("x", b"#let a = (".to_vec()).unwrap()[0].error);
        assert!(engine.check("x", vec![255]).is_err());
    }
}
