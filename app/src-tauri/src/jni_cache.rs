//! RnnDrive implementation of the Android JNI reference cache.
//!
//! Upstream keeps this module in a private checkout (it is gitignored), so
//! the public source cannot compile for Android without it. This version
//! stores the global references handed over during startup in `lib.rs`:
//! the app ClassLoader and the MainActivity class, so background threads
//! can reach MainActivity's static methods through JNI.

use jni::objects::{GlobalRef, JClass, JObject};
use std::sync::OnceLock;

static CLASS_LOADER: OnceLock<GlobalRef> = OnceLock::new();
static MAIN_ACTIVITY_CLASS: OnceLock<GlobalRef> = OnceLock::new();

pub fn set_class_loader(class_loader: GlobalRef) -> Result<(), GlobalRef> {
    CLASS_LOADER.set(class_loader)
}

pub fn get_class_loader() -> Option<GlobalRef> {
    CLASS_LOADER.get().cloned()
}

pub fn set_main_activity_class(main_class: GlobalRef) -> Result<(), GlobalRef> {
    MAIN_ACTIVITY_CLASS.set(main_class)
}

pub fn get_main_activity_jclass() -> Option<JClass<'static>> {
    // The GlobalRef lives in a OnceLock for the whole process lifetime, so
    // handing out a JClass view of its raw pointer as 'static is sound: the
    // underlying global reference is never deleted.
    MAIN_ACTIVITY_CLASS
        .get()
        .map(|global| JClass::from(unsafe { JObject::from_raw(global.as_raw()) }))
}
