//! A barrier for tests: run something at the moment a transfer is complete and about to be
//! published. It belongs to the thread that runs the transfer, so tests do not see each
//! other's.

use std::cell::RefCell;
use std::path::Path;

type Hook = Box<dyn FnOnce(&Path)>;

thread_local! {
    static BEFORE_PUBLICATION: RefCell<Option<Hook>> = const { RefCell::new(None) };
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
