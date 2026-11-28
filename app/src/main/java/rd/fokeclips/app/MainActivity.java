package rd.fokeclips.app;

import android.app.Activity;
import android.os.Bundle;
import android.content.*;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public class MainActivity extends Activity {
  private final ExecutorService worker=Executors.newSingleThreadExecutor();
  private LinearLayout root, results;
  private TextView status, source;
  private Button pick, analyze, stop;
  private volatile boolean cancelled=false;
  private LocalSpeech.Result speech;
  private EditText videoUrl;
  private Uri input;
  private long duration;
  private final int accent=0xff55e2a8;
  private static final int PICK=71,LIVE=72,PERMISSIONS=73;
  private EditText liveUrl;
  private Button liveStart;
  private Uri autoSource;
  private final android.os.Handler liveHandler=new android.os.Handler(android.os.Looper.getMainLooper());
  private final Runnable livePoll=new Runnable(){public void run(){checkLive();liveHandler.postDelayed(this,1200);}};
  private void requestLive(){
    if(LiveCaptureService.active){startService(new Intent(this,LiveCaptureService.class).setAction(LiveCaptureService.STOP));return;}
    java.util.ArrayList<String> permissions=new java.util.ArrayList<>();
    if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)permissions.add(android.Manifest.permission.RECORD_AUDIO);
    if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)permissions.add(android.Manifest.permission.POST_NOTIFICATIONS);
    if(!permissions.isEmpty()){requestPermissions(permissions.toArray(new String[0]),PERMISSIONS);return;}
    askProjection();
  }
  @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==PERMISSIONS)askProjection();}
  private void askProjection(){startActivityForResult(getSystemService(android.media.projection.MediaProjectionManager.class).createScreenCaptureIntent(),LIVE);}
  private void checkLive(){
    if(liveStart==null)return;
    liveStart.setText(LiveCaptureService.active?"Detener captura en vivo":"Iniciar captura de YouTube (2 min)");
    android.content.SharedPreferences prefs=getSharedPreferences("live",MODE_PRIVATE);
    String path=prefs.getString("path","");
    if(!path.isEmpty()&&!LiveCaptureService.active&&pick.isEnabled()){
      prefs.edit().remove("path").apply();input=Uri.fromFile(new File(path));autoSource=input;source.setText("Captura en vivo seleccionada");startScan(input);
    }else if(LiveCaptureService.active&&pick.isEnabled())status.setText(prefs.getString("status","Iniciando captura…"));else if(pick.isEnabled()&&input==null&&!prefs.getString("status","").isEmpty())status.setText(prefs.getString("status",""));
  }
  @Override protected void onResume(){super.onResume();liveHandler.removeCallbacks(livePoll);liveHandler.post(livePoll);}
  @Override protected void onPause(){liveHandler.removeCallbacks(livePoll);super.onPause();}
  private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
  private TextView label(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;}
  private Button button(String s){Button b=new Button(this);b.setText(s);b.setAllCaps(false);return b;}
  private void add(View v){root.addView(v,new LinearLayout.LayoutParams(-1,-2));}
  @Override public void onCreate(Bundle b){
    super.onCreate(b); ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
    root=new LinearLayout(this);root.setOrientation(1);root.setPadding(dp(20),dp(28),dp(20),dp(24));root.setBackgroundColor(0xff11151c);scroll.addView(root);setContentView(scroll);
    add(label("FOKECLIPS RD",30,accent));add(label("Estudio de clips · versión 0.4",15,0xffb8c0cb));
    source=label("Selecciona un video que tengas permiso de editar.",16,-1);add(source);
    pick=button("Seleccionar video del teléfono");add(pick);
    pick.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("video/*");i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,PICK);});
    analyze=button("Detectar momentos destacados");analyze.setEnabled(false);add(analyze);
    analyze.setOnClickListener(v->startScan(input));
    stop=button("Detener análisis");stop.setEnabled(false);add(stop);stop.setOnClickListener(v->{cancelled=true;status.setText("Deteniendo…");});
    status=label("Procesamiento en el teléfono. Los candidatos no garantizan viralidad.",14,0xffb8c0cb);add(status);
    results=new LinearLayout(this);results.setOrientation(1);add(results);
    add(label("Transmisión de YouTube",21,accent));
    add(label("Abre la emisión autorizada, activa la captura de pantalla y reproduce en pantalla completa. Al volver, se detectarán y guardarán hasta 3 clips. La captura depende del permiso de audio y video de Android y de la aplicación de origen.",14,0xffb8c0cb));
    liveUrl=new EditText(this);liveUrl.setSingleLine(true);liveUrl.setHint("Pega el enlace del directo (opcional)");liveUrl.setInputType(17);add(liveUrl);
    liveStart=button("Iniciar captura de YouTube (2 min)");add(liveStart);liveStart.setOnClickListener(v->{if(pick.isEnabled())requestLive();});
    add(label("Video HTTPS autorizado",21,accent));
    videoUrl=new EditText(this);videoUrl.setSingleLine(true);videoUrl.setHint("https://.../video.mp4");videoUrl.setInputType(17);add(videoUrl);
    Button direct=button("Analizar video desde enlace");add(direct);
    direct.setOnClickListener(v->{if(!pick.isEnabled())return;String raw=videoUrl.getText().toString().trim();Uri u=Uri.parse(raw);String host=u.getHost();if(!"https".equals(u.getScheme())||host==null||host.contains("youtube.com")||host.equals("youtu.be")){status.setText("Se requiere una URL HTTPS de un archivo multimedia autorizado; no una página de YouTube.");return;}startScan(u);});
  }
  private void startScan(Uri u){if(u==null||!pick.isEnabled())return;cancelled=false;results.removeAllViews();busy(true,"Analizando audio e imagen en el teléfono…");worker.execute(()->scan(u));}
  private void data(MediaMetadataRetriever r,Uri u){if("https".equals(u.getScheme()))r.setDataSource(u.toString(),new HashMap<String,String>());else if("file".equals(u.getScheme()))r.setDataSource(u.getPath());else r.setDataSource(this,u);}
  private void data(MediaExtractor e,Uri u)throws IOException{if("https".equals(u.getScheme()))e.setDataSource(u.toString(),new HashMap<String,String>());else if("file".equals(u.getScheme()))e.setDataSource(u.getPath());else e.setDataSource(this,u,null);}
  @Override protected void onActivityResult(int req,int code,Intent data){super.onActivityResult(req,code,data);
    if(req==LIVE&&code==RESULT_OK&&data!=null){
      Intent service=new Intent(this,LiveCaptureService.class).putExtra("result",code).putExtra("grant",data);
      startForegroundService(service);
      String raw=liveUrl.getText().toString().trim();
      if(!raw.isEmpty()){
        Uri url=Uri.parse(raw);String h=url.getHost();
        if("https".equals(url.getScheme())&&h!=null&&(h.equals("youtu.be")||h.equals("youtube.com")||h.endsWith(".youtube.com"))){
          try{startActivity(new Intent(Intent.ACTION_VIEW,url));}catch(Exception ignored){}
        }
      }
      return;
    }
    if(req==PICK&&code==RESULT_OK&&data!=null){input=data.getData();autoSource=null;results.removeAllViews();source.setText("Video seleccionado");analyze.setEnabled(true);status.setText("Listo para analizar.");}}
  private void busy(boolean b,String msg){runOnUiThread(()->{status.setText(msg);pick.setEnabled(!b);analyze.setEnabled(!b&&input!=null);if(stop!=null)stop.setEnabled(b);});}
  private static class Moment {long start;double score;Moment(long t,double s){start=t;score=s;}}
  private void scan(Uri u){
    MediaMetadataRetriever r=new MediaMetadataRetriever();
    try{
      data(r,u);duration=Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
      if(duration<1000)throw new IOException("Video demasiado corto");
      long step=Math.max(2000,duration/500), clip=Math.min(30000,duration);
      speech=null;try{speech=LocalSpeech.analyze(this,u,()->cancelled);}catch(Exception | LinkageError e){busy(true,"Modelo de voz no disponible; analizando imagen.");}
      if(cancelled){busy(false,"Análisis detenido.");return;}
      final LocalSpeech.Result words=speech;
      int[] prev=null;ArrayList<Moment> candidates=new ArrayList<>();
      for(long t=0;t<duration;t+=step){
        if(cancelled){busy(false,"Análisis detenido.");return;}Bitmap frame=r.getScaledFrameAtTime(t*1000,MediaMetadataRetriever.OPTION_CLOSEST,32,18);
        if(frame==null)continue;int[] pix=new int[576];frame.getPixels(pix,0,32,0,0,32,18);frame.recycle();
        if(prev!=null){double diff=0;for(int j=0;j<pix.length;j++){int a=pix[j],b=prev[j];diff+=Math.abs(Color.red(a)-Color.red(b))+Math.abs(Color.green(a)-Color.green(b))+Math.abs(Color.blue(a)-Color.blue(b));}
          candidates.add(new Moment(Math.max(0,Math.min(duration-clip,t-clip/3)),diff/(pix.length*765.0)));}
        prev=pix;
      }
      if(words!=null){for(Moment m:candidates)m.score+=words.score(m.start,m.start+clip);for(long t=0;t<duration;t+=10000){long st=Math.max(0,Math.min(duration-clip,t));double score=words.score(st,st+clip);if(score>0)candidates.add(new Moment(st,score));}}
      candidates.sort((a,b)->Double.compare(b.score,a.score));ArrayList<Moment> best=new ArrayList<>();
      for(Moment m:candidates){boolean far=true;for(Moment n:best)if(Math.abs(m.start-n.start)<clip)far=false;if(far)best.add(m);if(best.size()==5)break;}
      if(best.isEmpty())best.add(new Moment(0,0));
      runOnUiThread(()->{int i=0;for(Moment m:best){final long st=m.start;final long en=Math.min(duration,st+clip);TextView t=label("Candidato "+(++i)+" · "+fmt(st)+" – "+fmt(en),17,-1);results.addView(t);if(words!=null){String transcript=words.text(st,en);if(!transcript.isEmpty())results.addView(label(transcript,14,0xffb8c0cb));}Button save=button("Guardar clip MP4");results.addView(save);save.setOnClickListener(v->{if(!pick.isEnabled())return;cancelled=false;busy(true,"Exportando clip…");worker.execute(()->export(u,st,en,true));});} });
      if(u.equals(autoSource)){
        autoSource=null;int count=0, saved=0;
        for(Moment m:best){if(cancelled||count++>=3)break;busy(true,"Guardando candidatos de la captura…");if(export(u,m.start,Math.min(duration,m.start+clip),false))saved++;}
        busy(false, cancelled ? "Análisis detenido. Clips guardados: "+saved : "Clips guardados: "+saved+". "+(saved==0?"No se pudo exportar; revisa el video y el espacio disponible.":"Consulta Movies/FokeClips RD."));
      }else busy(false,words==null?"Análisis visual completado.":"Análisis local de audio e imagen completado. Revisa los candidatos.");
    }catch(Exception e){busy(false,"Error: "+e.getMessage());}finally{try{r.release();}catch(Exception ignored){}}
  }
  private String fmt(long ms){long s=ms/1000;return String.format(Locale.US,"%02d:%02d:%02d",s/3600,(s/60)%60,s%60);}
  private boolean export(Uri u,long start,long end,boolean showResult){
    MediaExtractor ex=new MediaExtractor();MediaMuxer mux=null;File tmp=null;
    try{
      data(ex,u);tmp=File.createTempFile("foke",".mp4",getCacheDir());mux=new MediaMuxer(tmp.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
      HashMap<Integer,Integer> tracks=new HashMap<>();int video=-1,bufsize=4*1024*1024;
      for(int i=0;i<ex.getTrackCount();i++){MediaFormat f=ex.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);if(mime==null)continue;
        if(mime.startsWith("video/")||mime.startsWith("audio/")){tracks.put(i,mux.addTrack(f));if(mime.startsWith("video/")){video=i;if(f.containsKey(MediaFormat.KEY_ROTATION))mux.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION));}
        if(f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))bufsize=Math.max(bufsize,f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));}}
      if(video<0)throw new IOException("No hay pista de video");
      ex.selectTrack(video);ex.seekTo(start*1000,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);long base=ex.getSampleTime();if(base<0)throw new IOException("No se pudo ubicar el inicio");
      ex.unselectTrack(video);for(int i:tracks.keySet())ex.selectTrack(i);ex.seekTo(base,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);mux.start();
      ByteBuffer buf=ByteBuffer.allocateDirect(bufsize);MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
      while(true){if(cancelled)throw new IOException("Exportación detenida");long t=ex.getSampleTime();int tr=ex.getSampleTrackIndex();if(t<0||tr<0)break;if(t>=end*1000)break;if(t<base){ex.advance();continue;}buf.clear();int n=ex.readSampleData(buf,0);if(n<0)break;info.set(0,n,t-base,(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);mux.writeSampleData(tracks.get(tr),buf,info);ex.advance();}
      mux.stop();mux.release();mux=null;saveVideo(new FileInputStream(tmp));if(showResult)busy(false,"Clip guardado en Videos/FokeClips RD. Inicio ajustado al fotograma clave.");return true;
    }catch(Exception e){if(showResult)busy(false,"No se pudo exportar: "+e.getMessage());return false;}finally{ex.release();if(mux!=null)try{mux.release();}catch(Exception ignored){}if(tmp!=null)tmp.delete();}
  }
  private void saveVideo(InputStream in)throws IOException{
    ContentValues cv=new ContentValues();cv.put(MediaStore.Video.Media.DISPLAY_NAME,"FokeClips-"+System.currentTimeMillis()+".mp4");cv.put(MediaStore.Video.Media.MIME_TYPE,"video/mp4");cv.put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/FokeClips RD");cv.put(MediaStore.Video.Media.IS_PENDING,1);
    Uri dest=getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,cv);if(dest==null){in.close();throw new IOException("No se pudo crear el archivo");}
    try(InputStream src=in;OutputStream out=getContentResolver().openOutputStream(dest)){if(out==null)throw new IOException("No se pudo abrir el archivo");byte[] buf=new byte[65536];int n;while((n=src.read(buf))!=-1)out.write(buf,0,n);}
    catch(Exception e){getContentResolver().delete(dest,null,null);throw new IOException(e);}
    cv.clear();cv.put(MediaStore.Video.Media.IS_PENDING,0);getContentResolver().update(dest,cv,null,null);
  }
  @Override protected void onDestroy(){liveHandler.removeCallbacks(livePoll);cancelled=true;worker.shutdownNow();super.onDestroy();}
}
