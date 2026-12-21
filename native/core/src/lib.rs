use chrono::{DateTime, Datelike, Utc};
use std::{collections::HashMap, sync::OnceLock};
use typst::{
    Library, LibraryExt, World, WorldExt,
    diag::{FileError, FileResult, Severity, SourceDiagnostic},
    foundations::{Bytes, Datetime, Duration},
    syntax::{FileId, RootedPath, Source, VirtualPath, VirtualRoot},
    text::{Font, FontBook},
    utils::LazyHash,
};
use typst_layout::PagedDocument;

pub struct Engine {
    library: LazyHash<Library>,
    book: LazyHash<FontBook>,
    fonts: Vec<Font>,
}

pub struct File {
    pub package: String,
    pub path: String,
    pub data: Vec<u8>,
}

struct Resource {
    data: Bytes,
    source: OnceLock<FileResult<Source>>,
}

struct MemoryWorld<'a> {
    engine: &'a Engine,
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

impl World for MemoryWorld<'_> {
    fn library(&self) -> &LazyHash<Library> {
        &self.engine.library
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
                Ok(Source::new(
                    id,
                    text.trim_start_matches('\u{feff}').to_owned(),
                ))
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

impl MemoryWorld<'_> {
    fn resource(&self, id: FileId) -> FileResult<&Resource> {
        self.files
            .get(id.get())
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

pub enum Format {
    Pdf,
    Png,
    Svg,
}
pub struct Output {
    pub artifacts: Vec<Vec<u8>>,
    pub diagnostics: Vec<Diagnostic>,
}

impl Engine {
    pub fn new(custom: Vec<Vec<u8>>) -> Result<Self, String> {
        let mut fonts = Vec::new();
        for (index, bytes) in custom.into_iter().enumerate() {
            let count = fonts.len();
            fonts.extend(Font::iter(Bytes::new(bytes)));
            if fonts.len() == count {
                return Err(format!("Invalid font at index {index}"));
            }
        }
        for bytes in typst_assets::fonts() {
            fonts.extend(Font::iter(Bytes::new(bytes)));
        }
        Ok(Self {
            library: LazyHash::new(Library::default()),
            book: LazyHash::new(FontBook::from_fonts(&fonts)),
            fonts,
        })
    }

    pub fn compile(&self, entry: &str, input: Vec<File>, format: Format) -> Result<Output, String> {
        let mut files = HashMap::new();
        for file in input {
            let key = path(&file.package, &file.path)?;
            let resource = Resource {
                data: Bytes::new(file.data),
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
        let world = MemoryWorld {
            engine: self,
            files,
            entry: main.intern(),
            now: Utc::now(),
        };
        let result = typst::compile::<PagedDocument>(&world);
        let mut diagnostics: Vec<_> = result
            .warnings
            .iter()
            .map(|d| world.diagnostic(d))
            .collect();
        let exported = result.output.and_then(|doc| match format {
            Format::Pdf => typst_pdf::pdf(&doc, &Default::default()).map(|pdf| vec![pdf]),
            Format::Svg => Ok(doc
                .pages()
                .iter()
                .map(|p| typst_svg::svg(p, &Default::default()).into_bytes())
                .collect()),
            Format::Png => doc
                .pages()
                .iter()
                .map(|p| {
                    let size = p.frame.size();
                    if size.x.to_pt().max(size.y.to_pt()) > 32000.0
                        || size.x.to_pt() * size.y.to_pt() > 16_000_000.0
                    {
                        typst::diag::bail!(typst::syntax::Span::detached(), "PNG page too large")
                    }
                    typst_render::render(p, &Default::default())
                        .encode_png()
                        .map_err(|e| {
                            [typst::diag::error!(
                                typst::syntax::Span::detached(),
                                "PNG encoding failed: {}",
                                e
                            )]
                            .into()
                        })
                })
                .collect(),
        });
        let artifacts = exported.unwrap_or_else(|errors| {
            diagnostics.extend(errors.iter().map(|d| world.diagnostic(d)));
            vec![]
        });
        comemo::evict(5);
        Ok(Output {
            artifacts,
            diagnostics,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn file(name: &str, data: &str) -> File {
        File {
            package: String::new(),
            path: name.into(),
            data: data.as_bytes().to_vec(),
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
        let engine = Engine::new(vec![]).unwrap();
        assert!(
            engine
                .compile("x", vec![file("x", ""), file("x", "")], Format::Pdf)
                .is_err()
        );
    }

    #[test]
    fn builtin_fonts_and_custom_collections() {
        assert!(Engine::new(vec![vec![]]).is_err());
        let font = typst_assets::fonts().next().unwrap();
        let engine = Engine::new(vec![font.to_vec()]).unwrap();
        assert!(engine.fonts.len() > 1);
        assert_eq!(engine.fonts[0].data().as_slice(), font);
    }

    #[test]
    fn date_respects_offset() {
        let engine = Engine::new(vec![]).unwrap();
        let world = MemoryWorld {
            engine: &engine,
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
        let engine = Engine::new(vec![]).unwrap();
        let output = engine
            .compile("x", vec![file("x", "#oops")], Format::Pdf)
            .unwrap();
        assert!(output.artifacts.is_empty());
        assert_eq!(output.diagnostics[0].range, [1, 2, 1, 6]);
        let ok = engine
            .compile("x", vec![file("x", "\u{feff}Hello")], Format::Pdf)
            .unwrap();
        assert!(ok.artifacts[0].starts_with(b"%PDF-"));
    }
}
