#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod desktop {
    use std::sync::LazyLock;

    use arboard::{Clipboard, Error};
    use parking_lot::Mutex;

    // Keep the Clipboard handle alive for the lifetime of the process so Linux X11
    // selection ownership is not immediately dropped after setting clipboard text.
    static CLIPBOARD: LazyLock<Mutex<Option<Clipboard>>> = LazyLock::new(|| Mutex::new(None));

    fn with_clipboard<T>(
        op_name: &str,
        mut op: impl FnMut(&mut Clipboard) -> Result<T, Error>,
    ) -> Option<T> {
        let mut guard = CLIPBOARD.lock();
        if guard.is_none() {
            match Clipboard::new() {
                Ok(cb) => *guard = Some(cb),
                Err(e) => {
                    log::warn!("clipboard: failed to initialize for {op_name}: {e}");
                    return None;
                }
            }
        }

        match op(guard.as_mut().unwrap()) {
            Ok(val) => Some(val),
            Err(Error::ContentNotAvailable) => None,
            Err(first_err) => {
                // Re-create the clipboard handle once in case the platform session/connection
                // was invalidated or temporarily busy.
                *guard = None;
                match Clipboard::new() {
                    Ok(mut fresh) => {
                        let res = op(&mut fresh);
                        *guard = Some(fresh);
                        match res {
                            Ok(val) => Some(val),
                            Err(Error::ContentNotAvailable) => None,
                            Err(retry_err) => {
                                log::warn!("clipboard: {op_name} failed after reinit: {retry_err}");
                                None
                            }
                        }
                    }
                    Err(reinit_err) => {
                        log::warn!(
                            "clipboard: {op_name} failed ({first_err}) and reinit failed ({reinit_err})"
                        );
                        None
                    }
                }
            }
        }
    }

    /// Returns the current UTF-8 text from the system clipboard, or `None` if unavailable.
    #[uniffi::export]
    pub fn clipboard_get_text() -> Option<String> {
        with_clipboard("get_text", |cb| cb.get_text())
    }

    /// Writes UTF-8 `text` to the system clipboard, returning `true` on success.
    #[uniffi::export]
    pub fn clipboard_set_text(text: String) -> bool {
        with_clipboard("set_text", |cb| cb.set_text(text.clone())).is_some()
    }
}

#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
pub use desktop::{clipboard_get_text, clipboard_set_text};

#[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "linux")))]
mod stub {
    /// Returns the current UTF-8 text from the system clipboard, or `None` if unavailable.
    #[uniffi::export]
    pub fn clipboard_get_text() -> Option<String> {
        None
    }

    /// Writes UTF-8 `text` to the system clipboard, returning `true` on success.
    #[uniffi::export]
    pub fn clipboard_set_text(text: String) -> bool {
        let _ = text;
        false
    }
}

#[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "linux")))]
pub use stub::{clipboard_get_text, clipboard_set_text};
