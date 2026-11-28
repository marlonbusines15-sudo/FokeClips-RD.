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
  private Button pick, analyze, remote;
  private EditText endpoint, videoUrl;
  private Uri input;
  private long duration;
  private final int accent=0xff55e2a8;
  private static final int PICK=71;
  private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
  private TextView label(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;}
  private Button button(String s){Button b=new Button(this);b.setText(s);b.setAllCaps(false);return b;}
  private void add(View v){root.addView(v,new LinearLayout.LayoutParams(-1,-2));}
  @Override public void onCreate(Bundle b){
    super.onCreate(b); ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
    root=new LinearLayout(this);root.setOrientation(1);root.setPadding(dp(20),dp(28),dp(20),dp(24));root.setBackgroundColor(0xff11151c);scroll.addView(root);setContentView(scroll);
    add(label("FOKECLIPS RD",30,accent));add(label("Estudio de clips · versión 0.1",15,0xffb8c0cb));
    source=label("Selecciona un video que tengas permiso de editar.",16,-1);add(source);
    pick=button("Seleccionar video del teléfono");add(pick);
    pick.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("video/*");i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,PICK);});
    analyze=button("Detectar momentos destacados");analyze.setEnabled(false);add(analyze);
    analyze.setOnClickListener(v->{Uri u=input;busy(true,"Analizando cambios visuales…");results.removeAllViews();worker.execute(()->scan(u));});
    status=label("El análisis local propone momentos; no predice viralidad con IA.",14,0xffb8c0cb);add(status);
    results=new LinearLayout(this);results.setOrientation(1);add(results);
    add(label("Análisis IA en servidor (opcional)",21,accent));
    add(label("Requiere desplegar el servidor incluido en el repositorio con HTTPS.",14,0xffb8c0cb));
    endpoint=new EditText(this);endpoint.setSingleLine(true);endpoint.setHint("https://tu-servidor.example");endpoint.setInputType(17);add(endpoint);
    videoUrl=new EditText(this);videoUrl.setSingleLine(true);videoUrl.setHint("URL de video o directo autorizado");videoUrl.setInputType(17);add(videoUrl);
    remote=button("Analizar con IA remota");add(remote);
    remote.setOnClickListener(v->{String ep=endpoint.getText().toString().trim(),url=videoUrl.getText().toString().trim();if(!ep.startsWith("https://")||!url.startsWith("https://")){status.setText("Introduce dos URLs HTTPS válidas.");return;}results.removeAllViews();busy(true,"Enviando solicitud de análisis IA…");worker.execute(()->remoteAnalyze(ep,url));});
  }
  @Override protected void onActivityResult(int req,int code,Intent data){super.onActivityResult(req,code,data);if(req==PICK&&code==RESULT_OK&&data!=null){input=data.getData();results.removeAllViews();source.setText("Video seleccionado");analyze.setEnabled(true);status.setText("Listo para analizar.");}}
  private void busy(boolean b,String msg){runOnUiThread(()->{status.setText(msg);pick.setEnabled(!b);analyze.setEnabled(!b&&input!=null);if(remote!=null)remote.setEnabled(!b);});}
  private static class Moment {long start;double score;Moment(long t,double s){start=t;score=s;}}
  private void scan(Uri u){
    MediaMetadataRetriever r=new MediaMetadataRetriever();
    try{
      r.setDataSource(this,u);duration=Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
      if(duration<1000)throw new IOException("Video demasiado corto");
      long step=Math.max(2000,duration/500), clip=Math.min(30000,duration);
      int[] prev=null;ArrayList<Moment> candidates=new ArrayList<>();
      for(long t=0;t<duration;t+=step){
        Bitmap frame=r.getScaledFrameAtTime(t*1000,MediaMetadataRetriever.OPTION_CLOSEST,32,18);
        if(frame==null)continue;int[] pix=new int[576];frame.getPixels(pix,0,32,0,0,32,18);frame.recycle();
        if(prev!=null){double diff=0;for(int j=0;j<pix.length;j++){int a=pix[j],b=prev[j];diff+=Math.abs(Color.red(a)-Color.red(b))+Math.abs(Color.green(a)-Color.green(b))+Math.abs(Color.blue(a)-Color.blue(b));}
          candidates.add(new Moment(Math.max(0,Math.min(duration-clip,t-clip/3)),diff/(pix.length*765.0)));}
        prev=pix;
      }
      candidates.sort((a,b)->Double.compare(b.score,a.score));ArrayList<Moment> best=new ArrayList<>();
      for(Moment m:candidates){boolean far=true;for(Moment n:best)if(Math.abs(m.start-n.start)<clip)far=false;if(far)best.add(m);if(best.size()==5)break;}
      if(best.isEmpty())best.add(new Moment(0,0));
      runOnUiThread(()->{int i=0;for(Moment m:best){final long st=m.start;final long en=Math.min(duration,st+clip);TextView t=label("Candidato "+(++i)+" · "+fmt(st)+" – "+fmt(en),17,-1);results.addView(t);Button save=button("Guardar clip MP4");results.addView(save);save.setOnClickListener(v->{busy(true,"Exportando clip…");worker.execute(()->export(u,st,en));});} });
      busy(false,"Análisis visual completado. Revisa los candidatos.");
    }catch(Exception e){busy(false,"Error: "+e.getMessage());}finally{r.release();}
  }
  private String fmt(long ms){long s=ms/1000;return String.format(Locale.US,"%02d:%02d:%02d",s/3600,(s/60)%60,s%60);}
  private void export(Uri u,long start,long end){
    MediaExtractor ex=new MediaExtractor();MediaMuxer mux=null;File tmp=null;
    try{
      ex.setDataSource(this,u,null);tmp=File.createTempFile("foke",".mp4",getCacheDir());mux=new MediaMuxer(tmp.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
      HashMap<Integer,Integer> tracks=new HashMap<>();int video=-1,bufsize=4*1024*1024;
      for(int i=0;i<ex.getTrackCount();i++){MediaFormat f=ex.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);if(mime==null)continue;
        if(mime.startsWith("video/")||mime.startsWith("audio/")){tracks.put(i,mux.addTrack(f));if(mime.startsWith("video/")){video=i;if(f.containsKey(MediaFormat.KEY_ROTATION))mux.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION));}
        if(f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))bufsize=Math.max(bufsize,f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));}}
      if(video<0)throw new IOException("No hay pista de video");
      ex.selectTrack(video);ex.seekTo(start*1000,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);long base=ex.getSampleTime();if(base<0)throw new IOException("No se pudo ubicar el inicio");
      ex.unselectTrack(video);for(int i:tracks.keySet())ex.selectTrack(i);ex.seekTo(base,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);mux.start();
      ByteBuffer buf=ByteBuffer.allocateDirect(bufsize);MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
      while(true){long t=ex.getSampleTime();int tr=ex.getSampleTrackIndex();if(t<0||tr<0)break;if(t>=end*1000){ex.advance();continue;}if(t<base){ex.advance();continue;}buf.clear();int n=ex.readSampleData(buf,0);if(n<0)break;info.set(0,n,t-base,(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);mux.writeSampleData(tracks.get(tr),buf,info);ex.advance();}
      mux.stop();mux.release();mux=null;saveVideo(new FileInputStream(tmp));busy(false,"Clip guardado en Videos/FokeClips RD. Inicio ajustado al fotograma clave.");
    }catch(Exception e){busy(false,"No se pudo exportar: "+e.getMessage());}finally{ex.release();if(mux!=null)try{mux.release();}catch(Exception ignored){}if(tmp!=null)tmp.delete();}
  }
  private void saveVideo(InputStream in)throws IOException{
    ContentValues cv=new ContentValues();cv.put(MediaStore.Video.Media.DISPLAY_NAME,"FokeClips-"+System.currentTimeMillis()+".mp4");cv.put(MediaStore.Video.Media.MIME_TYPE,"video/mp4");cv.put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/FokeClips RD");cv.put(MediaStore.Video.Media.IS_PENDING,1);
    Uri dest=getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,cv);if(dest==null){in.close();throw new IOException("No se pudo crear el archivo");}
    try(InputStream src=in;OutputStream out=getContentResolver().openOutputStream(dest)){if(out==null)throw new IOException("No se pudo abrir el archivo");byte[] buf=new byte[65536];int n;while((n=src.read(buf))!=-1)out.write(buf,0,n);}
    catch(Exception e){getContentResolver().delete(dest,null,null);throw new IOException(e);}
    cv.clear();cv.put(MediaStore.Video.Media.IS_PENDING,0);getContentResolver().update(dest,cv,null,null);
  }
  private HttpURLConnection connection(String url)throws Exception{URL u=new URL(url);if(!"https".equals(u.getProtocol()))throw new IOException("Solo HTTPS");HttpURLConnection c=(HttpURLConnection)u.openConnection();c.setConnectTimeout(15000);c.setReadTimeout(120000);return c;}
  private String json(HttpURLConnection c)throws Exception{try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);return out.toString("UTF-8");}finally{c.disconnect();}}
  private void remoteAnalyze(String ep,String url){
    try{
      final String base=ep.replaceAll("/+$","");HttpURLConnection c=connection(base+"/jobs");c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");
      try(OutputStream o=c.getOutputStream()){o.write(new org.json.JSONObject().put("url",url).toString().getBytes("UTF-8"));}
      String id=new org.json.JSONObject(json(c)).getString("id");
      for(int n=0;n<360;n++){Thread.sleep(5000);org.json.JSONObject j=new org.json.JSONObject(json(connection(base+"/jobs/"+id)));String state=j.getString("status");
        if(state.equals("error"))throw new IOException(j.optString("error","Error del servidor"));
        if(state.equals("done")){org.json.JSONArray clips=j.getJSONArray("clips");runOnUiThread(()->{for(int k=0;k<clips.length();k++){org.json.JSONObject clip=clips.optJSONObject(k);if(clip==null)continue;String path=clip.optString("path");results.addView(label(clip.optString("title","Clip destacado"),17,-1));Button dl=button("Descargar clip IA");results.addView(dl);dl.setOnClickListener(v->{busy(true,"Descargando…");worker.execute(()->{try{HttpURLConnection download=connection(base+path);try{saveVideo(download.getInputStream());}finally{download.disconnect();}busy(false,"Clip guardado en Videos/FokeClips RD.");}catch(Exception e){busy(false,"Error: "+e.getMessage());}});});}});busy(false,"Análisis IA completado.");return;}
        busy(true,"Servidor: "+state);
      }throw new IOException("El análisis sigue pendiente; tiempo de espera agotado.");
    }catch(Exception e){busy(false,"Error del servidor: "+e.getMessage());}
  }
}
