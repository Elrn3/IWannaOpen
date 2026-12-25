//! File names stored in a code page rather than as Unicode (ZIP without its UTF-8 flag, RAR 4 without Unicode names)

use encoding_rs::{Encoding, BIG5, EUC_KR, GBK, SHIFT_JIS};

pub(crate) enum CodePage {
    Utf8,
    Legacy(&'static Encoding),
}

/// The code page that reads every one of the names without errors: UTF-8, else Japanese (Shift_JIS, as Windows
/// writes it), Korean, Simplified Chinese or Traditional Chinese, tried in that order. If none fits all of them,
/// Shift_JIS, with the bytes it can't read replaced.
pub(crate) fn guess<'a, I>(names: I) -> CodePage
where
    I: Iterator<Item = &'a [u8]> + Clone,
{
    if names.clone().all(|n| std::str::from_utf8(n).is_ok()) {
        return CodePage::Utf8
    }
    for encoding in [SHIFT_JIS, EUC_KR, GBK, BIG5] {
        if names.clone().all(|n| encoding.decode_without_bom_handling_and_without_replacement(n).is_some()) {
            return CodePage::Legacy(encoding)
        }
    }
    CodePage::Legacy(SHIFT_JIS)
}

impl CodePage {
    pub fn decode(&self, bytes: &[u8]) -> String {
        match self {
            CodePage::Utf8 => String::from_utf8_lossy(bytes).into_owned(),
            CodePage::Legacy(encoding) => encoding.decode_without_bom_handling(bytes).0.into_owned(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn picks_the_code_page_that_fits() {
        let korean: &[u8] = b"\xc8\xc4\xb1\xe2 (KR).txt"; // "후기 (KR).txt" in Korean Windows' code page
        let japanese: &[u8] = b"\x83\x8a\x81\x5b\x83\x68\x83\x81.txt"; // "リードメ.txt" in Shift_JIS
        let names = [&b"readme.txt"[..], korean];
        let page = guess(names.iter().copied());
        assert_eq!(page.decode(korean), "후기 (KR).txt");
        let names = [&b"data.win"[..], japanese];
        assert_eq!(guess(names.iter().copied()).decode(japanese), "リードメ.txt");
        let ascii = [&b"a/b.exe"[..]];
        assert!(matches!(guess(ascii.iter().copied()), CodePage::Utf8));
    }
}
