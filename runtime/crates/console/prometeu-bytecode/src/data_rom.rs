//! Optional PBX section 9. All words are little-endian u32s.
//! Layout: count, sorted (asset ID, payload offset, length) triples, then records.
use crate::load_limits::{LoadBudget, LoadCode, LoadFailure, LoadReason};

const ENTRY_BYTES: usize = 12;

fn word(bytes: &[u8], offset: usize) -> Option<u32> {
    Some(u32::from_le_bytes(bytes.get(offset..offset.checked_add(4)?)?.try_into().ok()?))
}

fn split(bytes: &[u8]) -> Option<(&[u8], &[u8])> {
    let count = usize::try_from(word(bytes, 0)?).ok()?;
    bytes.get(4..)?.split_at_checked(count.checked_mul(ENTRY_BYTES)?)
}

pub(crate) fn validate(bytes: &[u8], budget: &mut LoadBudget) -> Result<(), LoadFailure> {
    let invalid = || LoadFailure::new(LoadCode::InvalidFormat, LoadReason::CodeRange);
    let (directory, payload) = split(bytes).ok_or_else(invalid)?;
    let mut previous_id = 0;
    let mut next = 0usize;
    for entry in directory.as_chunks::<ENTRY_BYTES>().0 {
        budget.work(1)?;
        let id = word(entry, 0).ok_or_else(invalid)?;
        let start = word(entry, 4).ok_or_else(invalid)? as usize;
        let len = word(entry, 8).ok_or_else(invalid)? as usize;
        if id <= previous_id || start != next {
            return Err(invalid());
        }
        next = start.checked_add(len).filter(|end| *end <= payload.len()).ok_or_else(invalid)?;
        previous_id = id;
    }
    if next != payload.len() {
        return Err(LoadFailure::new(LoadCode::InvalidFormat, LoadReason::TrailingBytes));
    }
    Ok(())
}

/// Resolve a catalog identity while retaining the instance boundary.
pub fn index(bytes: &[u8], id: u32) -> Option<u32> {
    let (directory, _) = split(bytes)?;
    let mut low = 0;
    let mut high = directory.len() / ENTRY_BYTES;
    while low < high {
        let mid = low + (high - low) / 2;
        let entry = mid * ENTRY_BYTES;
        match word(directory, entry)?.cmp(&id) {
            std::cmp::Ordering::Less => low = mid + 1,
            std::cmp::Ordering::Greater => high = mid,
            std::cmp::Ordering::Equal => {
                return u32::try_from(mid).ok();
            }
        }
    }
    None
}

pub fn record(bytes: &[u8], index: u32) -> Option<&[u8]> {
    let (directory, payload) = split(bytes)?;
    let entry = (index as usize).checked_mul(ENTRY_BYTES)?;
    let entry = directory.get(entry..)?.get(..ENTRY_BYTES)?;
    let start = word(entry, 4)? as usize;
    let len = word(entry, 8)? as usize;
    payload.get(start..start.checked_add(len)?)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn accepts(words: &[u32], payload: &[u8]) -> bool {
        let mut bytes: Vec<u8> = words.iter().flat_map(|n| n.to_le_bytes()).collect();
        bytes.extend_from_slice(payload);
        validate(&bytes, &mut LoadBudget::new(Default::default())).is_ok()
    }

    #[test]
    fn admission_checks_the_complete_directory_before_publication() {
        let payload = [0; 8];
        assert!(accepts(&[2, 1, 0, 4, 3, 4, 4], &payload));
        assert!(accepts(&[0], &[]));
        for words in [
            vec![],
            vec![u32::MAX],
            vec![1, 0, 0, 8],
            vec![1, 1, 0, 7],
            vec![1, 1, 0, u32::MAX],
            vec![2, 1, 0, 4, 1, 4, 4],
            vec![2, 2, 0, 4, 1, 4, 4],
            vec![2, 1, 0, 4, 2, 3, 5],
            vec![2, 1, 0, 4, 2, 5, 3],
        ] {
            assert!(!accepts(&words, &payload), "{words:?}");
        }
    }
}
