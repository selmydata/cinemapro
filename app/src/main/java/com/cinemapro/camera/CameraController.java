package com.cinemapro.camera;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Range;
import android.view.Surface;

import java.util.Arrays;

/** Camera2 preview and exposure controls. Each manual setting is checked against device capabilities. */
public final class CameraController {
    public interface Listener { void onReady(); void onError(String message); }
    private final Context context;
    private final CameraManager manager;
    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private CameraCharacteristics characteristics;
    private String cameraId;
    private Surface surface;
    private int iso = 400;
    private long exposureNs = 1_000_000_000L / 48;
    private boolean manualIso, manualExposure;
    private Listener listener;

    public CameraController(Context context) { this.context=context; manager=(CameraManager)context.getSystemService(Context.CAMERA_SERVICE); }
    public void open(Surface previewSurface, Listener listener) {
        this.surface=previewSurface; this.listener=listener;
        if (context.checkSelfPermission(Manifest.permission.CAMERA)!= PackageManager.PERMISSION_GRANTED) { listener.onError("Camera permission is missing"); return; }
        try {
            cameraId=findBackCamera(); characteristics=manager.getCameraCharacteristics(cameraId);
            manager.openCamera(cameraId,new CameraDevice.StateCallback(){
                @Override public void onOpened(CameraDevice camera){device=camera; startPreview();}
                @Override public void onDisconnected(CameraDevice camera){camera.close();device=null;listener.onError("Camera disconnected");}
                @Override public void onError(CameraDevice camera,int error){camera.close();device=null;listener.onError("Camera2 error: "+error);}
            },null);
        } catch(Exception e){listener.onError("Camera unavailable: "+e.getMessage());}
    }
    private String findBackCamera() throws CameraAccessException {
        for(String id:manager.getCameraIdList()) { CameraCharacteristics c=manager.getCameraCharacteristics(id); Integer f=c.get(CameraCharacteristics.LENS_FACING); if(f!=null&&f==CameraCharacteristics.LENS_FACING_BACK)return id; }
        String[] ids=manager.getCameraIdList(); if(ids.length==0)throw new IllegalStateException("No cameras found"); return ids[0];
    }
    private void startPreview(){
        try { request=device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);request.addTarget(surface);
            device.createCaptureSession(Arrays.asList(surface),new CameraCaptureSession.StateCallback(){
                @Override public void onConfigured(CameraCaptureSession configured){session=configured;apply();listener.onReady();}
                @Override public void onConfigureFailed(CameraCaptureSession failed){listener.onError("Camera preview configuration failed");}
            },null);
        } catch(Exception e){listener.onError("Could not start preview: "+e.getMessage());}
    }
    public boolean supportsManualIso(){return characteristics!=null&&characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)!=null;}
    public boolean supportsManualExposure(){return characteristics!=null&&characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)!=null;}
    public Range<Integer> isoRange(){return characteristics==null?null:characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);}
    public Range<Long> exposureRange(){return characteristics==null?null:characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);}
    public int[] supportedAwbModes(){int[] modes=characteristics==null?null:characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES);return modes==null?new int[0]:modes;}
    public void setManualIso(boolean enabled,int value){manualIso=enabled;iso=value;apply();}
    public void setManualExposure(boolean enabled,long valueNs){manualExposure=enabled;exposureNs=valueNs;apply();}
    public void setWhiteBalanceMode(int mode){if(request==null)return;try{request.set(CaptureRequest.CONTROL_AWB_MODE,mode);apply();}catch(Exception ignored){}}
    private void apply(){if(session==null||request==null)return;try{
        boolean manual=manualIso||manualExposure;
        request.set(CaptureRequest.CONTROL_MODE,CaptureRequest.CONTROL_MODE_AUTO);
        request.set(CaptureRequest.CONTROL_AE_MODE,manual?CaptureRequest.CONTROL_AE_MODE_OFF:CaptureRequest.CONTROL_AE_MODE_ON);
        if(supportsManualIso()){Range<Integer> r=isoRange();int value=manualIso?iso:Math.max(r.getLower(),Math.min(r.getUpper(),400));request.set(CaptureRequest.SENSOR_SENSITIVITY,Math.max(r.getLower(),Math.min(r.getUpper(),value)));}
        if(manualExposure&&supportsManualExposure()){Range<Long> r=exposureRange();request.set(CaptureRequest.SENSOR_EXPOSURE_TIME,Math.max(r.getLower(),Math.min(r.getUpper(),exposureNs)));}
        session.setRepeatingRequest(request.build(),null,null);
    }catch(Exception e){if(listener!=null)listener.onError("Camera rejected control: "+e.getMessage());}}
    public void close(){if(session!=null){session.close();session=null;}if(device!=null){device.close();device=null;}request=null;}
}
