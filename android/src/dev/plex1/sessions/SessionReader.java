package dev.plex1.sessions;

import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;
import static dev.plex1.sessions.Ui.*;

/** One reader for one live Herdr pane. The composer stays mounted across mode changes. */
final class SessionReader {
    final MainActivity ui;
    final Typesetter typesetter;
    final LinearLayout content, modes;
    final ScrollView scroll;
    final View keys;
    final TextView latest;
    private final String[] choices={"chat","live","history"};
    private final TextView[] controls=new TextView[3];
    private String shown="", raw="", agent="", session="";
    private JSONArray messages=new JSONArray();
    private TextView grid;
    private boolean following=true, touching;
    private int restoreY=-1;
    String requested="auto", version="";

    SessionReader(MainActivity ui, View keys) {
        this.ui=ui;this.keys=keys;
        typesetter=new Typesetter(this);
        modes=ui.box(true);ui.pad(modes,8,3);
        String[] labels={"Chat","Live","History"};
        for(int i=0;i<labels.length;i++){
            String choice=choices[i];
            TextView b=control(labels[i],()->select(choice));
            modes.addView(b,ui.flex());controls[i]=b;
        }
        ui.gap(modes,6);
        modes.addView(control("A−",()->resize(-1)));
        modes.addView(control("A+",()->resize(1)));
        latest=control("↓",this::jump);
        latest.setTextSize(20);
        latest.setContentDescription("Jump to latest");
        modes.addView(latest);
        ui.page.addView(modes);
        content=ui.box(false);
        scroll=ui.scroll(content);
        scroll.setBackgroundColor(BG);
        scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->{
            if(y<oldY && scroll.canScrollVertically(1))following=false;
            if(!touching && !scroll.canScrollVertically(1))following=true;
            latest.setTextColor(following?DIM:GREEN);
        });
        scroll.setOnTouchListener((v,event)->{
            int action=event.getActionMasked();
            touching=action!=MotionEvent.ACTION_UP && action!=MotionEvent.ACTION_CANCEL;
            if(!touching)following=!v.canScrollVertically(1);
            return false;
        });
        ui.page.addView(scroll,ui.fill());
        keys.setVisibility(View.GONE);
        ui.page.addView(keys);
    }
    private TextView control(String title,Runnable fn){
        TextView v=ui.button(title,DIM,BG,fn);
        ui.pad(v,6,4);v.setMinWidth(ui.dp(40));v.setMinHeight(ui.dp(40));
        return v;
    }
    void select(String mode){
        if(ui.typing!=null && ui.typing.enabled && !mode.equals("live"))ui.typing.cancel();
        requested=mode;
        restoreY=-1;
        ui.saveLocation();
        if(!ui.polling && !ui.busy)ui.read();
    }
    void restore(String mode,int y){
        requested=Arrays.asList(choices).contains(mode)?mode:"auto";
        restoreY=y;
    }
    int position(){
        return restoreY>=0?restoreY:following?-1:scroll.getScrollY();
    }
    void follow() {
        if(following && !touching)scroll.post(()->{
            if(following && !touching)scroll.scrollTo(0,Math.max(0,content.getHeight()-scroll.getHeight()));
        });
    }
    void jump(){restoreY=-1;following=true;follow();}
    private int font(boolean chat){return ui.prefs.getInt(chat?"readerSize":"terminalSize",chat?16:13);}
    private void resize(int delta){
        if(shown.isEmpty())return;
        boolean chat=shown.equals("chat");
        int size=Math.max(chat?12:7,Math.min(chat?24:20,font(chat)+delta));
        ui.prefs.edit().putInt(chat?"readerSize":"terminalSize",size).apply();
        if(chat){
            content.removeAllViews();
            drawMessages();
        }else grid.setTextSize(size);
        follow();
    }

    void display(JSONObject result,String mode){
        String next=result.has("version")?"chat":mode.equals("history")?"history":"live";
        boolean chat=next.equals("chat"),changed=!shown.equals(next);
        if(mode.equals("chat") && !chat){
            requested="auto";
            ui.toast("No transcript yet. Showing the live screen.");
        }
        if(changed){
            shown=next;following=true;version="";raw="";
            for(int i=0;i<choices.length;i++){
                boolean active=shown.equals(choices[i]);
                controls[i].setTextColor(active?GREEN:DIM);
                controls[i].setBackground(ui.bg(active?DARKGREEN:BG,10,0));
                controls[i].setSelected(active);
            }
            keys.setVisibility(chat?View.GONE:View.VISIBLE);
            content.removeAllViews();
            ui.pad(content,chat?14:0,chat?8:0);
            scroll.setBackgroundColor(chat?BG:DARK);
            if(!chat){
                HorizontalScrollView pan=new HorizontalScrollView(ui);
                grid=ui.label("",font(false),TEXT,false);
                grid.setTypeface(Typeface.MONOSPACE);grid.setGravity(Gravity.TOP);
                grid.setTextIsSelectable(true);grid.setHorizontallyScrolling(true);
                grid.setLineSpacing(ui.dp(2),1);ui.pad(grid,10,12);
                pan.addView(grid);content.addView(pan,ui.size(-1,-2));
            }
        }
        if(chat){
            if(!result.has("messages"))return;
            version=result.optString("version");
            messages=result.optJSONArray("messages");
            agent=result.optJSONObject("pane").optString("agent");
            String nextSession=result.optJSONObject("pane").optString("session");
            if(!session.equals(nextSession))content.removeAllViews();
            session=nextSession;
            drawMessages();
        }else{
            String text=result.optString("text");
            if(text.equals(raw) && !changed)return;
            raw=text;
            RichText.show(grid,TerminalText.render(raw));
        }
        if(restoreY>=0 && !(requested.equals("auto") && !chat)){
            int y=restoreY;
            following=false;
            ui.afterLayout(scroll,()->{
                if(restoreY==y){restoreY=-1;scroll.scrollTo(0,y);}
            });
        }else{
            restoreY=-1;
            follow();
        }
    }

    private void drawMessages(){
        ArrayList<ChatImage> pictures=new ArrayList<>();
        // Keep existing text selections and code scroll positions when the agent appends.
        Map<String,ArrayDeque<View>> old=new HashMap<>();
        while(content.getChildCount()>0){
            View child=content.getChildAt(0);
            old.computeIfAbsent((String)child.getTag(),k->new ArrayDeque<>()).add(child);
            content.removeViewAt(0);
        }
        for(int i=0;i<messages.length();i++){
            JSONObject message=messages.optJSONObject(i);
            String key=agent+message.toString();
            ArrayDeque<View> existing=old.get(key);
            if(existing!=null && !existing.isEmpty()){
                LinearLayout row=(LinearLayout)existing.remove();
                content.addView(row);
                collectImages((LinearLayout)row.getChildAt(0),pictures);
                continue;
            }
            boolean user="user".equals(message.optString("role"));
            LinearLayout row=ui.box(false);
            row.setTag(key);
            LinearLayout item=ui.box(false);
            if(user)item.setBackground(ui.bg(CARD,16,LINE));
            ui.pad(item,user?15:5,user?13:6);
            TextView name=ui.small(user?"YOU":agent.equals("codex")?"CODEX":"CLAUDE");
            name.setTextColor(user?BLUE:GREEN);
            item.addView(name);ui.gap(item,8);
            RichText.message(ui,item,message.optString("text"),this);
            collectImages(item,pictures);
            if(font(true)!=16)scale(item,font(true)/16f);
            row.addView(item,ui.size(-1,-2));ui.gap(row,16);
            content.addView(row,ui.size(-1,-2));
        }
        // Bound the decoded previews, prioritizing the newest results.
        for(int i=pictures.size()-1;i>=0;i--)pictures.get(i).preview(i>=pictures.size()-8);
    }
    private void collectImages(LinearLayout item,List<ChatImage> pictures){
        for(int i=0;i<item.getChildCount();i++){
            View child=item.getChildAt(i);
            if(child instanceof ChatImage)pictures.add((ChatImage)child);
        }
    }
    private void scale(View v,float factor){
        if(v instanceof TextView){
            TextView text=(TextView)v;
            text.setTextSize(TypedValue.COMPLEX_UNIT_PX,text.getTextSize()*factor);
        }else if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)scale(group.getChildAt(i),factor);
        }
    }
}
