package dev.plex1.sessions;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.function.Consumer;
import org.json.*;

abstract class Ui extends Activity {
    static final int BG=0xff0c1119, CARD=0xff161f2b, LINE=0xff2a3645, DARK=0xff0a1016,
        TEXT=0xffedf4fa, DIM=0xffa5b4c9, MUTED=0xff7d90ab, GREEN=0xff84ebc7, DARKGREEN=0xff193a36,
        AMBER=0xffffbf7d, RED=0xffff938e, BLUE=0xff97bfff, LILAC=0xffc4aaff;
    LinearLayout page;
    int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    LinearLayout.LayoutParams size(int w, int h) { return new LinearLayout.LayoutParams(w,h); }
    LinearLayout.LayoutParams flex() { return new LinearLayout.LayoutParams(0,-2,1); }
    LinearLayout.LayoutParams fill() { return new LinearLayout.LayoutParams(-1,0,1); }
    LinearLayout box(boolean horizontal) {
        LinearLayout v=new LinearLayout(this);
        v.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (horizontal) v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    void pad(View v, int x, int y) { v.setPadding(dp(x),dp(y),dp(x),dp(y)); }
    void gap(LinearLayout v,int h) { v.addView(new Space(this),size(dp(h),dp(h))); }
    GradientDrawable bg(int color,int radius,int border) {
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(color); shape.setCornerRadius(dp(radius));
        if(border!=0) shape.setStroke(dp(1),border);
        return shape;
    }
    TextView label(String value,int sp,int color,boolean bold) {
        TextView t = new TextView(this);
        t.setText(value); t.setTextSize(sp); t.setTextColor(color);
        t.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
        t.setGravity(Gravity.CENTER_VERTICAL); t.setIncludeFontPadding(false);
        return t;
    }
    TextView title(String s) { return label(s,23,TEXT,true); }
    TextView small(String s) {
        TextView t=label(s,11,DIM,true); t.setLetterSpacing(.11f); return t;
    }
    TextView clip(TextView t) { t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END);return t; }
    TextView path(String s) {
        TextView t=clip(label(s,12,DIM,false)); t.setEllipsize(TextUtils.TruncateAt.MIDDLE);return t;
    }
    void click(View v,Runnable action) {
        v.setOnClickListener(x->action.run()); v.setFocusable(true);
        android.util.TypedValue attr=new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground,attr,true);
        if (attr.resourceId!=0) v.setForeground(getDrawable(attr.resourceId));
    }
    TextView button(String text,int ink,int paper,Runnable fn) {
        TextView t=label(text,14,ink,true); t.setGravity(Gravity.CENTER);
        pad(t,12,10); t.setMinHeight(dp(44)); t.setBackground(bg(paper,12,0)); click(t,fn); return t;
    }
    TextView secondary(String text,Runnable fn) { return button(text,GREEN,CARD,fn); }
    EditText field(String hint,String value) {
        EditText e=new EditText(this);
        e.setSingleLine();e.setTextSize(16);e.setTextColor(TEXT);e.setHintTextColor(MUTED);
        e.setBackground(bg(DARK,12,LINE));pad(e,14,14);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setHint(hint); e.setText(value); e.setSaveEnabled(false);return e;
    }
    String value(EditText e) {return e.getText().toString().trim();}
    void observe(EditText field, Consumer<String> fn) {
        field.addTextChangedListener(new TextWatcher(){
            public void onTextChanged(CharSequence c,int start,int old,int len){fn.accept(c.toString());}
            public void afterTextChanged(Editable e){}
            public void beforeTextChanged(CharSequence c,int start,int old,int len){}
        });
    }
    void hideKeyboard() {
        View v=getCurrentFocus();
        if(v!=null) ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(v.getWindowToken(),0);
    }
    void afterLayout(View view,Runnable action) {
        ViewTreeObserver observer=view.getViewTreeObserver();
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            public boolean onPreDraw(){
                (observer.isAlive()?observer:view.getViewTreeObserver()).removeOnPreDrawListener(this);
                action.run();
                return true;
            }
        });
    }
    ScrollView scroll(LinearLayout content) {
        ScrollView sc=new ScrollView(this);sc.setFillViewport(true);
        sc.addView(content,new ScrollView.LayoutParams(-1,-2));return sc;
    }
    void toast(String s) {Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    AlertDialog.Builder dialog(String heading) {
        return new AlertDialog.Builder(this,android.R.style.Theme_Material_Dialog_Alert).setTitle(heading);
    }
    void confirm(String title,String message,String yes,Runnable accept) {
        dialog(title).setMessage(message).setNegativeButton("Cancel",null)
            .setPositiveButton(yes,(d,i)->accept.run()).show();
    }
    void ask(String title,String hint,String initial,Consumer<String> accept) {
        LinearLayout v=box(false);pad(v,22,12);
        EditText e=field(hint,initial);v.addView(e);
        dialog(title).setView(v).setNegativeButton("Cancel",null)
            .setPositiveButton("Apply",(d,i)->accept.accept(value(e))).show();
    }
    void options(String title,String[] items,Consumer<Integer> accept) {
        dialog(title).setItems(items,(d,i)->accept.accept(i)).setNegativeButton("Cancel",null).show();
    }
    void copy(String s) {
        ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Sessions",s));
        toast("Copied");
    }
    int tint(String s) {
        switch(s.toLowerCase(java.util.Locale.ROOT)) {
            case "blocked":return RED;
            case "working":return AMBER;
            case "done":case "idle":return GREEN;
            case "open":return BLUE;
            default:return DIM;
        }
    }
    TextView badge(String state) {
        String status=state.isEmpty()?"Open":Character.toUpperCase(state.charAt(0))+state.substring(1);
        int color=tint(status);
        TextView t=label("●  "+status,12,color,true);pad(t,9,5);
        t.setBackground(bg((color & 0xffffff)|0x18000000,20,0));return t;
    }
    JSONObject obj(Object... kv) {
        JSONObject o=new JSONObject();
        try { for(int i=0;i<kv.length;i+=2) o.put((String)kv[i],kv[i+1]); }
        catch(JSONException e){throw new IllegalArgumentException(e);}
        return o;
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        page=box(false); page.setBackgroundColor(BG);
        if(Build.VERSION.SDK_INT>=35) page.setOnApplyWindowInsetsListener((v,wi)->{
            Insets in=wi.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            v.setPadding(in.left,in.top,in.right,in.bottom); return wi;
        });
        setContentView(page);
    }
}
