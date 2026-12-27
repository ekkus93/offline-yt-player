//! A barrier for tests: run something at the moment a transfer is complete and about to be
//! published. It belongs to the thread that runs the transfer, so tests do not see each
//! other's.

use std::cell::RefCell;
use std::path::Path;

type Hook = Box<dyn FnOnce(&Path)>;

thread_local! {
    static BEFORE_PUBLICATION: RefCell<Option<Hook>> = const { RefCell::new(None) };
    static BEFORE_WRITE: RefCell<Option<Hook>> = const { RefCell::new(None) };
    static BEFORE_SET_ASIDE: RefCell<Option<Hook>> = const { RefCell::new(None) };
}

/// Runs `hook` once, after every check, just before the next file is created at its
/// destination on this thread.
pub(crate) fn on_next_write(hook: impl FnOnce(&Path) + 'static) {
    BEFORE_WRITE.with_borrow_mut(|slot| *slot = Some(Box::new(hook)));
}

/// Runs `hook` once, after the file at the destination was judged replaceable and before
/// it is moved aside.
pub(crate) fn on_next_replacement(hook: impl FnOnce(&Path) + 'static) {
    BEFORE_SET_ASIDE.with_borrow_mut(|slot| *slot = Some(Box::new(hook)));
}

pub(crate) fn before_set_aside(destination: &Path) {
    if let Some(hook) = BEFORE_SET_ASIDE.with_borrow_mut(Option::take) {
        hook(destination);
    }
}

pub(crate) fn before_write(destination: &Path) {
    if let Some(hook) = BEFORE_WRITE.with_borrow_mut(Option::take) {
        hook(destination);
    }
}

/// Runs `hook` once, with the destination of the next publication on this thread.
pub(crate) fn on_next_publication(hook: impl FnOnce(&Path) + 'static) {
    BEFORE_PUBLICATION.with_borrow_mut(|slot| *slot = Some(Box::new(hook)));
}

pub(crate) fn before_publication(destination: &Path) {
    if let Some(hook) = BEFORE_PUBLICATION.with_borrow_mut(Option::take) {
        hook(destination);
    }
}
