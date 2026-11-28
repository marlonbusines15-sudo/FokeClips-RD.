package rd.fokeclips.app;
import android.content.Context;
import android.media.*;
import android.net.Uri;
import java.io.*;
import java.nio.*;
import java.util.*;
import org.json.*;
import org.vosk.Model;
import org.vosk.Recognizer;

final class LocalSpeech {
 interface Stop { boolean stopped(); }
 static final class Word {String text;long start,end;Word(String t,long s,long e){text=t;start=s;end=e;}}
 static final class Result {
   final List<Word> words=new ArrayList<>();
   void add(String json)throws JSONException{JSONArray a=new JSONObject(json).optJSONArray("result");if(a==null)return;for(int i=0;i<a.length();i++){JSONObject w=a.getJSONObject(i);words.add(new Word(w.getString("word"),(long)(w.getDouble("start")*1000),(long)(w.getDouble("end")*1000)));}}
   String text(long s,long e){StringBuilder b=new StringBuilder();for(Word w:words)if(w.start>=s&&w.start<e)b.append(w.text).append(' ');return b.toString().trim();}
   double score(long s,long e){String t=text(s,e);if(t.isEmpty())return 0;double k=0;for(String w:t.split(" "))if(Arrays.asList("mira","mentira","verdad","problema","escucha","increíble","dime","cállate","respeto","peleando","pelea","diablo","espera","atención","oye","loco").contains(w))k+=.08;return Math.min(.65,k)+Math.min(.15,t.length()/2000.0);}
 }
 private static void copy(Context c,String asset,File dest)throws IOException{
  String[] names=c.getAssets().list(asset);
  if(names!=null&&names.length>0){if(!dest.exists()&&!dest.mkdirs())throw new IOException("No se puede crear modelo");for(String n:names)copy(c,asset+"/"+n,new File(dest,n));}
  else try(InputStream in=c.getAssets().open(asset);OutputStream out=new FileOutputStream(dest)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
 }
 static Result analyze(Context c,Uri u,Stop stop)throws Exception{
   File modelDir=new File(c.getFilesDir(),"vosk-es-v1");File ready=new File(modelDir,".ready");
   if(!ready.exists()){copy(c,"model-es",modelDir);if(!ready.createNewFile()&&!ready.exists())throw new IOException("Modelo incompleto");}
   MediaExtractor ex=new MediaExtractor();MediaCodec codec=null;Model model=null;Recognizer rec=null;
   Result result=new Result();
   try{
    if("https".equals(u.getScheme()))ex.setDataSource(u.toString(),new HashMap<String,String>());else if("file".equals(u.getScheme()))ex.setDataSource(u.getPath());else ex.setDataSource(c,u,null);
    MediaFormat f=null;for(int i=0;i<ex.getTrackCount();i++){MediaFormat x=ex.getTrackFormat(i);String m=x.getString(MediaFormat.KEY_MIME);if(m!=null&&m.startsWith("audio/")){f=x;ex.selectTrack(i);break;}}
    if(f==null)return result;
    int rate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE),channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
    model=new Model(modelDir.getAbsolutePath());rec=new Recognizer(model,16000f);rec.setWords(true);
    codec=MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));codec.configure(f,null,null,0);codec.start();
    boolean inputDone=false,outputDone=false;MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();double phase=0;
    while(!outputDone&&!stop.stopped()){
      if(!inputDone){int idx=codec.dequeueInputBuffer(10000);if(idx>=0){ByteBuffer b=codec.getInputBuffer(idx);b.clear();int n=ex.readSampleData(b,0);if(n<0){codec.queueInputBuffer(idx,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}else{codec.queueInputBuffer(idx,0,n,ex.getSampleTime(),0);ex.advance();}}}
      int idx=codec.dequeueOutputBuffer(info,10000);
      if(idx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){MediaFormat o=codec.getOutputFormat();rate=o.getInteger(MediaFormat.KEY_SAMPLE_RATE);channels=o.getInteger(MediaFormat.KEY_CHANNEL_COUNT);if(o.containsKey(MediaFormat.KEY_PCM_ENCODING)&&o.getInteger(MediaFormat.KEY_PCM_ENCODING)!=android.media.AudioFormat.ENCODING_PCM_16BIT)throw new IOException("PCM no compatible");}
      if(idx>=0){ByteBuffer b=codec.getOutputBuffer(idx);if(b!=null&&info.size>0){b.position(info.offset);b.limit(info.offset+info.size);b.order(ByteOrder.LITTLE_ENDIAN);short[] pcm=new short[(int)Math.ceil((info.size/(2.0*channels))*16000/rate)+4];int n=0;
        while(b.remaining()>=channels*2){int sum=0;for(int ch=0;ch<channels;ch++)sum+=b.getShort();phase+=16000;while(phase>=rate){pcm[n++]=(short)(sum/channels);phase-=rate;}}
        if(n>0&&rec.acceptWaveForm(pcm,n))result.add(rec.getResult());
      }outputDone=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;codec.releaseOutputBuffer(idx,false);}
    }
    if(!stop.stopped())result.add(rec.getFinalResult());return result;
   }finally{if(codec!=null)try{codec.release();}catch(Exception ignored){}ex.release();if(rec!=null)rec.close();if(model!=null)model.close();}
 }
}
