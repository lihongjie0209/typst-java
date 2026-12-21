use std::{collections::VecDeque, sync::Mutex};
use typst::syntax::{FileId, Source};

#[derive(Default)]
struct State {
    files: VecDeque<Source>,
    bytes: usize,
    hits: u64,
    misses: u64,
    evictions: u64,
    generation: u64,
}

// Cache immutable syntax trees. Parsing runs outside the lock. Each lookup also
// compares the source bytes, so equal virtual names cannot leak another request.
pub struct Cache {
    limit: usize,
    state: Mutex<State>,
}
impl Cache {
    pub fn new(limit: usize) -> Self {
        Self {
            limit,
            state: Mutex::default(),
        }
    }
    pub fn parse(&self, id: FileId, text: &str) -> Source {
        let (generation, previous) = {
            let mut s = self.state.lock().unwrap();
            if let Some(i) = s
                .files
                .iter()
                .position(|src| src.id() == id && src.text() == text)
            {
                let src = s.files.remove(i).unwrap();
                s.files.push_back(src.clone());
                s.hits += 1;
                return src;
            }
            s.misses += 1;
            (
                s.generation,
                s.files.iter().rev().find(|src| src.id() == id).cloned(),
            )
        };
        let src = if let Some(mut src) = previous {
            src.replace(text);
            src
        } else {
            Source::new(id, text.to_owned())
        };
        if self.limit == 0 || text.len() > self.limit {
            return src;
        }
        let mut s = self.state.lock().unwrap();
        // Another thread may have inserted the same tree while we parsed.
        if generation == s.generation
            && !s
                .files
                .iter()
                .any(|other| other.id() == id && other.text() == text)
        {
            while s.bytes + text.len() > self.limit || s.files.len() >= 256 {
                s.bytes -= s.files.pop_front().unwrap().text().len();
                s.evictions += 1;
            }
            s.bytes += text.len();
            s.files.push_back(src.clone());
        }
        src
    }
    pub fn clear(&self) {
        let mut state = self.state.lock().unwrap();
        state.files.clear();
        state.bytes = 0;
        state.generation += 1;
    }
    pub fn stats(&self) -> Vec<u8> {
        let s = self.state.lock().unwrap();
        [
            s.hits,
            s.misses,
            s.evictions,
            s.files.len() as u64,
            s.bytes as u64,
        ]
        .into_iter()
        .flat_map(u64::to_be_bytes)
        .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn concurrent_misses_share_one_entry() {
        let cache = Cache::new(1 << 20);
        let id = crate::path("", "shared.typ").unwrap().intern();
        let text = "= Test\n".repeat(500);
        let start = std::sync::Barrier::new(8);
        std::thread::scope(|group| {
            for _ in 0..8 {
                group.spawn(|| {
                    start.wait();
                    assert_eq!(cache.parse(id, &text).text(), text);
                });
            }
        });
        let state = cache.state.lock().unwrap();
        assert_eq!(state.files.len(), 1);
        assert_eq!(state.bytes, text.len());
        assert_eq!(state.hits + state.misses, 8);
    }

    #[test]
    fn bounded_even_for_empty_files() {
        let cache = Cache::new(10);
        for n in 0..257 {
            let id = crate::path("", &format!("empty{n}.typ")).unwrap().intern();
            cache.parse(id, "");
        }
        let state = cache.state.lock().unwrap();
        assert_eq!(state.files.len(), 256);
        assert_eq!(state.evictions, 1);
    }
}
