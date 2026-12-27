package dev.plex1.sessions;

import android.view.View;
import android.widget.*;
import org.json.*;
import static dev.plex1.sessions.Ui.*;

/** The phone manages the queue. Delivery and session checks run on the SSH host. */
final class AgentControls {
    final MainActivity ui;
    final TextView stop, enqueue, pending;
    private int count;

    AgentControls(MainActivity ui,LinearLayout tools){
        this.ui=ui;
        tools.addView(ui.button("Paste",DIM,BG,()->ui.send(true)));
        enqueue=ui.button("Queue",BLUE,BG,this::enqueue);
        pending=ui.button("",AMBER,CARD,this::manage);
        stop=ui.button("Stop",RED,CARD,this::interrupt);
        stop.setContentDescription("Interrupt current agent turn");
        tools.addView(enqueue);
        tools.addView(pending);
        tools.addView(new Space(ui),ui.flex());
        tools.addView(stop);
        for(TextView b:new TextView[]{enqueue,pending,stop})ui.pad(b,9,6);
    }
    void refresh(JSONObject pane,JSONObject queue){
        String name=pane.optString("agent");
        boolean agent=name.equals("claude")||name.equals("codex");
        boolean working=agent && pane.optString("status").equals("working");
        boolean blocked=agent && pane.optString("status").equals("blocked");
        stop.setVisibility(working?View.VISIBLE:View.GONE);
        enqueue.setVisibility(agent && !pane.optString("session").isEmpty()?View.VISIBLE:View.GONE);
        count=queue==null?0:queue.optInt("count");
        boolean paused=queue!=null && !queue.optString("error").isEmpty();
        pending.setVisibility(count>0?View.VISIBLE:View.GONE);
        pending.setText(paused?"! "+count:count+"");
        pending.setMinWidth(ui.dp(40));
        pending.setTextColor(paused?RED:AMBER);
        pending.setContentDescription("Manage "+count+(paused?" paused":" queued")+" messages");
        ui.sendButton.setText(working?"Send now":"Send");
        ui.sendButton.setAlpha(blocked?0.5f:1f);
    }
    void interrupt(){
        String id=ui.draftId;
        String note=count>0?" Queued messages will still run when idle.":"";
        ui.confirm("Stop current turn?","Send Escape to "+ui.terminalName+". The tab stays open."+note,"Stop",()->{
            if(!id.equals(ui.draftId))return;
            ui.call(ui.terminalRequest("stop"),r->{ui.toast("Interrupt requested");ui.afterInput();});
        });
    }
    void enqueue(){
        if(ui.value(ui.composer).isEmpty()){
            if(count>0)manage();
            else ui.toast("Type a message to send when the agent is idle.");
            return;
        }
        String text=ui.composer.getText().toString(), id=ui.draftId;
        ui.exchange(ui.terminalRequest("enqueue","text",text),r->{
            refresh(ui.pane,r);ui.toast("Queued on host for the next idle turn");
        },false,()->ui.acknowledgeDraft(id,text));
    }
    void manage(){
        String id=ui.draftId;
        ui.call(ui.terminalRequest("queue-list"),r->{
            if(!id.equals(ui.draftId))return;
            refresh(ui.pane,r);
            JSONArray items=r.optJSONArray("items");
            if(items==null || items.length()==0){ui.toast("Queue is empty");return;}
            String error=r.optString("error");
            String[] choices=new String[items.length()+(error.isEmpty()?0:1)];
            for(int i=0;i<items.length();i++){
                String text=items.optJSONObject(i).optString("text").replace('\n',' ');
                choices[i]=(i+1)+".  "+(text.length()>110?text.substring(0,110)+"…":text);
            }
            if(!error.isEmpty())choices[items.length()]="Review and resume queue…";
            ui.options(error.isEmpty()?"Queued in order · tap to remove":"Queue paused",choices,i->{
                if(i==items.length()){
                    ui.confirm("Retry the first message?",error+" The first message may be sent twice.",
                        "Resume",()->change(id,ui.terminalRequest("queue-resume")));
                }else{
                    JSONObject item=items.optJSONObject(i);
                    ui.confirm("Remove queued message?",item.optString("text"),"Remove",
                        ()->change(id,ui.terminalRequest("unqueue","item",item.optString("id"))));
                }
            });
        });
    }
    private void change(String id,JSONObject req){
        if(id.equals(ui.draftId))ui.call(req,r->refresh(ui.pane,r));
    }
}
