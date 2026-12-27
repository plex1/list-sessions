package dev.plex1.sessions;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static dev.plex1.sessions.Ui.*;

/** User-initiated file actions, separate from polling and terminal input. */
final class FileActions {
    enum Action { DEFAULT, DOWNLOAD, OPEN, SHARE }
    static final int SAVE_AS=724;
    private final MainActivity ui;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<Dialog> documents=new ArrayList<>();
    private FileTransfer transfer;
    private AlertDialog progress;
    private File saveAs;
    private Runnable pending;

    FileActions(MainActivity ui){this.ui=ui;}

    void reset(){
        if(transfer!=null)transfer.cancel();
        transfer=null;pending=null;
        if(progress!=null)progress.dismiss();
        progress=null;
        for(Dialog d:new ArrayList<>(documents))d.dismiss();
        documents.clear();
    }
    void close(){reset();worker.shutdownNow();}
    void resume(){
        Runnable task=pending;pending=null;
        if(task!=null)task.run();
    }
    void choose(FileLink link,boolean menu,JSONArray parents){
        if(ui.reader==null || ui.pane==null)return;
        JSONObject request=ui.terminalRequest("download","workspace",ui.workspace,
            "source",link.source,"parents",parents);
        String draft=ui.draftId;
        if(menu){
            ui.options(link.path,new String[]{"Download","Open with…","Share…","Copy path"},index->{
                if(index==3){ui.copy(link.path);return;}
                if(!Objects.equals(draft,ui.draftId)){ui.toast("Session changed");return;}
                fetch(request,new Action[]{Action.DOWNLOAD,Action.OPEN,Action.SHARE}[index],link.path);
            });
        }else fetch(request,Action.DEFAULT,link.path);
    }

    private void fetch(JSONObject request,Action action,String path){
        Connection connection=ui.connection;
        if(connection==null || transfer!=null)return;
        FileTransfer job=new FileTransfer();
        transfer=job;
        LinearLayout form=ui.box(false);ui.pad(form,22,12);
        ProgressBar bar=new ProgressBar(ui,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);bar.setIndeterminate(true);
        TextView label=ui.label("Connecting…",14,DIM,false);
        form.addView(bar);ui.gap(form,8);form.addView(label);
        progress=ui.dialog(new File(path).getName()).setView(form)
            .setNegativeButton("Cancel",(d,i)->cancel(job)).setOnCancelListener(d->cancel(job)).show();
        worker.execute(()->{
            long[] last={0};
            try{
                File file=job.fetch(ui,connection,request,(done,total)->{
                    long now=SystemClock.elapsedRealtime();
                    if(done>0 && done<total && now-last[0]<100)return;
                    last[0]=now;
                    ui.handler.post(()->{
                        if(transfer!=job)return;
                        bar.setIndeterminate(false);
                        bar.setProgress(total==0?1000:(int)(1000.0*done/total));
                        label.setText(Formatter.formatShortFileSize(ui,done)+" / "+
                            Formatter.formatShortFileSize(ui,total));
                    });
                });
                String markdown=action==Action.DEFAULT && "text/markdown".equals(SharedFile.mime(file.getName()))
                    && file.length()<=512*1024?new String(java.nio.file.Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8):null;
                ui.handler.post(()->{
                    if(!finish(job) || connection!=ui.connection){SharedFile.discard(file);return;}
                    Runnable ready=()->deliver(file,action,markdown,request);
                    if(ui.active)ready.run();else pending=ready;
                });
            }catch(Exception e){
                ui.handler.post(()->{
                    if(finish(job))ui.dialog("Couldn’t transfer file").setMessage(
                        e.getMessage()==null?"Check the connection and try again.":e.getMessage())
                        .setPositiveButton("OK",null).show();
                });
            }
        });
    }
    private void cancel(FileTransfer job){
        if(transfer==job){transfer=null;progress=null;job.cancel();}
    }
    private boolean finish(FileTransfer job){
        if(transfer!=job)return false;
        transfer=null;progress.dismiss();progress=null;
        return true;
    }
    private void deliver(File file,Action action,String markdown,JSONObject request){
        if(action==Action.DEFAULT){
            String mime=SharedFile.mime(file.getName());
            if(markdown!=null){
                JSONArray parents=request.optJSONArray("parents");
                JSONArray chain=new JSONArray();
                for(int i=0;i<parents.length();i++)chain.put(parents.optString(i));
                chain.put(request.optString("source"));
                preview(file,markdown,chain);
                return;
            }
            if(!"application/pdf".equals(mime) && !"text/html".equals(mime)){
                save(file);return;
            }
        }
        if(action==Action.DOWNLOAD){save(file);return;}
        Intent intent=external(file,action==Action.SHARE);
        try{
            ui.startActivity(action==Action.DEFAULT?intent:Intent.createChooser(intent,
                action==Action.SHARE?"Share file":"Open with"));
        }catch(ActivityNotFoundException|SecurityException e){
            ui.confirm("No compatible viewer","Save "+file.getName()+" to your phone instead?",
                "Download",()->save(file));
        }
    }
    static Intent external(File file,boolean share){
        Uri uri=SharedFile.uri(file);
        String mime=SharedFile.mime(file.getName());
        Intent intent=share?new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM,uri)
            :new Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime);
        intent.setClipData(ClipData.newRawUri(file.getName(),uri));
        return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }
    private void preview(File file,String text,JSONArray chain){
        Dialog dialog=new Dialog(ui,android.R.style.Theme_Material_NoActionBar);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout page=ui.box(false),head=ui.box(true),body=ui.box(false);
        page.setFitsSystemWindows(true);page.setBackgroundColor(BG);
        ui.pad(head,10,6);ui.pad(body,16,14);
        head.addView(ui.button("‹ Back",GREEN,BG,dialog::dismiss));
        head.addView(ui.clip(ui.label(file.getName(),16,TEXT,true)),ui.flex());
        head.addView(ui.button("Download",GREEN,CARD,()->save(file)));
        page.addView(head);page.addView(ui.scroll(body),ui.fill());
        body.setTag(chain);
        RichText.message(ui,body,text,ui.reader);
        dialog.setContentView(page);dialog.show();dialog.getWindow().setLayout(-1,-1);
        documents.add(dialog);dialog.setOnDismissListener(d->documents.remove(dialog));
        int count=0;
        for(int i=0;i<body.getChildCount();i++){
            View child=body.getChildAt(i);
            if(child instanceof ChatImage)((ChatImage)child).preview(++count<=8);
        }
    }

    private void save(File file){
        if(Build.VERSION.SDK_INT>=29){
            worker.execute(()->publish(file,null));
            return;
        }
        saveAs=file;
        Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(SharedFile.mime(file.getName())).putExtra(Intent.EXTRA_TITLE,file.getName());
        try{ui.startActivityForResult(picker,SAVE_AS);}
        catch(ActivityNotFoundException e){saveAs=null;ui.toast("No file picker available.");}
    }
    void picked(Uri destination){
        File file=saveAs;saveAs=null;
        if(file!=null && destination!=null && "content".equals(destination.getScheme()))
            worker.execute(()->publish(file,destination));
    }
    void publish(File file,Uri selected){
        ContentResolver resolver=ui.getContentResolver();
        Uri uri=selected;
        try{
            ContentValues values=new ContentValues();
            if(uri==null && Build.VERSION.SDK_INT>=29){
                values.put(MediaStore.Downloads.DISPLAY_NAME,file.getName());
                values.put(MediaStore.Downloads.MIME_TYPE,SharedFile.mime(file.getName()));
                values.put(MediaStore.Downloads.IS_PENDING,1);
                uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
            }
            if(uri==null)throw new IOException();
            try(OutputStream out=resolver.openOutputStream(uri)){
                if(out==null)throw new IOException();
                java.nio.file.Files.copy(file.toPath(),out);
            }
            if(selected==null && Build.VERSION.SDK_INT>=29){
                values.clear();values.put(MediaStore.Downloads.IS_PENDING,0);
                if(resolver.update(uri,values,null,null)!=1)throw new IOException();
            }
            ui.handler.post(()->ui.toast((selected==null?"Saved to Downloads · ":"Saved · ")+file.getName()));
        }catch(IOException|RuntimeException e){
            if(selected==null && uri!=null){
                try{resolver.delete(uri,null,null);}catch(RuntimeException ignored){}
            }
            ui.handler.post(()->ui.toast("Couldn’t save file. Check free space and try again."));
        }finally{
            // A Markdown preview may still have a Download button on screen.
            if(!SharedFile.mime(file.getName()).equals("text/markdown"))SharedFile.discard(file);
        }
    }
}
