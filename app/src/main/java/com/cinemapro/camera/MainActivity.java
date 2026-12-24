package com.cinemapro.camera;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.os.Bundle;
import android.view.SurfaceHolder;
import android.view.View;
import android.widget.LinearLayout;
import android.view.SurfaceView;
import android.widget.TextView;
import android.widget.Toast;

/** Cinema Pro inspired landscape interface; Camera2 is isolated in CameraController. */
public final class MainActivity extends Activity {
    private static final int REQUEST_CAMERA=7;
    private CameraController camera;
    private SurfaceView preview;
    private TextView status;
    private String resolution="4K", iso="AUTO", shutter="1/48", wb="AUTO", fps="24", lens="1×", look="VENICE CS", focus="AF";
    private boolean previewSurfaceReady;

    @Override public void onCreate(Bundle saved){super.onCreate(saved);getWindow().setFlags(1024,1024);setContentView(com.cinemapro.camera.R.layout.activity_main);
        preview=findViewById(R.id.camera_preview);status=findViewById(R.id.status_text);
        setControl(R.id.resolution_control,"RESOLUTION",resolution,()->pick("Project resolution",new String[]{"4K","2K","Full HD"},v->{resolution=v;refresh();Toast.makeText(this,"Project resolution selected. Recording output is not implemented yet.",Toast.LENGTH_LONG).show();}));
        setControl(R.id.look_control,"LOOK",look,()->pick("Look",new String[]{"VENICE CS","Warm","Cool","Soft","Monochrome"},v->{look=v;refresh();Toast.makeText(this,"Look selected. Color rendering is not applied in this UI-first build.",Toast.LENGTH_LONG).show();}));
        setControl(R.id.fps_control,"FPS",fps,()->pick("Frame rate",new String[]{"24","25","30","50","60","120"},v->{fps=v;refresh();Toast.makeText(this,"Project value updated. Preview frame rate is unchanged until MediaCodec recording is added.",Toast.LENGTH_LONG).show();}));
        setControl(R.id.lens_control,"LENS",lens,()->pick("Camera lens",new String[]{"1×  Main camera"},v->Toast.makeText(this,"Only the selected main camera is available in this build",Toast.LENGTH_SHORT).show()));
        setControl(R.id.iso_control,"ISO",iso,()->pick("ISO",new String[]{"AUTO","100","200","400","800","1600","3200"},v->{iso=v;applyExposureControls();refresh();}));
        setControl(R.id.wb_control,"WB",wb,()->pick("White balance",new String[]{"AUTO","DAYLIGHT","CLOUDY","TUNGSTEN","FLUORESCENT"},v->{wb=v;applyWhiteBalance();refresh();}));
        setControl(R.id.shutter_control,"SHUTTER",shutter,()->pick("Shutter speed",new String[]{"AUTO","1/24","1/48","1/50","1/60","1/120","1/250","1/500"},v->{shutter=v;applyExposureControls();refresh();}));
        setControl(R.id.focus_control,"FOCUS",focus,()->Toast.makeText(this,"Tap to focus and manual focus controls are not enabled yet",Toast.LENGTH_LONG).show());
        findViewById(R.id.menu_button).setOnClickListener(v->showMenu());
        findViewById(R.id.clips_button).setOnClickListener(v->showClips());
        findViewById(R.id.record_button).setOnClickListener(v->Toast.makeText(this,"MediaCodec recording pipeline is not enabled yet",Toast.LENGTH_LONG).show());
        findViewById(R.id.grab_button).setOnClickListener(v->Toast.makeText(this,"Frame capture will be available with the recording pipeline",Toast.LENGTH_SHORT).show());
        preview.getHolder().addCallback(new SurfaceHolder.Callback(){public void surfaceCreated(SurfaceHolder h){previewSurfaceReady=true;openIfReady();}public void surfaceChanged(SurfaceHolder h,int f,int w,int z){}public void surfaceDestroyed(SurfaceHolder h){previewSurfaceReady=false;if(camera!=null)camera.close();}});
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO},REQUEST_CAMERA);else openIfReady();
        refresh();
    }
    private void setControl(int id,String title,String value,Runnable action){LinearLayout item=findViewById(id);((TextView)item.findViewById(R.id.control_label)).setText(title);((TextView)item.findViewById(R.id.control_value)).setText(value);item.setOnClickListener(v->action.run());}
    private void update(int id,String value){((TextView)((LinearLayout)findViewById(id)).findViewById(R.id.control_value)).setText(value);}
    private void refresh(){update(R.id.resolution_control,resolution);update(R.id.look_control,look);update(R.id.fps_control,fps);update(R.id.lens_control,lens);update(R.id.iso_control,iso);update(R.id.wb_control,wb);update(R.id.shutter_control,shutter);update(R.id.focus_control,focus);}
    private void pick(String title,String[] choices,java.util.function.Consumer<String> result){new AlertDialog.Builder(this).setTitle(title).setItems(choices,(d,which)->result.accept(choices[which])).show();}
    private void openIfReady(){if(!previewSurfaceReady||checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)return;camera=new CameraController(this);camera.open(preview.getHolder().getSurface(),new CameraController.Listener(){public void onReady(){runOnUiThread(()->{status.setText("CAMERA READY");applyExposureControls();applyWhiteBalance();});}public void onError(String message){runOnUiThread(()->status.setText("CAMERA ERROR"));}});}
    private void applyExposureControls(){
        if(camera==null)return;
        boolean autoIso=iso.equals("AUTO"), autoShutter=shutter.equals("AUTO");
        if(autoIso&&autoShutter){camera.setManualIso(false,400);camera.setManualExposure(false,1_000_000_000L/48);return;}
        if(autoIso||autoShutter){unsupported("Camera2 manual exposure needs ISO and shutter set together on this device");return;}
        int isoValue=Integer.parseInt(iso);
        long denominator=Long.parseLong(shutter.substring(shutter.indexOf('/')+1));
        long exposureValue=1_000_000_000L/denominator;
        if(!camera.supportsManualIso()||!camera.supportsManualExposure()){unsupported("Manual ISO and shutter are not both supported by this camera");return;}
        android.util.Range<Integer> isoLimits=camera.isoRange();
        android.util.Range<Long> exposureLimits=camera.exposureRange();
        if(isoValue<isoLimits.getLower()||isoValue>isoLimits.getUpper()){unsupported("ISO "+isoValue+" is outside this camera range");return;}
        if(exposureValue<exposureLimits.getLower()||exposureValue>exposureLimits.getUpper()){unsupported("Shutter "+shutter+" is outside this camera range");return;}
        camera.setManualIso(true,isoValue);camera.setManualExposure(true,exposureValue);
    }
    private void applyWhiteBalance(){if(camera==null)return;int mode;switch(wb){case "DAYLIGHT":mode=CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT;break;case "CLOUDY":mode=CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT;break;case "TUNGSTEN":mode=CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT;break;case "FLUORESCENT":mode=CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT;break;default:mode=CaptureRequest.CONTROL_AWB_MODE_AUTO;}int[] supported=camera.supportedAwbModes();for(int candidate:supported)if(candidate==mode){camera.setWhiteBalanceMode(mode);return;}wb="AUTO";camera.setWhiteBalanceMode(CaptureRequest.CONTROL_AWB_MODE_AUTO);unsupported("White balance preset");}
    private void unsupported(String feature){status.setText("UNSUPPORTED");Toast.makeText(this,feature+" is not supported by this camera",Toast.LENGTH_LONG).show();}
    private void showMenu(){pick("Cinema Pro",new String[]{"Project settings","Open project","Cinema library","Dynamic range","Frame lines","Grid lines","Level","Audio settings","Tips"},v->{if(v.equals("Open project"))showProject();else if(v.equals("Frame lines")){View lines=findViewById(R.id.frame_lines);lines.setVisibility(lines.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);}else Toast.makeText(this,v+" settings",Toast.LENGTH_SHORT).show();});}
    private void showProject(){new AlertDialog.Builder(this).setTitle("Project 01").setItems(new String[]{"New project","Open project","Resolution  ·  "+resolution,"Frame rate  ·  "+fps},(d,i)->{if(i==0)Toast.makeText(this,"Project persistence is not implemented yet",Toast.LENGTH_SHORT).show();else if(i==2)pick("Resolution",new String[]{"4K","2K","Full HD"},v->{resolution=v;refresh();Toast.makeText(this,"Project resolution selected. Recording output is not implemented yet.",Toast.LENGTH_LONG).show();});else if(i==3)pick("Project frame rate",new String[]{"24","25","30","50","60"},v->{fps=v;refresh();Toast.makeText(this,"Project value updated. Capture frame rate is not implemented yet.",Toast.LENGTH_LONG).show();});}).show();}
    private void showClips(){new AlertDialog.Builder(this).setTitle("All files").setMessage("No clips have been recorded yet.").setPositiveButton("OK",null).show();}
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){super.onRequestPermissionsResult(request,permissions,results);if(request==REQUEST_CAMERA&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)openIfReady();else status.setText("CAMERA PERMISSION REQUIRED");}
    @Override protected void onResume(){super.onResume();if(previewSurfaceReady&&camera==null)openIfReady();}
    @Override protected void onPause(){if(camera!=null){camera.close();camera=null;}super.onPause();}
}
