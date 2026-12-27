package dev.plex1.sessions;

import android.annotation.SuppressLint;
import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import android.text.*;
import android.text.style.ReplacementSpan;
import android.util.Base64;
import android.view.View;
import android.webkit.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.JSONObject;
import static dev.plex1.sessions.Ui.*;

/** One offline drawing engine per open reader. The transcript itself stays in native views. */
final class Typesetter {
    static final String PAGE="file:///android_asset/typeset.html";
    static final class Mark {
        final String tex;
        Mark(String tex){this.tex=tex;}
    }
    private static final class Drawing {
        final Bitmap bitmap;
        final float em, baseline;
        Drawing(JSONObject json) throws Exception {
            byte[] data=Base64.decode(json.getString("data"),Base64.DEFAULT);
            bitmap=ChatImage.decode(data,true,new BitmapFactory.Options());
            em=(float)json.getDouble("em");
            baseline=(float)json.getDouble("baseline");
        }
    }
    private static final class Formula extends ReplacementSpan {
        final Drawing drawing;
        final int limit;
        final Paint ink=new Paint(Paint.FILTER_BITMAP_FLAG);
        final RectF rect=new RectF();
        Formula(Drawing d,int limit){drawing=d;this.limit=limit;}
        float factor(Paint p){
            return Math.min(p.getTextSize()/drawing.em,(float)limit/drawing.bitmap.getWidth());
        }
        public int getSize(Paint p,CharSequence t,int start,int end,Paint.FontMetricsInt f){
            float scale=factor(p);
            if(f!=null){
                p.getFontMetricsInt(f);
                f.ascent=Math.min(f.ascent,-(int)Math.ceil(drawing.baseline*scale));
                f.descent=Math.max(f.descent,(int)Math.ceil((drawing.bitmap.getHeight()-drawing.baseline)*scale));
                f.top=Math.min(f.top,f.ascent);f.bottom=Math.max(f.bottom,f.descent);
            }
            return (int)Math.ceil(drawing.bitmap.getWidth()*scale);
        }
        public void draw(Canvas c,CharSequence t,int start,int end,float x,int top,int y,int bottom,Paint p){
            float scale=factor(p),dy=y-drawing.baseline*scale;
            rect.set(x,dy,x+drawing.bitmap.getWidth()*scale,dy+drawing.bitmap.getHeight()*scale);
            c.drawBitmap(drawing.bitmap,null,rect,ink);
        }
    }

    private final SessionReader reader;
    private final MainActivity ui;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ArrayDeque<Job> queue=new ArrayDeque<>();
    private final WeakHashMap<View,Integer> allocated=new WeakHashMap<>();
    private WebView web;
    private boolean ready,closed;
    private Job running;

    Typesetter(SessionReader reader){this.reader=reader;ui=reader.ui;}

    void inline(TextView view,Mark mark){
        request(view,"inline",mark.tex,d->{
            if(!(view.getText() instanceof Spannable))return;
            Spannable t=(Spannable)view.getText();
            int start=t.getSpanStart(mark),end=t.getSpanEnd(mark);
            if(start<0)return;
            int width=view.getWidth()-view.getCompoundPaddingLeft()-view.getCompoundPaddingRight();
            if(width<=0)width=ui.getResources().getDisplayMetrics().widthPixels-ui.dp(48);
            t.setSpan(new Formula(d,width),start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            t.removeSpan(mark);
            view.requestLayout();
        });
    }

    void block(LinearLayout panel,View source,String kind,String text){
        boolean diagram=kind.equals("mermaid");
        request(panel,diagram?"mermaid":"math",text,d->{
            ImageView picture=new ImageView(ui);
            picture.setContentDescription(text);
            picture.setImageBitmap(d.bitmap);
            picture.setAdjustViewBounds(true);
            picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int paper=diagram?Color.WHITE:DARK;
            picture.setBackgroundColor(paper);
            int height=diagram?ui.dp(400):Math.min(ui.dp(260),
                Math.max(ui.dp(44),(int)(d.bitmap.getHeight()*ui.dp(22)/d.em)+ui.dp(20)));
            picture.setMaxHeight(height);
            if(!diagram)ui.pad(picture,10,10);
            source.setVisibility(View.GONE);
            panel.addView(picture,ui.size(-1,-2));
            ui.click(picture,()->ChatImage.enlarge(ui,diagram?"Diagram":"Formula",d.bitmap,paper));
            LinearLayout bar=(LinearLayout)panel.getChildAt(0);
            TextView toggle=ui.button("Source",BLUE,DARK,()->{});
            ui.click(toggle,()->{
                boolean show=source.getVisibility()==View.GONE;
                source.setVisibility(show?View.VISIBLE:View.GONE);
                picture.setVisibility(show?View.GONE:View.VISIBLE);
                toggle.setText(show?"View":"Source");
            });
            bar.addView(toggle,1);
        });
    }

    private static final class Job {
        final View target;
        final String kind,text;
        final Consumer<Drawing> done;
        Job(View target,String kind,String text,Consumer<Drawing> done){
            this.target=target;this.kind=kind;this.text=text;this.done=done;
        }
    }

    private void request(View target,String kind,String text,Consumer<Drawing> done){
        if(text.isEmpty() || text.length()>12000)return;
        target.post(()->{
            if(closed || !target.isAttachedToWindow() || queue.size()>=128)return;
            queue.add(new Job(target,kind,text,done));
            next();
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void start(){
        web=new WebView(ui);
        WebSettings settings=web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            @Override public void onPageFinished(WebView v,String url){
                if(v==web && PAGE.equals(url)){ready=true;next();}
            }
            @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail detail){
                if(v==web)close();
                return true;
            }
        });
        web.loadUrl(PAGE);
    }

    private void next(){
        if(closed || running!=null || queue.isEmpty())return;
        if(web==null){
            try{start();}catch(RuntimeException unavailable){close();}
            return;
        }
        if(!ready)return;
        while(!queue.isEmpty()){
            Job job=queue.removeFirst();
            if(!job.target.isAttachedToWindow())continue;
            running=job;
            // The only input to the bundled scripts is a quoted string, never HTML.
            String argument=Base64.encodeToString(job.text.getBytes(java.nio.charset.StandardCharsets.UTF_8),Base64.NO_WRAP);
            String script="typeset('"+job.kind+"',new TextDecoder().decode(Uint8Array.from(atob('"
                +argument+"'),c=>c.charCodeAt(0))))";
            handler.postDelayed(this::close,15000);
            web.evaluateJavascript(script,ignored->poll(job));
            return;
        }
    }

    private void poll(Job job){
        if(running!=job)return;
        web.evaluateJavascript("window.answer",value->{
            if(running!=job)return;
            if("null".equals(value)){
                handler.postDelayed(()->poll(job),40);
                return;
            }
            handler.removeCallbacksAndMessages(null);
            if(job.target.isAttachedToWindow() && !"false".equals(value)){
                try{
                    Drawing drawing=new Drawing(new JSONObject(value));
                    int total=drawing.bitmap.getByteCount();
                    for(int bytes:allocated.values())total+=bytes;
                    if(total<=24*1024*1024){
                        allocated.merge(job.target,drawing.bitmap.getByteCount(),Integer::sum);
                        job.done.accept(drawing);
                        reader.follow();
                    }
                }catch(Exception invalid){ /* Leave the original source visible. */ }
            }
            running=null;next();
        });
    }

    void close(){
        closed=true;queue.clear();running=null;
        handler.removeCallbacksAndMessages(null);
        if(web!=null){web.destroy();web=null;}
    }
}
