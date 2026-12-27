package com.cinemapro.camera;

import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds a complete Camera2 lens inventory, including physical cameras that are
 * only addressable through a logical multi-camera device.
 *
 * <p>An inventory entry is not necessarily independently openable. Callers
 * must check {@link LensInfo#isIndependentlyOpenable()} before using an ID with
 * CameraManager.openCamera().</p>
 */
public final class LensDiscovery {
    private static final String TAG = "CinemaProLensDiscovery";

    public static final class LensInfo {
        private final String cameraId;
        private final boolean independentlyOpenable;
        private boolean physicalCamera;
        private boolean logicalCamera;
        private CameraCharacteristics characteristics;
        private final LinkedHashSet<String> parentLogicalCameraIds = new LinkedHashSet<>();

        private LensInfo(String cameraId, boolean independentlyOpenable,
                         boolean physicalCamera, boolean logicalCamera,
                         CameraCharacteristics characteristics) {
            this.cameraId = cameraId;
            this.independentlyOpenable = independentlyOpenable;
            this.physicalCamera = physicalCamera;
            this.logicalCamera = logicalCamera;
            this.characteristics = characteristics;
        }

        private void markPhysical(String parentLogicalCameraId) {
            physicalCamera = true;
            if (parentLogicalCameraId != null) {
                parentLogicalCameraIds.add(parentLogicalCameraId);
            }
        }

        public String getCameraId() {
            return cameraId;
        }

        /** True only when this ID appears in CameraManager.getCameraIdList(). */
        public boolean isIndependentlyOpenable() {
            return independentlyOpenable;
        }

        /** True when this ID is listed as a constituent of a logical camera. */
        public boolean isPhysicalCamera() {
            return physicalCamera;
        }

        /** True when this entry itself advertises logical multi-camera capability. */
        public boolean isLogicalCamera() {
            return logicalCamera;
        }

        public CameraCharacteristics getCharacteristics() {
            return characteristics;
        }

        public List<String> getParentLogicalCameraIds() {
            return Collections.unmodifiableList(
                    new ArrayList<>(parentLogicalCameraIds));
        }

        public String getPrimaryParentLogicalCameraId() {
            return parentLogicalCameraIds.isEmpty()
                    ? null : parentLogicalCameraIds.iterator().next();
        }

        public String getAccessLabel() {
            return independentlyOpenable
                    ? "Standalone Camera2 device"
                    : "Physical camera; accessible only through a logical camera";
        }
    }

    private final CameraManager manager;

    public LensDiscovery(CameraManager manager) {
        if (manager == null) {
            throw new IllegalArgumentException("CameraManager must not be null");
        }
        this.manager = manager;
    }

    /**
     * Returns exposed cameras first, followed by physical-only IDs discovered
     * from logical multi-camera characteristics. Duplicate IDs are merged.
     *
     * @throws CameraAccessException if the system cannot enumerate camera IDs
     */
    public List<LensInfo> discover() throws CameraAccessException {
        String[] cameraIds = manager.getCameraIdList();
        LinkedHashSet<String> exposedIds = new LinkedHashSet<>(Arrays.asList(cameraIds));
        Map<String, LensInfo> inventory = new LinkedHashMap<>();

        // Preserve the platform's ordering for independently exposed devices.
        for (String cameraId : cameraIds) {
            CameraCharacteristics chars = readCharacteristics(cameraId);
            Set<String> physicalIds = Collections.emptySet();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && chars != null) {
                try {
                    physicalIds = chars.getPhysicalCameraIds();
                } catch (RuntimeException e) {
                    Log.w(TAG, "Could not read physical IDs for camera " + cameraId, e);
                }
            }

            boolean hasPhysicalMembers = physicalIds != null && !physicalIds.isEmpty();
            boolean logical = advertisesLogicalMultiCamera(chars) || hasPhysicalMembers;
            inventory.put(cameraId, new LensInfo(
                    cameraId, true, false, logical, chars));

            if (!hasPhysicalMembers) {
                continue;
            }

            List<String> orderedPhysicalIds = new ArrayList<>(physicalIds);
            Collections.sort(orderedPhysicalIds);

            for (String physicalId : orderedPhysicalIds) {
                if (physicalId == null || physicalId.trim().isEmpty()) {
                    continue;
                }

                LensInfo physicalInfo = inventory.get(physicalId);
                if (physicalInfo == null) {
                    // API 29+ explicitly permits querying characteristics for
                    // physical IDs that are absent from getCameraIdList().
                    CameraCharacteristics physicalChars = null;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        physicalChars = readCharacteristics(physicalId);
                    }

                    physicalInfo = new LensInfo(
                            physicalId,
                            exposedIds.contains(physicalId),
                            true,
                            advertisesLogicalMultiCamera(physicalChars),
                            physicalChars);
                    inventory.put(physicalId, physicalInfo);
                }

                physicalInfo.markPhysical(cameraId);
            }
        }

        List<LensInfo> result = new ArrayList<>(inventory.values());
        Log.i(TAG, "Discovered " + result.size() + " camera entries: "
                + exposedIds.size() + " independently exposed IDs, "
                + (result.size() - exposedIds.size()) + " additional physical-only IDs");
        return Collections.unmodifiableList(result);
    }

    private CameraCharacteristics readCharacteristics(String cameraId) {
        try {
            return manager.getCameraCharacteristics(cameraId);
        } catch (CameraAccessException | IllegalArgumentException | SecurityException e) {
            Log.w(TAG, "Could not query characteristics for camera " + cameraId, e);
            return null;
        }
    }

    private boolean advertisesLogicalMultiCamera(CameraCharacteristics chars) {
        if (chars == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return false;
        }
        try {
            int[] capabilities = chars.get(
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
            if (capabilities == null) {
                return false;
            }
            for (int capability : capabilities) {
                if (capability == CameraCharacteristics
                        .REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read logical multi-camera capability", e);
        }
        return false;
    }
}
