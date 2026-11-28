package rd.fokeclips.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import java.io.*;
import java.nio.ByteBuffer;

public class LiveCaptureService extends Service {
    static final String STOP="rd.fokeclips.STOP";
    static volatile boolean active=false;
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private MediaRecorder video;
    private AudioRecord audio;
    private Thread audioThread;
    private volatile boolean recordingAudio;
    private File picture, pcm, finished;
    private boolean started=false, finishing=false;
    private long videoStartNs, audioStartNs;
    private long audioBytes;
    private final Runnable timeout=()->finishCapture();
    private void state(String status,String path) {
        getSharedPreferences("live",MODE_PRIVATE).edit().putString("status",status).putString("path",path).apply();
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(i==null){stopSelf();return START_NOT_STICKY;}
        if(STOP.equals(i.getAction())){finishCapture();return START_NOT_STICKY;}
        if(active)return START_NOT_STICKY;
        active=true;
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("live","Captura en vivo",NotificationManager.IMPORTANCE_LOW));
        PendingIntent end=PendingIntent.getService(this,1,new Intent(this,LiveCaptureService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent open=PendingIntent.getActivity(this,2,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n=new Notification.Builder(this,"live").setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("FokeClips RD · Captura activa").setContentText("Pulsa Detener para preparar tus clips").setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"Detener",end).build()).build();
        startForeground(71,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        try {
            Intent grant=i.getParcelableExtra("grant");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(i.getIntExtra("result",0),grant);
            if(projection==null)throw new IOException("Permiso de captura no disponible");
            projection.registerCallback(new MediaProjection.Callback(){@Override public void onStop(){finishCapture();}},main);
            File dir=new File(getFilesDir(),"live");dir.mkdirs();
            long id=System.currentTimeMillis();
            picture=new File(dir,id+"-video.mp4");pcm=new File(dir,id+".pcm");finished=new File(dir,id+".mp4");
            DisplayMetrics dm=new DisplayMetrics();getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(dm);
            int w=dm.widthPixels,h=dm.heightPixels;float factor=Math.min(1f,1280f/Math.max(w,h));w=Math.max(16,((int)(w*factor)/2)*2);h=Math.max(16,((int)(h*factor)/2)*2);
            video=new MediaRecorder();
            video.setVideoSource(MediaRecorder.VideoSource.SURFACE);video.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            video.setVideoEncoder(MediaRecorder.VideoEncoder.H264);video.setVideoSize(w,h);video.setVideoFrameRate(24);video.setVideoEncodingBitRate(3500000);
            video.setOutputFile(picture.getAbsolutePath());video.prepare();
            display=projection.createVirtualDisplay("FokeClips",w,h,dm.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,video.getSurface(),null,main);
            video.start();started=true;videoStartNs=System.nanoTime();
            try {
                AudioPlaybackCaptureConfiguration cfg=new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).build();
                AudioFormat format=new AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
                int buffer=Math.max(8192,AudioRecord.getMinBufferSize(48000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)*2);
                audio=new AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(buffer).setAudioPlaybackCaptureConfig(cfg).build();
                audio.startRecording();audioStartNs=System.nanoTime();recordingAudio=true;
                audioThread=new Thread(()->{
                    byte[] bytes=new byte[8192];
                    try(FileOutputStream out=new FileOutputStream(pcm)){
                        while(recordingAudio){int count=audio.read(bytes,0,bytes.length);if(count>0){out.write(bytes,0,count);audioBytes+=count;}else break;}
                    }catch(Exception ignored){}
                },"FokeAudio");audioThread.start();
            }catch(Exception e){if(audio!=null){audio.release();audio=null;}}
            state("Grabando. Detén desde la notificación o espera dos minutos.","");
            main.postDelayed(timeout,120000);
        }catch(Exception e){state("No se pudo iniciar: "+e.getMessage(),"");finishCapture();}
        return START_NOT_STICKY;
    }
    private void finishCapture(){
        if(finishing)return;finishing=true;main.removeCallbacks(timeout);
        recordingAudio=false;
        if(audio!=null)try{audio.stop();}catch(Exception ignored){}
        boolean good=false;
        if(video!=null){if(started)try{video.stop();good=true;}catch(Exception ignored){}try{video.release();}catch(Exception ignored){}video=null;}
        if(display!=null){display.release();display=null;}
        if(projection!=null){projection.stop();projection=null;}
        if(!good){state("Captura no disponible o demasiado corta.","");clean();active=false;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return;}
        state("Preparando video para analizar…","");
        new Thread(()->{
            String status="Captura lista para detectar clips.";
            File output=picture;
            try{
                if(audioThread!=null)audioThread.join(1500);
                if(audio!=null){audio.release();audio=null;}
                if(audioBytes>0){merge();output=finished;picture.delete();}
                else status="Captura sin audio interno. Se analizará solo la imagen.";
            }catch(Exception e){if(finished!=null)finished.delete();status="Captura visual lista; el audio no pudo combinarse.";}
            if(pcm!=null)pcm.delete();
            state(status,output.getAbsolutePath());
            main.post(()->{active=false;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});
        },"FokeMux").start();
    }
    private void clean(){if(picture!=null)picture.delete();if(pcm!=null)pcm.delete();if(finished!=null)finished.delete();if(audio!=null){try{audio.release();}catch(Exception ignored){}audio=null;}}
    private void merge()throws Exception{
        MediaExtractor ex=new MediaExtractor();MediaCodec enc=null;MediaMuxer mux=null;boolean muxStarted=false;
        try(FileInputStream in=new FileInputStream(pcm)){
            ex.setDataSource(picture.getAbsolutePath());int vt=-1;
            for(int j=0;j<ex.getTrackCount();j++)if(ex.getTrackFormat(j).getString(MediaFormat.KEY_MIME).startsWith("video/")){vt=j;break;}
            if(vt<0)throw new IOException("Sin video");
            MediaFormat vf=ex.getTrackFormat(vt);ex.selectTrack(vt);
            mux=new MediaMuxer(finished.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);int v=mux.addTrack(vf);
            MediaFormat af=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,48000,1);af.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);af.setInteger(MediaFormat.KEY_BIT_RATE,96000);af.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,8192);
            enc=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);enc.configure(af,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);enc.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();boolean eosIn=false,eosOut=false;long frames=0;int a=-1;byte[] chunk=new byte[8192];long offset=Math.max(0,(audioStartNs-videoStartNs)/1000);
            long deadline=SystemClock.elapsedRealtime()+120000;
            while(!eosOut){
                if(SystemClock.elapsedRealtime()>deadline)throw new IOException("Tiempo límite de audio");
                if(!eosIn){int ix=enc.dequeueInputBuffer(10000);if(ix>=0){ByteBuffer b=enc.getInputBuffer(ix);b.clear();int count=in.read(chunk,0,Math.min(chunk.length,b.remaining()));if(count<0){enc.queueInputBuffer(ix,0,0,offset+frames*1000000/48000,MediaCodec.BUFFER_FLAG_END_OF_STREAM);eosIn=true;}else{count-=count%2;b.put(chunk,0,count);enc.queueInputBuffer(ix,0,count,offset+frames*1000000/48000,0);frames+=count/2;}}}
                int ox=enc.dequeueOutputBuffer(info,10000);
                if(ox==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){a=mux.addTrack(enc.getOutputFormat());mux.start();muxStarted=true;}
                else if(ox>=0){if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){ByteBuffer b=enc.getOutputBuffer(ox);b.position(info.offset);b.limit(info.offset+info.size);mux.writeSampleData(a,b,info);}eosOut=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;enc.releaseOutputBuffer(ox,false);}
            }
            ByteBuffer data=ByteBuffer.allocateDirect(4*1024*1024);
            while(true){data.clear();int size=ex.readSampleData(data,0);if(size<0)break;info.set(0,size,ex.getSampleTime(),(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);mux.writeSampleData(v,data,info);ex.advance();}
            mux.stop();muxStarted=false;
        }finally{ex.release();if(enc!=null){try{enc.stop();}catch(Exception ignored){}enc.release();}if(mux!=null){if(muxStarted)try{mux.stop();}catch(Exception ignored){}mux.release();}}
    }
}
