use flate2::read::GzDecoder;
use std::io::Read;

// Virtual extraction only. Do not materialize archive paths on the host.
pub fn unpack(data: &[u8]) -> Result<Vec<Vec<u8>>, String> {
    const LIMIT: u64 = 64 * 1024 * 1024;
    let mut archive = tar::Archive::new(GzDecoder::new(data).take(LIMIT + 1));
    let mut rows = Vec::new();
    let mut total = 0;
    for item in archive.entries().map_err(|e| e.to_string())? {
        let mut item = item.map_err(|e| e.to_string())?;
        if item.header().entry_type().is_dir() {
            continue;
        }
        if !item.header().entry_type().is_file()
            || rows.len() >= 8192
            || item.size() > LIMIT - total
        {
            return Err("Unsupported or oversized package entry".into());
        }
        let raw = item.path_bytes();
        let name = std::str::from_utf8(&raw)
            .map_err(|_| "Invalid archive path")?
            .trim_start_matches("./");
        super::path("", name)?;
        rows.push(name.as_bytes().to_vec());
        let mut content = Vec::new();
        item.read_to_end(&mut content).map_err(|e| e.to_string())?;
        if item.size() != content.len() as u64 {
            return Err("Truncated package".into());
        }
        total += item.size();
        rows.push(content);
    }
    Ok(rows)
}
