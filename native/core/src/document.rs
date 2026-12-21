use super::*;
use chrono::Timelike;
use std::num::NonZeroUsize;
use typst::foundations::{Label, NativeElement, Selector, Smart, StyleChain};
use typst::introspection::{Introspector, MetadataElem};
use typst::layout::PageRanges;
use typst::model::{FigureElem, HeadingElem};
use typst_pdf::{PdfOptions, PdfStandard as S, PdfStandards, Timestamp};

pub struct Document {
    pub(super) world: MemoryWorld,
    pub(super) paged: PagedDocument,
}

fn pdf_settings(options: &[String], start: usize, end: usize) -> Result<PdfOptions, String> {
    let mut pdf = PdfOptions::default();
    if start > 0 {
        pdf.page_ranges = Some(PageRanges::new(vec![
            NonZeroUsize::new(start)..=NonZeroUsize::new(end),
        ]))
    }
    if options.is_empty() {
        return Ok(pdf);
    }
    let [standards, ident, creator, date, tagged, pretty] = options else {
        return Err("Malformed PDF options".into());
    };
    let list = standards
        .split(',')
        .filter(|s| !s.is_empty())
        .map(|s| {
            Ok(match s {
                "PDF_1_4" => S::V_1_4,
                "PDF_1_5" => S::V_1_5,
                "PDF_1_6" => S::V_1_6,
                "PDF_1_7" => S::V_1_7,
                "PDF_2_0" => S::V_2_0,
                "PDF_A_1A" => S::A_1a,
                "PDF_A_1B" => S::A_1b,
                "PDF_A_2A" => S::A_2a,
                "PDF_A_2B" => S::A_2b,
                "PDF_A_2U" => S::A_2u,
                "PDF_A_3A" => S::A_3a,
                "PDF_A_3B" => S::A_3b,
                "PDF_A_3U" => S::A_3u,
                "PDF_A_4" => S::A_4,
                "PDF_A_4F" => S::A_4f,
                "PDF_A_4E" => S::A_4e,
                "PDF_UA_1" => S::Ua_1,
                _ => return Err("Unknown PDF standard"),
            })
        })
        .collect::<Result<Vec<_>, _>>()?;
    pdf.standards = PdfStandards::new(&list).map_err(|e| e.message().to_string())?;
    pdf.tagged = tagged == "true";
    pdf.pretty = pretty == "true";
    if !pdf.tagged && standards.contains("UA_1") {
        return Err("PDF/UA requires tagging".into());
    }
    if !ident.is_empty() {
        pdf.ident = Smart::Custom(ident.clone())
    }
    if !creator.is_empty() {
        pdf.creator = Smart::Custom(Some(creator.clone()))
    }
    if !date.is_empty() {
        let t = DateTime::from_timestamp(date.parse().map_err(|_| "Invalid timestamp")?, 0)
            .ok_or("Invalid timestamp")?;
        pdf.timestamp = Some(Timestamp::new_utc(
            Datetime::from_ymd_hms(
                t.year(),
                t.month() as u8,
                t.day() as u8,
                t.hour() as u8,
                t.minute() as u8,
                t.second() as u8,
            )
            .ok_or("Timestamp out of range")?,
        ));
    }
    Ok(pdf)
}

impl Document {
    pub fn describe(&self, id: i64) -> Vec<u8> {
        let mut buf = id.to_be_bytes().to_vec();
        for page in self.paged.pages() {
            let size = page.frame.size();
            buf.extend(size.x.to_pt().to_be_bytes());
            buf.extend(size.y.to_pt().to_be_bytes());
        }
        buf
    }

    pub fn query(&self, selector: &str) -> Result<Vec<u8>, String> {
        let sel = match selector {
            "heading" => HeadingElem::ELEM.select(),
            "metadata" => MetadataElem::ELEM.select(),
            "figure" => FigureElem::ELEM.select(),
            _ => {
                let name = selector
                    .strip_prefix('<')
                    .and_then(|s| s.strip_suffix('>'))
                    .ok_or("Use heading, metadata, figure or <label>")?;
                Selector::Label(
                    Label::new(typst::utils::PicoStr::intern(name)).ok_or("Invalid label")?,
                )
            }
        };
        let matches = self.paged.introspector().query(&sel);
        serde_json::to_vec(&matches[..]).map_err(|e| e.to_string())
    }

    pub fn headings(&self) -> Vec<Vec<u8>> {
        let intro = self.paged.introspector();
        intro
            .query(&HeadingElem::ELEM.select())
            .iter()
            .map(|elem| {
                let h = elem.to_packed::<HeadingElem>().unwrap();
                let mut bytes = (h.resolve_level(StyleChain::default()).get() as u32)
                    .to_be_bytes()
                    .to_vec();
                let page = elem
                    .location()
                    .and_then(|loc| intro.page(loc))
                    .map_or(0, NonZeroUsize::get);
                bytes.extend((page as u32).to_be_bytes());
                bytes.extend(h.body.plain_text().as_bytes());
                bytes
            })
            .collect()
    }

    // Page ranges are one-based inclusive. (0,0) requests every page.
    pub fn export(
        &self,
        kind: i32,
        start: usize,
        end: usize,
        dpi: i32,
        options: &[String],
    ) -> Result<Output, String> {
        let all = self.paged.pages();
        let pages = if (start, end) == (0, 0) {
            all
        } else {
            if start == 0 || end < start || end > all.len() {
                return Err("Invalid page range".into());
            }
            &all[start - 1..end]
        };
        let result = match kind {
            0 => typst_pdf::pdf(&self.paged, &pdf_settings(options, start, end)?).map(|v| vec![v]),
            1 => {
                if dpi <= 0 {
                    return Err("DPI must be positive".into());
                }
                let scale = dpi as f64 / 72.0;
                let mut opts = typst_render::RenderOptions::default();
                opts.pixel_per_pt = typst::utils::Scalar::new(scale);
                pages
                    .iter()
                    .map(|p| {
                        let size = p.frame.size();
                        let w = size.x.to_pt() * scale;
                        let h = size.y.to_pt() * scale;
                        if w.max(h) > 64000.0 || w.ceil() * h.ceil() > 64_000_000.0 {
                            typst::diag::bail!(
                                typst::syntax::Span::detached(),
                                "PNG page too large"
                            )
                        }
                        typst_render::render(p, &opts).encode_png().map_err(|e| {
                            [typst::diag::error!(
                                typst::syntax::Span::detached(),
                                "PNG encoding failed: {}",
                                e
                            )]
                            .into()
                        })
                    })
                    .collect()
            }
            2 => Ok(pages
                .iter()
                .map(|p| typst_svg::svg(p, &Default::default()).into_bytes())
                .collect()),
            _ => return Err("Invalid format".into()),
        };
        Ok(match result {
            Ok(artifacts) => Output {
                artifacts,
                diagnostics: vec![],
            },
            Err(errors) => Output {
                artifacts: vec![],
                diagnostics: errors.iter().map(|d| self.world.diagnostic(d)).collect(),
            },
        })
    }
}
