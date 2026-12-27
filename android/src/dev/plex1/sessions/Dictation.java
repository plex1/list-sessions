package dev.plex1.sessions;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.pm.PackageManager;
import android.media.*;
import android.util.Base64;
import android.view.View;
import android.widget.*;
import org.json.JSONObject;
import java.util.Locale;
import static dev.plex1.sessions.Ui.*;

/** Audio stays in memory. Only an accepted recording leaves the phone. */
final class Dictation {
    static final int PERMISSION=728, RATE=16000, BYTES_PER_SECOND=RATE*2;
    private final MainActivity ui;
    private final LinearLayout tools, recording;
    private final TextView mic, timer;
    private Capture capture;
    private boolean transcribing;
    private String permissionDraft;

    Dictation(MainActivity ui,LinearLayout tools){
        this.ui=ui;this.tools=tools;
        mic=ui.button("Mic",GREEN,DARKGREEN,this::start);
        mic.setContentDescription("Dictate into draft");
        tools.addView(mic);
        recording=ui.box(true);ui.pad(recording,8,2);
        recording.setVisibility(View.GONE);
        timer=ui.label("",15,RED,true);
        recording.addView(timer,ui.flex());
        recording.addView(ui.button("Discard",DIM,CARD,this::discard));
        ui.gap(recording,6);
        recording.addView(ui.button("Done",BG,GREEN,()->{
            if(capture!=null)capture.finish=true;
        }));
        ui.page.addView(recording);
    }
    void permission(boolean granted){
        if(permissionDraft==null || !permissionDraft.equals(ui.draftId))return;
        permissionDraft=null;
        if(granted)start();
        else ui.toast("Allow microphone access to dictate.");
    }
    void start(){
        if(capture!=null || transcribing || ui.draftId==null || ui.connection==null)return;
        if(ui.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            permissionDraft=ui.draftId;
            ui.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},PERMISSION);
            return;
        }
        Capture next=new Capture(ui.draftId);
        capture=next;
        tools.setVisibility(View.GONE);
        recording.setVisibility(View.VISIBLE);
        ui.composer.setEnabled(false);
        ui.sendButton.setEnabled(false);
        next.runTimer();
        new Thread(next,"Sessions microphone").start();
    }
    void discard(){
        if(capture==null)return;
        capture.finish=true;
        capture=null;
        restore();
    }
    boolean recording(){return capture!=null;}
    private void restore(){
        recording.setVisibility(View.GONE);
        tools.setVisibility(View.VISIBLE);
        ui.composer.setEnabled(true);
        ui.sendButton.setEnabled(true);
    }

    private final class Capture implements Runnable {
        final String draft;
        volatile boolean finish;
        volatile int count;
        Capture(String draft){this.draft=draft;}
        void runTimer(){
            if(capture!=this)return;
            int seconds=count/BYTES_PER_SECOND;
            timer.setText(String.format(Locale.ROOT,"●  %d:%02d / 1:00",seconds/60,seconds%60));
            ui.handler.postDelayed(this::runTimer,250);
        }
        @SuppressLint("MissingPermission")
        public void run(){
            byte[] pcm=new byte[BYTES_PER_SECOND*60];
            AudioRecord source=null;
            String failure=null;
            try{
                int min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
                source=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,RATE,
                    AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min,8192));
                if(!finish)source.startRecording();
                while(!finish && count<pcm.length){
                    int n=source.read(pcm,count,Math.min(3200,pcm.length-count));
                    if(n<=0)throw new IllegalStateException();
                    count+=n;
                }
            }catch(RuntimeException ex){
                failure="Couldn’t record. Check microphone access and try again.";
            }finally{
                if(source!=null)source.release();
            }
            String error=failure;
            ui.handler.post(()->{
                if(capture!=this)return;
                discard();
                if(!draft.equals(ui.draftId))return;
                if(error!=null)ui.toast(error);
                else if(count<BYTES_PER_SECOND/4)ui.toast("Recording too short.");
                else transcribe(draft,pcm,count);
            });
        }
    }

    private void transcribe(String draft,byte[] pcm,int count){
        Connection connection=ui.connection;
        if(connection==null)return;
        String original=ui.composer.getText().toString();
        int cursor=Math.max(0,ui.composer.getSelectionEnd());
        JSONObject request=ui.terminalRequest("dictate","workspace",ui.workspace,
            "draft",original.substring(Math.max(0,cursor-500),cursor));
        transcribing=true;
        mic.setText("…");mic.setEnabled(false);
        ui.toast("Transcribing on your computer…");
        new Thread(()->{
            String text=null,error=null;
            try{
                request.put("audio",Base64.encodeToString(pcm,0,count,Base64.NO_WRAP|Base64.URL_SAFE));
                text=connection.independentRequest(request).getString("text");
            }catch(Exception e){
                error=e instanceof Connection.RemoteError?e.getMessage():"Dictation failed. Check your connection.";
            }
            String result=text, failure=error;
            ui.handler.post(()->{
                transcribing=false;
                if(ui.voice!=this || connection!=ui.connection)return;
                mic.setEnabled(true);mic.setText("Mic");
                if(!draft.equals(ui.draftId)){ui.toast("Session changed. Dictation discarded.");return;}
                if(failure!=null){ui.toast(failure);return;}
                insert(ui.composer,original,cursor,result);
                ui.saveDraft();
            });
        },"Sessions transcription").start();
    }

    static void insert(EditText editor,String original,int cursor,String text){
        String current=editor.getText().toString();
        int at=original.equals(current)?cursor:current.length();
        String prefix=at>0 && !Character.isWhitespace(current.charAt(at-1))?" ":"";
        String suffix=at<current.length() && !Character.isWhitespace(current.charAt(at))?" ":"";
        String addition=prefix+text.trim()+suffix;
        editor.getText().insert(at,addition);
        editor.setSelection(at+addition.length());
    }
}
