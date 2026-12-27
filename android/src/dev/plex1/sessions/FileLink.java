package dev.plex1.sessions;

import android.net.Uri;
import android.text.*;
import android.text.style.ClickableSpan;
import android.view.*;
import android.widget.TextView;
import org.json.JSONArray;

/** Local Markdown links get their own actions, never a file:// intent. */
final class FileLink extends ClickableSpan {
    final String source,path;
    private FileLink(String source,String path){this.source=source;this.path=path;}

    static FileLink parse(String source){
        String name=source.trim().replaceFirst("\\s+(?:\"[^\"]*\"|'[^']*')$","");
        if(name.startsWith("<") && name.endsWith(">"))name=name.substring(1,name.length()-1);
        Uri uri=Uri.parse(name);
        String path=uri.getPath();
        if(name.startsWith("//") || uri.getScheme()!=null || path==null || path.isEmpty() ||
                path.endsWith("/") || path.contains("\\") || path.contains("\0"))return null;
        return new FileLink(source,path);
    }
    @Override public void onClick(View view){activate(view,false);}
    private void activate(View view,boolean menu){
        if(!(view.getContext() instanceof MainActivity))return;
        MainActivity ui=(MainActivity)view.getContext();
        ui.files.choose(this,menu,parents(view));
    }
    static JSONArray parents(View view){
        for(View v=view;v!=null;v=v.getParent() instanceof View?(View)v.getParent():null)
            if(v.getTag() instanceof JSONArray)return (JSONArray)v.getTag();
        return new JSONArray();
    }
    static FileLink hit(TextView view,MotionEvent e){
        Layout layout=view.getLayout();
        if(layout==null || !(view.getText() instanceof Spanned))return null;
        float x=e.getX()-view.getTotalPaddingLeft()+view.getScrollX();
        int y=(int)e.getY()-view.getTotalPaddingTop()+view.getScrollY();
        if(y<0 || y>=layout.getHeight())return null;
        int line=layout.getLineForVertical(y);
        if(x<layout.getLineLeft(line) || x>layout.getLineRight(line))return null;
        int offset=layout.getOffsetForHorizontal(line,x);
        FileLink[] spans=((Spanned)view.getText()).getSpans(offset,offset,FileLink.class);
        return spans.length==0?null:spans[0];
    }
    static void gestures(TextView view){
        // Leave selection and normal web links alone outside a file link.
        view.setOnTouchListener(new View.OnTouchListener(){
            FileLink pressed;
            final GestureDetector detector=new GestureDetector(view.getContext(),
                new GestureDetector.SimpleOnGestureListener(){
                    public boolean onDown(MotionEvent e){return true;}
                    public boolean onSingleTapUp(MotionEvent e){
                        if(pressed!=null && pressed==hit(view,e))pressed.onClick(view);
                        return true;
                    }
                    public void onLongPress(MotionEvent e){
                        if(pressed!=null && view.isAttachedToWindow()){
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            pressed.activate(view,true);
                        }
                    }
                });
            public boolean onTouch(View v,MotionEvent e){
                int action=e.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN)pressed=hit(view,e);
                if(pressed==null)return false;
                detector.onTouchEvent(e);
                if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL)pressed=null;
                return true;
            }
        });
    }
}
