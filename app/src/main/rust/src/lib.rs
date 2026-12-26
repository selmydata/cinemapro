#![deny(unsafe_op_in_unsafe_fn)]

use std::ptr;

const ENGINE_VERSION: &str = "0.1.0-shadow-beta";

fn json_quote(value: &str) -> String {
    let mut output = String::with_capacity(value.len() + 2);
    output.push('"');

    for character in value.chars() {
        match character {
            '"' => output.push_str("\\\""),
            '\\' => output.push_str("\\\\"),
            '\n' => output.push_str("\\n"),
            '\r' => output.push_str("\\r"),
            '\t' => output.push_str("\\t"),
            value if value <= '\u{1f}' => {
                output.push_str(&format!("\\u{:04x}", value as u32));
            }
            value => output.push(value),
        }
    }

    output.push('"');
    output
}

fn error_json(message: &str) -> String {
    format!(
        "{{\"schemaVersion\":1,\"engine\":\"rust-ndk-camera2\",\"engineVersion\":{},\"error\":{}}}",
        json_quote(ENGINE_VERSION),
        json_quote(message)
    )
}

#[cfg(target_os = "android")]
mod camera_ndk {
    use raw_ndk_sys::{
        ACameraIdList, ACameraManager, ACameraManager_create, ACameraManager_delete,
        ACameraManager_deleteCameraIdList, ACameraManager_getCameraCharacteristics,
        ACameraManager_getCameraIdList, ACameraMetadata, ACameraMetadata_free,
        ACameraMetadata_isLogicalMultiCamera,
    };
    use super::json_quote;
    use std::ffi::{CStr, c_char};
    use std::ptr;

    struct Manager(*mut ACameraManager);

    impl Drop for Manager {
        fn drop(&mut self) {
            if !self.0.is_null() {
                unsafe { ACameraManager_delete(self.0) };
            }
        }
    }

    struct CameraIds(*mut ACameraManager, *mut ACameraIdList);

    impl Drop for CameraIds {
        fn drop(&mut self) {
            if !self.1.is_null() && !self.0.is_null() {
                unsafe { ACameraManager_deleteCameraIdList(self.0, self.1) };
            }
        }
    }

    struct Metadata(*mut ACameraMetadata);

    impl Drop for Metadata {
        fn drop(&mut self) {
            if !self.0.is_null() {
                unsafe { ACameraMetadata_free(self.0) };
            }
        }
    }

    fn physical_ids(metadata: *mut ACameraMetadata) -> (bool, Vec<String>) {
        let mut count = 0usize;
        let mut ids: *const *const c_char = ptr::null();

        let is_logical = unsafe {
            ACameraMetadata_isLogicalMultiCamera(metadata, &mut count, &mut ids)
        };

        if !is_logical || ids.is_null() || count == 0 {
            return (is_logical, Vec::new());
        }

        let mut copied = Vec::with_capacity(count);
        for index in 0..count {
            let id = unsafe { *ids.add(index) };
            if !id.is_null() {
                copied.push(unsafe { CStr::from_ptr(id) }.to_string_lossy().into_owned());
            }
        }

        (true, copied)
    }

    pub fn enumerate_camera_topology() -> Result<String, String> {
        let manager = Manager(unsafe { ACameraManager_create() });
        if manager.0.is_null() {
            return Err("ACameraManager_create returned null".to_owned());
        }

        let mut raw_list: *mut ACameraIdList = ptr::null_mut();
        let status = unsafe { ACameraManager_getCameraIdList(manager.0, &mut raw_list) };
        if status != 0 || raw_list.is_null() {
            return Err(format!("ACameraManager_getCameraIdList failed with status {status}"));
        }

        let ids = CameraIds(manager.0, raw_list);
        let list = unsafe { &*ids.1 };
        let count = list.numCameras.max(0) as usize;
        let mut cameras = Vec::with_capacity(count);

        for index in 0..count {
            let id_ptr = unsafe { *list.cameraIds.add(index) };
            if id_ptr.is_null() {
                continue;
            }

            let id = unsafe { CStr::from_ptr(id_ptr) }.to_string_lossy().into_owned();
            let mut raw_metadata: *mut ACameraMetadata = ptr::null_mut();
            let metadata_status = unsafe {
                ACameraManager_getCameraCharacteristics(manager.0, id_ptr, &mut raw_metadata)
            };

            let (is_logical, physical) = if metadata_status == 0 && !raw_metadata.is_null() {
                let metadata = Metadata(raw_metadata);
                physical_ids(metadata.0)
            } else {
                (false, Vec::new())
            };

            let physical_json = physical
                .iter()
                .map(|physical_id| json_quote(physical_id))
                .collect::<Vec<_>>()
                .join(",");

            cameras.push(format!(
                "{{\"id\":{},\"logicalMultiCamera\":{},\"physicalCameraIds\":[{}],\"metadataStatus\":{}}}",
                json_quote(&id),
                is_logical,
                physical_json,
                metadata_status
            ));
        }

        Ok(format!(
            "{{\"schemaVersion\":1,\"engine\":\"rust-ndk-camera2\",\"engineVersion\":{},\"apiFloor\":29,\"enumeration\":\"ndk-visible-devices\",\"cameras\":[{}]}}",
            json_quote(super::ENGINE_VERSION),
            cameras.join(",")
        ))
    }
}

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_cinemapro_camera_nativeengine_NativeCameraEngine_nativeEngineVersion(
    mut env: jni::JNIEnv<'_>,
    _class: jni::objects::JClass<'_>,
) -> jni::sys::jstring {
    match env.new_string(ENGINE_VERSION) {
        Ok(value) => value.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_cinemapro_camera_nativeengine_NativeCameraEngine_nativeEnumerateCameraTopology(
    mut env: jni::JNIEnv<'_>,
    _class: jni::objects::JClass<'_>,
) -> jni::sys::jstring {
    let result = std::panic::catch_unwind(camera_ndk::enumerate_camera_topology)
        .unwrap_or_else(|_| Err("Rust camera inventory panicked".to_owned()));
    let payload = result.unwrap_or_else(|error| error_json(&error));

    match env.new_string(payload) {
        Ok(value) => value.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

#[cfg(test)]
mod tests {
    use super::json_quote;

    #[test]
    fn json_quote_escapes_json_special_characters() {
        assert_eq!(json_quote("a\"b\\c"), "\"a\\\"b\\\\c\"");
    }

    #[test]
    fn json_quote_escapes_control_characters() {
        assert_eq!(json_quote("line\nbreak\tend"), "\"line\\nbreak\\tend\"");
    }

    #[test]
    fn json_quote_preserves_unicode() {
        assert_eq!(json_quote("焦点"), "\"焦点\"");
    }
}
