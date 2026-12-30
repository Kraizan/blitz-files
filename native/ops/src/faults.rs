//! Test-only fault injection. Not compiled into the library that ships.

use std::cell::Cell;
use std::sync::{Arc, Mutex};

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Fault {
    /// fsync of a file fails.
    FileFsync,
    /// fsync of a folder fails.
    DirFsync,
    /// The last fsync of the destination folder, after publishing.
    FinalSync,
    /// Reading a bin record fails.
    RecordRead,
    NoSpace,
    NoExclusiveRename,
}

thread_local! {
    static ARMED: Cell<Option<Fault>> = const { Cell::new(None) };
}

/// Stays armed on this thread until disarmed.
pub(crate) fn arm(fault: Option<Fault>) {
    ARMED.with(|a| a.set(fault));
}

/// For handing the fault on to a worker thread.
pub(crate) fn armed() -> Option<Fault> {
    ARMED.with(Cell::get)
}

pub(crate) fn take(fault: Fault) -> bool {
    ARMED.with(|a| a.get() == Some(fault))
}

type Hook = (Vec<u8>, Arc<dyn Fn() + Send + Sync>);
static HOOKS: Mutex<Vec<Hook>> = Mutex::new(Vec::new());

/// Runs `hook` wherever `chunk(name)` is called: after every chunk copied from a file called
/// `name`, before delete_forever removes an entry called `name`, and before an item is published
/// as `name`. Tests use distinct names.
pub(crate) fn on_chunk(name: &[u8], hook: impl Fn() + Send + Sync + 'static) {
    HOOKS.lock().unwrap().push((name.to_vec(), Arc::new(hook)));
}

pub(crate) fn chunk(name: &[u8]) {
    // Run without the lock: a hook may wait for something that reaches another hook point.
    let wanted: Vec<_> = {
        let hooks = HOOKS.lock().unwrap();
        hooks.iter().filter(|h| h.0 == name).map(|h| h.1.clone()).collect()
    };
    for hook in wanted {
        hook();
    }
}
