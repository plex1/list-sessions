package dev.plex1.sessions;

import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.json.*;
import static dev.plex1.sessions.Ui.*;

/** A read-only dashboard. Only aggregate data crosses the SSH channel. */
final class StatsPage {
    static final int[] PERIODS={1,7,30,0};
    static final String[] RANGES={"Today","7 days","30 days","All time"};
    static final String[] KEYS={"messages","commits","active","work"};
    static final String[] LABELS={"Messages","Commits","Prompt time ~","Agent time ~"};
    static final int[] INKS={GREEN,BLUE,LILAC,AMBER};
    static final DateTimeFormatter DAY=DateTimeFormatter.ofPattern("MMM d",Locale.US);
    final MainActivity ui;
    final LinearLayout body, periods;
    final String pref;
    int period,metric;
    String project;
    JSONObject report;
    final TextView[] buttons=new TextView[4];

    StatsPage(MainActivity ui){
        this.ui=ui;
        pref="stats/"+ui.address+"/";
        period=ui.prefs.getInt(pref+"range",1);
        metric=ui.prefs.getInt(pref+"metric",0);
        project=ui.prefs.getString(pref+"project","");
        LinearLayout heading=ui.box(true);ui.pad(heading,16,8);
        heading.addView(ui.label("Activity",25,TEXT,true),ui.flex());
        heading.addView(ui.secondary("Refresh",()->load(true)));ui.page.addView(heading);
        periods=ui.box(true);ui.pad(periods,12,4);
        for(int i=0;i<4;i++){
            int index=i;
            TextView v=ui.button(RANGES[i],DIM,BG,()->{
                if(ui.busy || period==index)return;
                period=index;load(false);
            });
            ui.pad(v,2,6);v.setMinHeight(ui.dp(38));buttons[i]=v;
            periods.addView(v,ui.flex());
        }
        ui.page.addView(periods);
        body=ui.box(false);ui.pad(body,14,4);
        ui.viewport=ui.scroll(body);ui.page.addView(ui.viewport,ui.fill());
        ui.nav();
        load(true);
    }
    void load(boolean refresh){
        if(ui.busy)return;
        for(int i=0;i<4;i++){
            boolean active=i==period;
            buttons[i].setBackground(ui.bg(active?DARKGREEN:BG,10,0));
            buttons[i].setTextColor(active?GREEN:DIM);
            buttons[i].setSelected(active);
        }
        body.removeAllViews();
        ui.gap(body,24);
        ProgressBar spinner=new ProgressBar(ui);
        LinearLayout.LayoutParams size=ui.size(ui.dp(28),ui.dp(28));size.gravity=Gravity.CENTER_HORIZONTAL;
        body.addView(spinner,size);ui.gap(body,12);
        TextView loading=ui.label(refresh?"Reading session activity…":"Updating report…",15,DIM,false);
        loading.setGravity(Gravity.CENTER);body.addView(loading);
        ui.call(ui.obj("op","stats","period",PERIODS[period],"project",project,"refresh",refresh),data->{
            report=data;
            project=data.optString("project");
            ui.prefs.edit().putInt(pref+"range",period).putString(pref+"project",project).apply();
            draw();ui.restoreListPosition();
        });
    }
    void chooseProject(){
        if(report==null || ui.busy)return;
        JSONArray projects=report.optJSONArray("projects");
        String[] paths=new String[projects.length()+1];paths[0]="All projects";
        for(int i=1;i<paths.length;i++)paths[i]=projects.optJSONObject(i-1).optString("path");
        ui.options("Filter by project",paths,i->{project=i==0?"":paths[i];load(false);});
    }
    void unavailable(String message){
        body.removeAllViews();
        ui.gap(body,22);
        body.addView(ui.label(message,15,DIM,false));
        ui.gap(body,10);
        body.addView(ui.label("Check that list-sessions and list-sessions-mobile are updated on the computer, then tap Refresh.",14,TEXT,false));
    }
    static String number(long n){return String.format(Locale.US,"%,d",n);}
    static String duration(long s){
        if(s>0 && s<30)return "<1m";
        long min=(s+30)/60;
        return min<60?min+"m":min/60+"h "+min%60+"m";
    }
    static String value(int i,long n){return i>=2?duration(n):number(n);}
    static String shortDate(String date){return DAY.format(LocalDate.parse(date));}
    LinearLayout card(){
        LinearLayout v=ui.box(false);ui.pad(v,14,14);v.setBackground(ui.bg(CARD,16,LINE));
        body.addView(v,ui.size(-1,-2));ui.gap(body,12);
        return v;
    }
    void line(LinearLayout parent,String name,String value,int ink){
        LinearLayout row=ui.box(true);
        row.addView(ui.clip(ui.label(name,14,DIM,false)),ui.flex());
        row.addView(ui.label(value,14,ink,true));parent.addView(row);
    }
    void divider(LinearLayout box){
        ui.gap(box,12);View rule=new View(ui);rule.setBackgroundColor(LINE);
        box.addView(rule,ui.size(-1,ui.dp(1)));ui.gap(box,12);
    }
    void draw(){
        body.removeAllViews();
        JSONObject totals=report.optJSONObject("totals"),prev=report.optJSONObject("previous");
        String range=shortDate(report.optString("start"))+" – "+shortDate(report.optString("end"));
        if(period==3)range=report.optString("start")+" → now";
        LinearLayout filter=ui.box(true);
        TextView projectButton=ui.clip(ui.label("",14,GREEN,true));
        ui.pad(projectButton,2,12);ui.click(projectButton,this::chooseProject);
        projectButton.setText(project.isEmpty()?"All projects  ▾":new java.io.File(project).getName()+"  ▾");
        filter.addView(projectButton,ui.flex());
        filter.addView(ui.label(PERIODS[period]==1?shortDate(report.optString("end")):range,13,DIM,false));
        body.addView(filter);
        for(int r=0;r<2;r++){
            LinearLayout row=ui.box(true);
            for(int col=0;col<2;col++){
                int i=r*2+col;
                long count=totals.optLong(KEYS[i]),before=prev.optLong(KEYS[i]);
                boolean selected=i==metric;
                LinearLayout tile=ui.box(false);ui.pad(tile,12,11);
                tile.setBackground(ui.bg(selected?0xff1b2a35:CARD,14,selected?INKS[i]:LINE));
                tile.addView(ui.label(LABELS[i],13,selected?INKS[i]:DIM,true));ui.gap(tile,5);
                tile.addView(ui.label(value(i,count),23,TEXT,true));ui.gap(tile,4);
                String detail=before>0?String.format(Locale.US,"%+.0f%%  vs prior",100.0*(count-before)/before):
                    PERIODS[period]==0?"All time":count==0?"No activity":"No prior data";
                tile.addView(ui.label(detail,12,selected?INKS[i]:DIM,false));
                tile.setSelected(selected);
                ui.click(tile,()->{
                    metric=i;ui.prefs.edit().putInt(pref+"metric",i).apply();draw();
                });
                if(col>0)ui.gap(row,9);
                row.addView(tile,ui.flex());
            }
            body.addView(row);ui.gap(body,9);
        }
        TextView overview=ui.label(number(totals.optLong("sessions"))+" sessions    ·    "+
            number(totals.optLong("days"))+" active days",13,DIM,false);
        overview.setGravity(Gravity.CENTER);ui.pad(overview,0,5);body.addView(overview);ui.gap(body,10);
        LinearLayout activity=card();
        line(activity,LABELS[metric],new String[]{"Last 7 days","Daily","Daily","By period"}[period],INKS[metric]);
        JSONArray days=report.optJSONArray("days");
        TextView focus=ui.label("",14,TEXT,true);focus.setGravity(Gravity.CENTER);
        Chart bars=new Chart(days,false,focus);
        activity.addView(bars,ui.size(-1,ui.dp(146)));
        activity.addView(focus);divider(activity);
        line(activity,"Activity calendar","13 weeks",DIM);
        Chart calendar=new Chart(days,true,focus);
        activity.addView(calendar,ui.size(-1,ui.dp(159)));
        bars.other=calendar;calendar.other=bars;bars.select(bars.values.size()-1);
        TextView hint=ui.label("Tap a bar or day for details",12,DIM,false);
        hint.setGravity(Gravity.CENTER);activity.addView(hint);

        LinearLayout team=card();
        team.addView(ui.small("AGENT COMPARISON"));ui.gap(team,12);
        JSONObject agents=report.optJSONObject("agents");
        JSONObject claude=agents.optJSONObject("claude"),codex=agents.optJSONObject("codex");
        compare(team,"","Claude","Codex",true);
        for(int i=0;i<5;i++){
            String key=new String[]{"messages","commits","sessions","work","tokens"}[i];
            String label=new String[]{"Messages","Commits","Sessions","Time ~","Output tokens"}[i];
            long a=claude.optLong(key),b=codex.optLong(key);
            compare(team,label,i==3?duration(a):number(a),i==3?duration(b):number(b),false);
        }
        divider(team);
        line(team,"Parallelism",String.format(Locale.US,"%.2f×",totals.optDouble("multiple",0)),GREEN);ui.gap(team,9);
        line(team,"Peak concurrency",totals.optInt("peak")+" agents",TEXT);ui.gap(team,9);
        line(team,"At least one running",duration(totals.optLong("wall")),TEXT);ui.gap(team,9);
        line(team,"Two or more running",duration(totals.optLong("parallel")),TEXT);
        divider(team);
        team.addView(ui.small("AGENT TIME BY HOUR"));ui.gap(team,6);
        team.addView(new Hours(report.optJSONObject("hours")),ui.size(-1,ui.dp(82)));
        team.addView(ui.label("Local time on the computer",12,DIM,false));

        LinearLayout code=card();
        line(code,"Lines changed","+"+number(totals.optLong("added"))+"   −"+number(totals.optLong("deleted")),GREEN);
        ui.gap(code,10);
        code.addView(ui.label((totals.optInt("hook")+totals.optInt("confirmed"))+" tracked commits   ·   "+
            totals.optInt("branch")+" from branches   ·   "+totals.optInt("inferred")+" inferred",13,DIM,false));
        JSONArray branches=report.optJSONArray("branches");
        if(totals.optInt("created")>0 || totals.optInt("merged")>0){
            divider(code);
            line(code,"Dated worktrees",totals.optInt("created")+" created  ·  "+totals.optInt("merged")+" merged",TEXT);
            if(totals.has("merge_time")){
                ui.gap(code,8);
                line(code,"Avg. to first merge",duration(totals.optLong("merge_time")),TEXT);
            }
        }
        if(branches.length()>0){
            divider(code);
            int integrated=0;
            List<String> pending=new ArrayList<>();
            for(int i=0;i<branches.length();i++){
                JSONObject b=branches.optJSONObject(i);String state=b.optString("state");
                if(state.equals("merged")||state.equals("original"))integrated++;
                if(state.equals("new"))pending.add(b.optString("name"));
            }
            line(code,"Integrated now",integrated+" / "+branches.length()+" worktrees",GREEN);
            for(String name:pending){ui.gap(code,9);line(code,name,"Unmerged commits",AMBER);}
        }
        if(project.isEmpty()){
            JSONArray projects=report.optJSONArray("projects");
            LinearLayout ranking=card();ranking.addView(ui.small("ACTIVE PROJECTS"));
            for(int i=0;i<projects.length();i++){
                JSONObject p=projects.optJSONObject(i);
                if(p.optInt("sessions")==0)continue;
                String path=p.optString("path");
                ui.gap(ranking,12);
                LinearLayout row=ui.box(false);
                line(row,new java.io.File(path).getName(),number(p.optLong("messages"))+" messages  ›",GREEN);
                ui.gap(row,4);
                row.addView(ui.path(path));
                ui.gap(row,4);
                row.addView(ui.label(p.optInt("commits")+" commits   ·   "+duration(p.optLong("work"))+" agent time",13,TEXT,false));
                ui.click(row,()->{project=path;load(false);});ranking.addView(row);
            }
            if(totals.optInt("sessions")==0)ranking.addView(ui.label("No recorded activity in this period.",14,DIM,false));
        }
        body.addView(ui.secondary("How these numbers are calculated",()->ui.dialog("About activity")
            .setMessage("Messages count prompts in Claude and Codex sessions. Prompt time estimates five minutes after each prompt, counting overlapping windows once.\n\nAgent time sums recorded turns and short gaps between events. Parallelism divides that sum by elapsed time with an agent active. These are estimates, including possible waits.\n\nGit counts distinct commits from tracking, linked branches and verified reports. Older untracked commits may be missing. Integration shows current status.\n\nComparisons use the preceding calendar period, including today so far. Output tokens depend on available logs.")
            .setPositiveButton("OK",null).show()));
        ui.gap(body,20);
    }
    void compare(LinearLayout box,String name,String left,String right,boolean header){
        LinearLayout row=ui.box(true);
        row.addView(ui.label(name,13,DIM,false),new LinearLayout.LayoutParams(0,-2,1.3f));
        for(int i=0;i<2;i++){
            TextView v=ui.label(i==0?left:right,13,header?(i==0?AMBER:BLUE):TEXT,true);
            v.setGravity(Gravity.END);row.addView(v,ui.flex());
        }
        box.addView(row);ui.gap(box,9);
    }

    abstract class Plot extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Plot(){super(ui);paint.setTextSize(ui.dp(11));}
        void caption(Canvas c,String text,float x,float y,Paint.Align align){
            paint.setColor(DIM);paint.setTextAlign(align);c.drawText(text,x,y,paint);
        }
        void block(Canvas c,float x,float y,float w,float h,int color){
            paint.setColor(color);float radius=Math.min(ui.dp(3),Math.min(w,h)/3f);
            c.drawRoundRect(x,y,x+w,y+h,radius,radius,paint);
        }
    }
    final class Chart extends Plot {
        final boolean calendar;
        final TextView focus;
        final List<Long> values=new ArrayList<>();
        final List<String> labels=new ArrayList<>();
        final int count;
        long max=1;
        int selected=-1;
        Chart other;
        Chart(JSONArray days,boolean calendar,TextView focus){
            this.calendar=calendar;this.focus=focus;
            int end=days.length(),start=0;
            if(calendar){
                int weekday=LocalDate.parse(days.optJSONObject(end-1).optString("date")).getDayOfWeek().getValue();
                start=end-84-weekday;
            }else if(period==3){
                while(start<end-1 && days.optJSONObject(start).optString("date").compareTo(report.optString("start"))<0)start++;
            }else start=end-(period==2?30:7);
            int step=calendar?1:Math.max(1,(end-start+29)/30);
            for(int i=start;i<end;i+=step){
                int until=Math.min(end,i+step);
                long sum=0;
                for(int j=i;j<until;j++)sum+=days.optJSONObject(j).optLong(KEYS[metric]);
                String date=days.optJSONObject(i).optString("date");
                String label=shortDate(date);
                if(step>1)label+=" – "+shortDate(days.optJSONObject(until-1).optString("date"))+", "+
                    days.optJSONObject(until-1).optString("date").substring(0,4);
                labels.add(label);values.add(sum);max=Math.max(sum,max);
            }
            count=values.size();
            setContentDescription(LABELS[metric]+(calendar?" calendar":" chart"));
            setClickable(true);
        }
        void select(int index){
            if(index<0 || index>=count)return;
            selected=index;
            focus.setText(labels.get(index)+"    ·    "+value(metric,values.get(index)));
            if(other!=null){other.selected=-1;other.invalidate();}
            invalidate();
        }
        @Override public boolean onTouchEvent(MotionEvent event){
            if(event.getActionMasked()==MotionEvent.ACTION_UP){
                float x=event.getX(),y=event.getY();
                if(calendar){
                    int col=(int)((x-ui.dp(24))*13/(getWidth()-ui.dp(24)));
                    int row=(int)((y-ui.dp(22))*7/(getHeight()-ui.dp(28)));
                    if(x>=ui.dp(24) && y>=ui.dp(22) && col<13 && row<7)select(col*7+row);
                }else select((int)(x*count/getWidth()));
                performClick();
            }
            return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
        @Override protected void onDraw(Canvas canvas){
            float w=getWidth(),h=getHeight();
            int ink=INKS[metric];
            if(calendar){
                float left=ui.dp(24),dx=(w-left)/13,dy=(h-ui.dp(28))/7;
                for(int i=0;i<7;i+=2)caption(canvas,"MTWTFSS".substring(i,i+1),0,ui.dp(26)+(i+.5f)*dy,Paint.Align.LEFT);
                String month="";
                for(int i=0;i<count;i++){
                    float x=left+(i/7)*dx,y=ui.dp(22)+(i%7)*dy;
                    String tag=labels.get(i).substring(0,3);
                    if(i%7==0 && !tag.equals(month) && i<84){
                        if(i>0 || tag.equals(labels.get(7).substring(0,3)))caption(canvas,tag,x,ui.dp(15),Paint.Align.LEFT);
                        month=tag;
                    }
                    float fraction=(float)Math.sqrt(values.get(i)/(double)max);
                    int color=values.get(i)==0?LINE:Color.argb((int)(75+180*fraction),Color.red(ink),Color.green(ink),Color.blue(ink));
                    block(canvas,x,y,dx-ui.dp(3),dy-ui.dp(3),i==selected?TEXT:color);
                }
                return;
            }
            float step=w/count,base=h-ui.dp(28),height=base-ui.dp(20);
            for(int j=0;j<3;j++)block(canvas,0,base-height*j/2,w,ui.dp(1),LINE);
            for(int i=0;i<count;i++){
                float bar=Math.min(ui.dp(25),step*.68f),x=step*(i+.5f);
                float v=Math.max(ui.dp(3),height*values.get(i)/max);
                block(canvas,x-bar/2,base-v,bar,v,i==selected?TEXT:values.get(i)==0?MUTED:ink);
                if(count<=7 && w/count>=ui.dp(28)){
                    caption(canvas,labels.get(i).substring(labels.get(i).lastIndexOf(' ')+1),x,h-ui.dp(10),Paint.Align.CENTER);
                    if(metric<2 && values.get(i)<1000)caption(canvas,number(values.get(i)),x,base-v-ui.dp(5),Paint.Align.CENTER);
                }
            }
            if(count>7){
                String last=labels.get(count-1);
                caption(canvas,labels.get(0).split(" – ")[0],0,h-ui.dp(9),Paint.Align.LEFT);
                caption(canvas,last.substring(last.contains(" – ")?last.lastIndexOf(" – ")+3:0),w,h-ui.dp(9),Paint.Align.RIGHT);
            }
        }
    }
    final class Hours extends Plot {
        final JSONArray claude,codex;
        Hours(JSONObject hours){
            claude=hours.optJSONArray("claude");codex=hours.optJSONArray("codex");
            setContentDescription("Hourly agent time. Claude in amber and Codex in blue.");
        }
        @Override protected void onDraw(Canvas c){
            float dx=getWidth()/24f,base=getHeight()-ui.dp(20);
            long max=1;
            for(int i=0;i<24;i++)max=Math.max(max,claude.optLong(i)+codex.optLong(i));
            for(int i=0;i<24;i++){
                float x=dx*(i+.1f),a=base*claude.optLong(i)/max,b=base*codex.optLong(i)/max;
                if(a+b==0)block(c,x,base-ui.dp(2),dx*.8f,ui.dp(2),LINE);
                if(a>0)block(c,x,base-a,dx*.8f,a,AMBER);
                if(b>0)block(c,x,base-a-b,dx*.8f,b,BLUE);
                if(i%6==0)caption(c,String.format(Locale.US,"%02d",i),x,getHeight()-ui.dp(4),Paint.Align.LEFT);
            }
        }
    }
}
