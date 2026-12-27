//! Writing a downloaded file where a file may already be.
//!
//! Publication and deletion take [`lock`], so neither sees the other half done. Nothing
//! here overwrites: a destination is created exclusively, and a file that has to make way
//! is moved aside first, so that what was actually moved can be checked.
//!
//! A hard link or `renameat2(RENAME_NOREPLACE)` would publish in one step, but Android
//! denies hard links to apps and this crate forbids the unsafe call, so the file is
//! copied. The staged file is kept until the record is committed, which lets a later run
//! recognize and finish a copy that was cut off.

use std::fs::{self, File, OpenOptions};
use std::io::{self, ErrorKind, Read};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard, PoisonError};

static PUBLICATION: Mutex<()> = Mutex::new(());

/// Held while files of a Library item are published or deleted.
pub(crate) fn lock() -> MutexGuard<'static, ()> {
    PUBLICATION.lock().unwrap_or_else(PoisonError::into_inner)
}

#[cfg(test)]
pub(crate) fn is_locked() -> bool {
    matches!(
        PUBLICATION.try_lock(),
        Err(std::sync::TryLockError::WouldBlock)
    )
}

/// Where a file that is being replaced waits until its successor is in place.
pub(crate) fn aside_path(destination: &Path) -> PathBuf {
    let name = destination
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("asset");
    destination.with_file_name(format!(".{name}.replaced"))
}

/// Copies `source` to `destination` unless anything, a link included, is already there.
/// `Ok(false)` means the destination is occupied and was not touched.
pub(crate) fn copy_no_clobber(source: &Path, destination: &Path) -> io::Result<bool> {
    let mut input = File::open(source)?;
    #[cfg(test)]
    crate::download::test_hooks::before_write(destination);
    let mut output = match OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(destination)
    {
        Ok(output) => output,
        Err(error) if error.kind() == ErrorKind::AlreadyExists => return Ok(false),
        Err(error) => return Err(error),
    };
    if let Err(error) = io::copy(&mut input, &mut output).and_then(|_| output.sync_all()) {
        // Ours alone, created above; the source is still there to try again.
        let _ = fs::remove_file(destination);
        return Err(error);
    }
    Ok(true)
}

/// Whether `path` is a regular file holding only the beginning of `whole`, so that
/// replacing it with `whole` loses nothing.
pub(crate) fn is_cut_off_copy(path: &Path, whole: &Path) -> bool {
    let lengths = |path: &Path| {
        fs::symlink_metadata(path)
            .ok()
            .filter(fs::Metadata::is_file)
            .map(|metadata| metadata.len())
    };
    let (Some(short), Some(long)) = (lengths(path), lengths(whole)) else {
        return false;
    };
    short < long && starts_with(whole, path).unwrap_or(false)
}

fn starts_with(whole: &Path, start: &Path) -> io::Result<bool> {
    let mut whole = File::open(whole)?;
    let mut start = File::open(start)?;
    let mut expected = vec![0_u8; 64 * 1024];
    let mut found = vec![0_u8; 64 * 1024];
    loop {
        let count = start.read(&mut found)?;
        if count == 0 {
            return Ok(true);
        }
        whole.read_exact(&mut expected[..count])?;
        if expected[..count] != found[..count] {
            return Ok(false);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_copy_never_replaces_a_file_or_writes_through_a_link() {
        let dir = tempfile::tempdir().unwrap();
        let path = |name: &str| dir.path().join(name);
        fs::write(path("staged"), b"fresh").unwrap();
        fs::write(path("kept"), b"kept").unwrap();
        assert!(!copy_no_clobber(&path("staged"), &path("kept")).unwrap());
        assert_eq!(fs::read(path("kept")).unwrap(), b"kept");
        #[cfg(unix)]
        {
            std::os::unix::fs::symlink(path("nowhere"), path("link")).unwrap();
            assert!(!copy_no_clobber(&path("staged"), &path("link")).unwrap());
            assert!(!path("nowhere").exists());
        }
        assert!(copy_no_clobber(&path("staged"), &path("new")).unwrap());
        assert_eq!(fs::read(path("new")).unwrap(), b"fresh");
        assert_eq!(fs::read(path("staged")).unwrap(), b"fresh");
    }

    #[test]
    fn only_a_shorter_beginning_of_the_file_is_a_cut_off_copy() {
        let dir = tempfile::tempdir().unwrap();
        let path = |name: &str| dir.path().join(name);
        fs::write(path("whole"), b"fresh bytes").unwrap();
        for (content, expected) in [
            (&b""[..], true),
            (b"fresh", true),
            (b"fresh bytes", false),
            (b"other", false),
            (b"fresh bytes and more", false),
        ] {
            fs::write(path("short"), content).unwrap();
            assert_eq!(is_cut_off_copy(&path("short"), &path("whole")), expected);
        }
        assert!(!is_cut_off_copy(&path("missing"), &path("whole")));
    }
}
