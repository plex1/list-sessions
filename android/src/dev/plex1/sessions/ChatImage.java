package dev.plex1.sessions;

import android.app.Dialog;
import android.graphics.*;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;
import static dev.plex1.sessions.Ui.*;

/** One local Markdown image. Only the verified SSH host resolves the reference. */
final class ChatImage extends LinearLayout {
    final SessionReader reader;
    final MainActivity ui;
    final String source, title;
    final ImageView picture;
    final TextView status;
    private boolean automatic, loading, failed;
    private Bitmap preview;
    private boolean sampled;

    ChatImage(SessionReader reader,String alt,String source){
        super(reader.ui);
        this.reader=reader;ui=reader.ui;this.source=source;
        title=alt.trim().isEmpty()?source:alt.trim();
        setOrientation(VERTICAL);
        setBackground(ui.bg(DARK,12,LINE));ui.pad(this,8,8);
        picture=new ImageView(ui);
        picture.setAdjustViewBounds(true);
        picture.setMaxHeight(ui.dp(440));
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
        picture.setContentDescription(title);
        picture.setBackgroundColor(Color.WHITE);
        picture.setVisibility(GONE);
        addView(picture,ui.size(-1,-2));
        TextView caption=ui.label(title,14,TEXT,true);
        ui.pad(caption,4,6);addView(caption);
        status=ui.label("Tap to view",12,GREEN,false);
        ui.pad(status,4,2);addView(status);
        ui.click(this,()->{
            if(loading)return;
            if(preview!=null && !sampled)enlarge(preview);
            else fetch(true);
        });
    }

    void preview(boolean enabled){
        automatic=enabled;
        if(!enabled){
            preview=null;picture.setImageDrawable(null);picture.setVisibility(GONE);
            if(!loading)status.setText("Tap to view");
        }else if(!loading && !failed && preview==null)fetch(false);
    }

    private void fetch(boolean open){
        Connection connection=ui.connection;
        if(connection==null || reader!=ui.reader)return;
        JSONObject request=ui.terminalRequest("image","workspace",ui.workspace,"source",source,
            "parents",FileLink.parents(this));
        loading=true;status.setText("Loading image…");
        ui.images.execute(()->{
            try{
                String data=connection.independentRequest(request).getString("image");
                BitmapFactory.Options options=new BitmapFactory.Options();
                Bitmap result=decode(Base64.decode(data,Base64.DEFAULT),open,options);
                ui.handler.post(()->{
                    if(!current(connection))return;
                    loading=false;failed=false;
                    if(!open && automatic)showPreview(result,options.inSampleSize>1);
                    else status.setText(preview==null?"Tap to view":"Tap to enlarge");
                    if(open)enlarge(result);
                });
            }catch(Exception error){
                ui.handler.post(()->{
                    if(!current(connection))return;
                    loading=false;failed=true;
                    status.setText((error instanceof Connection.RemoteError?
                        error.getMessage():"Image unavailable.")+" Tap to retry.");
                });
            }
        });
    }

    private boolean current(Connection c){
        return reader==ui.reader && c==ui.connection && isAttachedToWindow();
    }

    void showPreview(Bitmap result,boolean downsampled){
        preview=result;sampled=downsampled;
        picture.setImageBitmap(result);picture.setVisibility(VISIBLE);
        status.setText("Tap to enlarge");
        reader.follow();
    }

    static Bitmap decode(byte[] bytes,boolean enlarged,BitmapFactory.Options opts){
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        int w=opts.outWidth,h=opts.outHeight;
        if(w<=0 || h<=0 || w>32768 || h>32768 || (long)w*h>100000000)
            throw new IllegalArgumentException("Invalid image dimensions");
        opts.inSampleSize=1;
        int limit=enlarged?4096:2048;
        long pixels=enlarged?4000000:1000000;
        while(Math.max(w,h)>limit || (long)w*h>pixels){
            opts.inSampleSize*=2;w=(w+1)/2;h=(h+1)/2;
        }
        opts.inJustDecodeBounds=false;
        Bitmap image=BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        if(image==null)throw new IllegalArgumentException("Invalid image");
        return image;
    }

    private void enlarge(Bitmap bitmap){
        enlarge(ui,title,bitmap,Color.WHITE);
    }

    static void enlarge(MainActivity ui,String title,Bitmap bitmap,int paper){
        if(!ui.active || ui.isFinishing() || ui.isDestroyed())return;
        Dialog dialog=new Dialog(ui,android.R.style.Theme_Material_NoActionBar);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout box=ui.box(false),bar=ui.box(true);
        box.setFitsSystemWindows(true);box.setBackgroundColor(BG);
        ui.pad(bar,12,6);
        bar.addView(ui.clip(ui.label(title,16,TEXT,true)),ui.flex());
        bar.addView(ui.button("Close",GREEN,CARD,dialog::dismiss));
        box.addView(bar);
        box.addView(new Zoom(ui,bitmap,paper),ui.fill());
        TextView hint=ui.label("Pinch or double-tap to zoom · Drag to pan",13,DIM,false);
        hint.setGravity(Gravity.CENTER);ui.pad(hint,6,12);box.addView(hint);
        dialog.setContentView(box);dialog.show();
        dialog.getWindow().setLayout(-1,-1);
    }

    private static final class Zoom extends View {
        final Bitmap image;
        final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        final RectF bounds=new RectF();
        final ScaleGestureDetector scale;
        final GestureDetector drag;
        float fit,ratio=1,x,y;

        Zoom(MainActivity ui,Bitmap image,int paper){
            super(ui);this.image=image;paint.setColor(paper);
            scale=new ScaleGestureDetector(ui,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                @Override public boolean onScale(ScaleGestureDetector d){
                    zoom(d.getScaleFactor(),d.getFocusX(),d.getFocusY());return true;
                }
            });
            scale.setQuickScaleEnabled(false);
            drag=new GestureDetector(ui,new GestureDetector.SimpleOnGestureListener(){
                @Override public boolean onDown(MotionEvent e){return true;}
                @Override public boolean onDoubleTap(MotionEvent e){
                    zoom(ratio>1?1/ratio:3,e.getX(),e.getY());return true;
                }
                @Override public boolean onScroll(MotionEvent a,MotionEvent b,float dx,float dy){
                    if(!scale.isInProgress()){x-=dx;y-=dy;position();}
                    return true;
                }
            });
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
            fit=Math.min((float)w/image.getWidth(),(float)h/image.getHeight());
            ratio=1;position();
        }
        private void zoom(float by,float focusX,float focusY){
            float next=Math.min(10,Math.max(1,ratio*by));
            x=focusX-(focusX-x)*next/ratio;y=focusY-(focusY-y)*next/ratio;
            ratio=next;position();
        }
        private void position(){
            float w=image.getWidth()*fit*ratio,h=image.getHeight()*fit*ratio;
            x=w<getWidth()?(getWidth()-w)/2:Math.min(0,Math.max(getWidth()-w,x));
            y=h<getHeight()?(getHeight()-h)/2:Math.min(0,Math.max(getHeight()-h,y));
            bounds.set(x,y,x+w,y+h);invalidate();
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            scale.onTouchEvent(e);drag.onTouchEvent(e);return true;
        }
        @Override protected void onDraw(Canvas c){
            c.drawRect(bounds,paint);
            c.drawBitmap(image,null,bounds,paint);
        }
    }
}
