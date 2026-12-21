// The tags and big-endian scalars mirror InputEncoder in the Java API.
use std::io::Read;
use typst::foundations::{Array, Datetime, Dict, Value};

struct Reader<'a>(&'a [u8]);

impl Reader<'_> {
    fn take<const N: usize>(&mut self) -> Result<[u8; N], String> {
        let mut buf = [0; N];
        self.0.read_exact(&mut buf).map_err(|_| "Truncated input")?;
        Ok(buf)
    }
    fn int(&mut self) -> Result<u32, String> {
        Ok(u32::from_be_bytes(self.take()?))
    }
    fn string(&mut self) -> Result<&str, String> {
        let n = self.int()? as usize;
        let (value, tail) = self.0.split_at_checked(n).ok_or("Invalid string length")?;
        self.0 = tail;
        std::str::from_utf8(value).map_err(|_| "Invalid UTF-8".into())
    }
    fn value(&mut self, depth: usize) -> Result<Value, String> {
        if depth > 64 {
            return Err("Input nesting exceeds 64".into());
        }
        Ok(match self.take::<1>()?[0] {
            0 => Value::None,
            1 => Value::Bool(false),
            2 => Value::Bool(true),
            3 => Value::Int(i64::from_be_bytes(self.take()?)),
            4 => Value::Float(f64::from_be_bytes(self.take()?)),
            5 => Value::Str(self.string()?.into()),
            6 => Value::Decimal(
                self.string()?
                    .parse()
                    .map_err(|_| "Decimal outside Typst range")?,
            ),
            tag @ (7 | 8) => {
                let y = self.int()? as i32;
                let [m, d] = self.take()?;
                let date = if tag == 7 {
                    Datetime::from_ymd(y, m, d)
                } else {
                    let [h, min, s] = self.take()?;
                    Datetime::from_ymd_hms(y, m, d, h, min, s)
                };
                Value::Datetime(date.ok_or("Invalid date")?)
            }
            9 => {
                let mut arr = Array::new();
                for _ in 0..self.int()? {
                    arr.push(self.value(depth + 1)?)
                }
                Value::Array(arr)
            }
            10 => {
                let mut dict = Dict::new();
                for _ in 0..self.int()? {
                    let key = self.string()?.into();
                    dict.insert(key, self.value(depth + 1)?);
                }
                Value::Dict(dict)
            }
            _ => return Err("Unknown input type".into()),
        })
    }
}

pub fn decode(bytes: &[u8]) -> Result<Dict, String> {
    let mut reader = Reader(bytes);
    match reader.value(0)? {
        Value::Dict(dict) if reader.0.is_empty() => Ok(dict),
        _ => Err("Expected a dictionary of inputs".into()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rejects_incomplete_or_trailing_input() {
        let mut input = vec![10, 0, 0, 0, 1, 0, 0, 0, 1, b'x', 2];
        for end in 0..input.len() {
            assert!(decode(&input[..end]).is_err());
        }
        assert_eq!(
            decode(&input).unwrap().get("x").unwrap(),
            &Value::Bool(true)
        );
        input.push(0);
        assert!(decode(&input).is_err());
    }

    #[test]
    fn invalid_fields_fail_before_layout() {
        for field in [
            &[5, 0, 0, 0, 1, 255][..],
            &[7, 0, 0, 7, 232, 2, 31],
            &[255],
            &[6, 0, 0, 0, 1, b'x'],
        ] {
            assert!(Reader(field).value(1).is_err());
        }
        let nested = [9, 0, 0, 0, 1].repeat(65);
        assert!(Reader(&nested).value(0).unwrap_err().contains("nesting"));
    }
}
