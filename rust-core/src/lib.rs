//! Native Rust core for GameModStudio (Android NDK / JNI).
//!
//! Planned responsibilities:
//! - Multi-threaded ZIP/APK unpacking
//! - WOLF RPG Editor DXArchive (`.wolf`) decryption & extraction (ref: unwolf / WolfDec)
//! - WOLF RPG `.mps` / `CommonEvent.dat` / `DataBase.dat` binary parser (ref: wolf-rpg-formats)
//! - Fast streaming JSON extraction for massive RPG Maker MV/MZ projects

pub fn core_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reports_version() {
        assert_eq!(core_version(), "0.1.0");
    }
}
