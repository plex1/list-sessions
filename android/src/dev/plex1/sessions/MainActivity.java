package dev.plex1.sessions;

import android.app.*;
import android.content.*;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public class MainActivity extends Ui {
    final Handler handler=new Handler(Looper.getMainLooper());
    final ExecutorService io=Executors.newSingleThreadExecutor();
    final ExecutorService images=Executors.newSingleThreadExecutor();
    final FileActions files=new FileActions(this);
    SharedPreferences prefs;
    Connection connection;
    String workspace="", address="", current="login", lastPage="tabs", query="", folder="";
    boolean active, busy, polling;
    boolean recovering;
    Runnable reconnect;
    int restoreScroll=-1;
    SessionReader reader;
    StatsPage stats;
    int screen;
    JSONArray spaces=new JSONArray(), tabs=new JSONArray(), rows=new JSONArray();
    JSONObject pane;
    ScrollView viewport;
    LinearLayout list;
    TextView state, caption, terminalTitle;
    EditText composer;
    TextView sendButton;
    Dictation voice;
    AgentControls controls;
    LiveTyping typing;
    DraftStore drafts;
    String draftId;
    boolean draftChanged, draftWarning;
    final Runnable tick=new Runnable() {
        public void run() {
            if(active && !busy && !polling && connection!=null) {
                if(current.equals("tabs")) updateTabs();
                if(current.equals("terminal")) read();
                if(current.equals("tree")) updateBadges();
            }
            if(active) handler.postDelayed(this,typing!=null && typing.enabled?350:current.equals("terminal")?1700:4200);
        }
    };

    public void onCreate(Bundle state) {
        super.onCreate(state);
        io.execute(()->SharedFile.clean(this));
        prefs=getSharedPreferences("settings",MODE_PRIVATE);
        drafts=new DraftStore(getSharedPreferences("drafts",MODE_PRIVATE),null);
        login("",true);
    }
    public void onResume(){
        super.onResume();active=true;
        files.resume();
        if(reconnect!=null)reconnect.run();
        handler.post(tick);
    }
    public void onPause(){
        if(typing!=null)typing.cancel();
        if(voice!=null)voice.discard();
        saveDraft();
        saveLocation();
        active=false;handler.removeCallbacks(tick);super.onPause();
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(code,permissions,grants);
        if(code==Dictation.PERMISSION && voice!=null)
            voice.permission(grants.length>0 && grants[0]==android.content.pm.PackageManager.PERMISSION_GRANTED);
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==FileActions.SAVE_AS)files.picked(result==RESULT_OK && data!=null?data.getData():null);
    }
    public void onDestroy(){
        files.close();
        if(reader!=null)reader.typesetter.close();
        disconnect();io.shutdownNow();images.shutdownNow();super.onDestroy();
    }
    public void onBackPressed(){
        if(typing!=null && typing.enabled)typing.done();
        else if(current.equals("terminal")) { if(lastPage.equals("tree")) tree();else home(); }
        else if(current.equals("tree") || current.equals("stats"))home();
        else if(current.equals("login") && connection!=null)cancelLogin();
        else super.onBackPressed();
    }
    void disconnect(){
        Connection c=connection;
        connection=null;
        if(c!=null)new Thread(c::close).start();
        busy=false;polling=false;
    }
    void clear(String name) {
        if(typing!=null)typing.cancel();
        typing=null;
        files.reset();
        if(reader!=null)reader.typesetter.close();
        if(voice!=null)voice.discard();
        voice=null;controls=null;sendButton=null;
        screen++;
        restoreScroll=-1;
        saveDraft();draftId=null;
        composer=null;reader=null;stats=null;sessionBadges.clear();
        hideKeyboard(); current=name; page.removeAllViews();
    }
    void cancelLogin(){
        prefs.edit().remove("autoAddress").apply();
        recovering=false;
        login("",false);
    }
    void signOut(){
        cancelLogin();
        drafts.clear();
    }
    void login(String error,boolean auto){
        reconnect=null;
        disconnect();clear("login");
        rows=new JSONArray();tabs=new JSONArray();pane=null;list=null;viewport=null;
        LinearLayout form=box(false);pad(form,24,24);page.addView(scroll(form),size(-1,-1));
        gap(form,22);
        LinearLayout brand=box(true);
        ImageView logo=new ImageView(this);logo.setImageResource(getApplicationInfo().icon);
        brand.addView(logo,size(dp(48),dp(48)));gap(brand,14);
        brand.addView(label("Sessions",29,TEXT,true));form.addView(brand);
        gap(form,24);form.addView(label("Connect to your workspace",21,TEXT,true));
        gap(form,8);form.addView(label("Use your computer’s SSH address. If you connect over Tailscale, turn it on first.",15,DIM,false));
        gap(form,24);form.addView(small("SSH ADDRESS"));gap(form,8);
        EditText host=field("user@host:22",prefs.getString("address",""));form.addView(host);
        gap(form,19);form.addView(small("PASSWORD   /   OPTIONAL"));gap(form,8);
        EditText pass=field("Leave blank for device key","");
        pass.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        form.addView(pass);
        gap(form,10);form.addView(label("Use the device key to reconnect automatically. Passwords are used once.",13,DIM,false));
        TextView msg=label(error,14,RED,false);pad(msg,0,12);form.addView(msg);
        TextView connect=button("Connect  →",BG,GREEN,()->{});
        form.addView(connect);
        click(connect,()->{
            if(connection!=null){cancelLogin();return;}
            reconnect=null;
            address=value(host);
            int at=address.indexOf('@');
            if(at<1||at>=address.length()-1){msg.setText("Enter user@host or user@host:port.");return;}
            String user=address.substring(0,at), server=address.substring(at+1);
            int port=22,split=server.lastIndexOf(':');
            if(split>0 && split==server.indexOf(':')){
                try{port=Integer.parseInt(server.substring(split+1));}catch(Exception e){port=-1;}
                server=server.substring(0,split);
            }
            if(port<=0||port>65535||server.contains("/")||server.contains(" ")||server.contains("@")){
                msg.setText("Check the hostname and SSH port.");return;
            }
            final int sshPort=port;
            final String hostname=server, secret=pass.getText().toString();
            final String key="key/"+address, pin=prefs.getString(key,"");
            SharedPreferences.Editor settings=prefs.edit().putString("address",address);
            if(!secret.isEmpty())settings.remove("autoAddress");
            settings.apply();
            hideKeyboard();host.setEnabled(false);pass.setEnabled(false);
            connect.setText("Connecting…    Cancel");msg.setText("");
            Connection c=new Connection();connection=c;
            io.execute(()->{
                try{
                    c.open(hostname,sshPort,user,secret,pin);
                    JSONObject result=c.request(obj("op","workspaces"));
                    handler.post(()->{
                        if(connection!=c)return;
                        pass.setText("");
                        spaces=result.optJSONArray("spaces");workspace="";
                        String saved=prefs.getString("ws/"+address,"");
                        for(int i=0;i<spaces.length();i++){
                            JSONObject w=spaces.optJSONObject(i);
                            if(i==0||w.optBoolean("active"))workspace=w.optString("id");
                            if(saved.equals(w.optString("id"))){workspace=saved;break;}
                        }
                        if(workspace.isEmpty()){login("Start a workspace in Herdr first.",false);return;}
                        if(secret.isEmpty() && !pin.isEmpty())
                            prefs.edit().putString("autoAddress",address).apply();
                        restoreLocation();
                    });
                }catch(Connection.Pin ex){
                    c.close();
                    handler.post(()->{
                        if(c!=connection)return;
                        connection=null;connect.setText("Connect  →");host.setEnabled(true);pass.setEnabled(true);
                        confirm("Verify SSH host key",hostname+"\n\n"+ex.actual+
                            "\n\nCompare with the server’s SSH fingerprint before trusting this key.","Trust and connect",()->{
                            prefs.edit().putString(key,ex.actual).apply();connect.performClick();
                        });
                    });
                }catch(Exception ex){
                    c.close();
                    handler.post(()->{if(c==connection)login(message(ex),false);});
                }
            });
        });
        gap(form,12);
        form.addView(secondary("Get this phone’s public key",()->io.execute(()->{
            try{
                String k=new Connection.DeviceKey().publicLine();
                handler.post(()->confirm("Device SSH key","Add this public key to the server’s authorized_keys for passwordless login. The private key stays on this phone.","Copy public key",()->copy(k)));
            }catch(Exception ex){handler.post(()->toast(message(ex)));}
        })));
        gap(form,10);form.addView(button("Forget saved host key",DIM,BG,()->{
            String saved=value(host);
            if(connection!=null)return;
            confirm("Forget host key?",saved+" will require verification next time.","Forget",
                ()->prefs.edit().remove("key/"+saved).remove("autoAddress").apply());
        }));
        if(auto && canReconnect(value(host))){
            reconnect=()->connect.performClick();
            if(active)reconnect.run();
        }
    }
    boolean canReconnect(String host){
        return !host.isEmpty() && host.equals(prefs.getString("autoAddress",""))
            && !prefs.getString("key/"+host,"").isEmpty();
    }
    // Navigation preferences contain no draft text, screen contents or requests.
    void saveLocation(){
        if(current.equals("login") || workspace.isEmpty())return;
        JSONObject location=obj("workspace",workspace,"page",current,"back",lastPage,
            "folder",folder,"ancestors",ancestors,"query",query);
        try{
            if(current.equals("terminal")){
                location.put("pane",pane.optString("id",pane.optString("pane")))
                    .put("terminal",pane.optString("terminal")).put("session",pane.optString("session"))
                    .put("agent",pane.optString("agent")).put("view",reader.requested)
                    .put("scroll",reader.position());
            }else location.put("scroll",restoreScroll>=0?restoreScroll:viewport.getScrollY());
        }catch(JSONException e){throw new IllegalArgumentException(e);}
        String key="location/"+address, encoded=location.toString();
        if(!encoded.equals(prefs.getString(key,"")))
            prefs.edit().putString("ws/"+address,workspace).putString(key,encoded).apply();
    }
    void restoreLocation(){
        final JSONObject saved;
        try{saved=new JSONObject(prefs.getString("location/"+address,"{}"));}
        catch(JSONException invalid){home();return;}
        folder=saved.optString("folder",prefs.getString("folder",""));
        query=saved.optString("query");ancestors=saved.optBoolean("ancestors");
        if(!workspace.equals(saved.optString("workspace"))){home();return;}
        int position=saved.optInt("scroll",-1);
        switch(saved.optString("page")){
            case "terminal":
                call(obj("op","tabs"),data->restorePane(saved,data.optJSONArray("tabs")));
                break;
            case "tree": tree(position);break;
            case "stats": showStats(position);break;
            default: home(position);
        }
    }
    void restorePane(JSONObject saved,JSONArray fresh){
        tabs=fresh;
        for(int i=0;i<tabs.length();i++){
            JSONObject tab=tabs.optJSONObject(i);
            JSONArray ps=tab.optJSONArray("panes");
            for(int j=0;j<ps.length();j++){
                JSONObject candidate=ps.optJSONObject(j);
                if(!workspace.equals(candidate.optString("workspace"))
                        || !saved.optString("pane").equals(candidate.optString("id"))
                        || !saved.optString("terminal").equals(candidate.optString("terminal"))
                        || !saved.optString("agent").equals(candidate.optString("agent"))
                        || !saved.optString("session").equals(candidate.optString("session")))continue;
                lastPage="tree".equals(saved.optString("back"))?"tree":"tabs";
                terminal(candidate,tabTitle(tab,candidate),saved);
                return;
            }
        }
        home();toast("The previous pane has closed or changed. Choose a tab.");
    }
    void restoreListPosition(){
        if(restoreScroll<0)return;
        ScrollView target=viewport;
        int y=restoreScroll;
        restoreScroll=-1;
        afterLayout(target,()->target.scrollTo(0,y));
    }
    void connectionLost(String error){
        saveLocation();
        boolean retry=!recovering && canReconnect(address);
        recovering=retry;
        String warning="Check the pane before repeating an action.";
        if(retry && busy)toast("Connection lost. "+warning);
        login(error+"\n"+warning,retry);
    }
    String message(Throwable ex){
        String m=ex.getMessage();
        if(m==null)return ex.getClass().getSimpleName();
        if(m.contains("Auth fail")||m.contains("USERAUTH"))return "SSH login failed. Check your user, password or device public key.";
        if(m.contains("UnknownHost")||m.contains("timed out")||m.contains("refused")||m.contains("unreachable"))
            return "Cannot reach the SSH host. Check Tailscale, hostname and port.\n"+m;
        return m;
    }
    void call(JSONObject req, Consumer<JSONObject> done) {
        exchange(req,done,false);
    }
    void poll(JSONObject req, Consumer<JSONObject> done) {
        if(!busy && !polling)exchange(req,done,true);
    }
    void exchange(JSONObject req, Consumer<JSONObject> done,boolean background) {
        exchange(req,done,background,null);
    }
    void exchange(JSONObject req, Consumer<JSONObject> done,boolean background,Runnable acknowledged) {
        if(busy){toast("Waiting for the server. Try again shortly.");return;}
        Connection c=connection;if(c==null)return;
        if(background)polling=true;else busy=true;
        int token=screen;
        // A stale SSH channel after sleep can leave a read waiting for keepalives.
        // Only time out read-only polls. Never retry a command on a new connection.
        Runnable timeout=()->{
            if(c==connection && polling && !busy)connectionLost("The workspace stopped responding.");
        };
        if(background)handler.postDelayed(timeout,15000);
        try{req.put("workspace",workspace);}catch(JSONException e){throw new IllegalArgumentException(e);}
        io.execute(()->{
            try{
                JSONObject result=c.request(req);
                handler.post(()->{
                    if(c!=connection)return;
                    recovering=false;
                    if(background)polling=false;else busy=false;
                    if(acknowledged!=null)acknowledged.run();
                    if(token==screen)done.accept(result);
                });
            } catch(Connection.RemoteError e){
                handler.post(()->{
                    if(c!=connection)return;
                    if(background)polling=false;else busy=false;
                    if(token==screen){
                        if(req.optString("op").equals("type") && typing!=null)typing.cancel();
                        if(req.optString("op").equals("directories")){
                            // Older helpers can still launch typed paths and phone history.
                            JSONArray recent=req.optJSONArray("recent");
                            done.accept(obj("paths",recent,"recent",recent));
                            toast("Update list-sessions-mobile to include previous session folders.");
                            return;
                        }
                        if(stats!=null && req.optString("op").equals("stats")){
                            stats.unavailable(message(e));return;
                        }
                        if(req.optString("op").equals("read")||current.equals("login"))home();
                        dialog("Request stopped").setMessage(message(e)).setPositiveButton("OK",null).show();
                    }
                });
            } catch(Exception e){
                handler.post(()->{if(c==connection)connectionLost(message(e));});
            } finally {
                if(background)handler.removeCallbacks(timeout);
            }
        });
    }
    String spaceName(){
        for(int i=0;i<spaces.length();i++)if(spaces.optJSONObject(i).optString("id").equals(workspace))
            return spaces.optJSONObject(i).optString("name");
        return workspace;
    }
    void chooseSpace(){
        call(obj("op","workspaces"),data->{
            spaces=data.optJSONArray("spaces");
            String[] names=new String[spaces.length()];
            for(int i=0;i<names.length;i++){
                JSONObject w=spaces.optJSONObject(i);names[i]=w.optString("name")+"   ·   "+w.optInt("count")+" tabs";
            }
            options("Workspace",names,i->{
                workspace=spaces.optJSONObject(i).optString("id");
                prefs.edit().putString("ws/"+address,workspace).apply();
                tabs=new JSONArray();home();
            });
        });
    }
    void top(String title,String action,Runnable fn) {
        LinearLayout bar=box(true);pad(bar,16,12);
        LinearLayout text=box(false);text.addView(title(title));gap(text,4);
        text.addView(clip(label("●  "+spaceName()+"  ▾",13,GREEN,true)));click(text,this::chooseSpace);
        bar.addView(text,flex());gap(bar,8);
        if(current.equals("tree")){
            bar.addView(secondary("＋ New",this::newTab));gap(bar,6);
        }
        bar.addView(secondary(action,fn));
        page.addView(bar);
    }
    void nav(){
        LinearLayout nav=box(true);nav.setBackgroundColor(CARD);pad(nav,8,6);
        String[] names={"Tabs","Sessions","Stats","Host"};
        Runnable[] actions={this::home,this::tree,()->showStats(-1),()->confirm(address,
            "Disconnect and clear all saved drafts on this phone? Your Herdr tabs and agents will keep running.",
            "Disconnect",this::signOut)};
        int selected=current.equals("stats")?2:current.equals("tree")?1:0;
        for(int i=0;i<names.length;i++){
            TextView tab=button(names[i],i==selected?GREEN:DIM,i==selected?DARKGREEN:CARD,actions[i]);
            tab.setSelected(i==selected);pad(tab,2,8);
            nav.addView(tab,flex());
        }
        page.addView(nav);
    }
    void showStats(int position){
        if(busy)return;
        clear("stats");restoreScroll=position;
        stats=new StatsPage(this);
        saveLocation();
    }
    void home(){home(-1);}
    void home(int position){
        clear("tabs");restoreScroll=position;top("Live tabs","＋  New",this::newTab);
        list=box(false);pad(list,14,4);viewport=scroll(list); page.addView(viewport,fill());nav();
        drawTabs();if(!busy)updateTabs();
        saveLocation();
    }
    void updateTabs(){
        poll(obj("op","tabs"),data->{
            JSONArray fresh=data.optJSONArray("tabs");
            if(!fresh.toString().equals(tabs.toString()) || list.getChildCount()==0){tabs=fresh;drawTabs();}
        });
    }
    String status(JSONObject p){
        String s=p.optString("status");
        return s.isEmpty()||s.equals("unknown")?"open":s;
    }
    static String heading(String tab,JSONObject session,String fallback){
        if(!tab.trim().isEmpty())return tab.trim();
        String name=session.optString("name").trim();
        return name.isEmpty()||name.equals("(no text)")?fallback:name;
    }
    static String tabTitle(JSONObject tab,JSONObject p){
        return heading(tab.optString("label",tab.optString("name")),p,tab.optString("name"));
    }
    static String sessionTitle(JSONObject row){
        return heading(row.optString("tabName"),row,row.optString("short"));
    }
    void subtitle(LinearLayout item,String title,JSONObject session){
        // A linked branch can have its own name as well as a transcript title.
        String name=session.optString("name").trim(),chat=session.optString("chat").trim();
        if(name.equalsIgnoreCase(title)||name.equals("(no text)"))name="";
        if(chat.equalsIgnoreCase(title)||chat.equalsIgnoreCase(name)||chat.equals("(no text)"))chat="";
        if(name.isEmpty()&&chat.isEmpty())return;
        TextView sub=label(name.isEmpty()?chat:chat.isEmpty()?name:name+"  ·  "+chat,13,DIM,false);
        sub.setMaxLines(2);sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        gap(item,4);item.addView(sub);
    }
    void drawTabs(){
        list.removeAllViews();
        caption=small(tabs.length()==0?"LOADING TABS…":tabs.length()+" TABS   /   "+workspace);
        pad(caption,4,9);list.addView(caption);
        for(int i=0;i<tabs.length();i++){
            JSONObject t=tabs.optJSONObject(i);JSONArray ps=t.optJSONArray("panes");
            LinearLayout card=box(false);card.setBackground(bg(CARD,16,LINE));
            for(int j=0;j<ps.length();j++){
                JSONObject p=ps.optJSONObject(j);
                LinearLayout item=box(false);pad(item,15,14);
                String name=tabTitle(t,p);
                LinearLayout title=box(true);title.addView(clip(label(name,17,TEXT,true)),flex());
                gap(title,6);title.addView(badge(status(p)));item.addView(title);
                subtitle(item,name,p);
                gap(item,7);
                String agent=p.optString("agent");String cwd=p.optString("cwd");
                item.addView(path((agent.isEmpty()?"Terminal":agent)+"    "+p.optString("id")+"    "+cwd));
                click(item,()->terminal(p,name));card.addView(item);
                if(j+1<ps.length()){ View rule=new View(this);rule.setBackgroundColor(LINE);card.addView(rule,size(-1,dp(1))); }
            }
            list.addView(card);gap(list,10);
        }
        if(tabs.length()>0)restoreListPosition();
    }
    JSONArray directoryHistory(){
        LinkedHashSet<String> recent=new LinkedHashSet<>();
        String last=prefs.getString("dir/"+address,"");
        if(!last.isEmpty())recent.add(last);
        try{
            JSONArray saved=new JSONArray(prefs.getString("dirHistory/"+address,"[]"));
            for(int i=0;i<saved.length();i++)recent.add(saved.getString(i));
        }catch(JSONException invalid){/* Keep the last path from earlier versions. */}
        return new JSONArray(recent);
    }
    void rememberDirectory(String cwd,JSONArray previous){
        LinkedHashSet<String> recent=new LinkedHashSet<>();
        recent.add(cwd);
        for(int i=0;i<previous.length();i++)recent.add(previous.optString(i));
        prefs.edit().putString("dir/"+address,cwd)
            .putString("dirHistory/"+address,new JSONArray(recent).toString()).apply();
    }
    void directories(Consumer<JSONObject> done){
        call(obj("op","directories","recent",directoryHistory()),done);
    }
    void newTab(){
        String[] types={"Claude","Codex","Terminal","list-sessions -i"};
        String[] cmds={"claude","codex","shell","picker"};
        options("New session or tab",types,i->directories(data->newTabForm(types[i],cmds[i],data)));
    }
    void newTabForm(String title,String kind,JSONObject data){
        JSONArray recent=data.optJSONArray("recent");
        LinearLayout v=box(false);pad(v,22,10);
        DirectoryField dir=new DirectoryField(this,"Working directory",recent.optString(0,"~"),data.optJSONArray("paths"));
        EditText name=field("Tab name",title);
        v.addView(small("WORKING DIRECTORY"));gap(v,6);v.addView(dir);
        gap(v,6);v.addView(label("Search previous folders or enter a path.",13,DIM,false));gap(v,16);
        v.addView(small("TAB NAME"));gap(v,6);v.addView(name);
        AlertDialog form=dialog(title).setView(scroll(v)).setNegativeButton("Cancel",null)
            .setPositiveButton("Open",null).create();
        form.show();
        form.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button->{
            String cwd=value(dir.input),tab=value(name);
            if(cwd.isEmpty()){dir.input.setError("Choose or enter a directory.");return;}
            if(tab.isEmpty()){name.setError("Enter a tab name.");return;}
            if(busy)return;
            form.dismiss();
            call(obj("op","new","kind",kind,"cwd",cwd,"label",tab),p->{
                rememberDirectory(p.optString("cwd",cwd),recent);
                terminal(p,tab);
            });
        });
    }
    String terminalName;
    void saveDraft(){
        if(composer==null || draftId==null || !draftChanged)return;
        if(!drafts.save(draftId,composer.getText().toString()) && !draftWarning){
            draftWarning=true;
            toast("Device key unavailable. Drafts will stay in memory only.");
        }
        draftChanged=false;
    }
    void bindDraft(JSONObject target){
        String next=new JSONArray(Arrays.asList(address,prefs.getString("key/"+address,""),workspace,
            target.optString("terminal"),target.optString("id",target.optString("pane")),
            target.optString("agent"),target.optString("session"))).toString();
        if(next.equals(draftId))return;
        if(typing!=null && typing.enabled){
            typing.cancel();
            toast("Terminal changed. Live typing stopped.");
        }
        files.reset();
        if(voice!=null)voice.discard();
        saveDraft();
        draftId=next;
        composer.setText(drafts.load(next));
        composer.setSelection(composer.length());
        draftChanged=false;
    }
    void acknowledgeDraft(String id,String text){
        // A reply can arrive after navigation, or after more text was typed.
        if(id.equals(draftId) && composer.getText().toString().equals(text)){
            composer.setText("");
            saveDraft();
        }else if(text.equals(drafts.load(id)))drafts.save(id,"");
    }
    void terminal(JSONObject target,String title) {
        terminal(target,title,null);
    }
    void terminal(JSONObject target,String title,JSONObject saved) {
        if(current.equals("tabs")||current.equals("tree"))lastPage=current;
        clear("terminal"); terminalName=title;
        String nextWorkspace=target.optString("workspace",workspace);
        if(!nextWorkspace.equals(workspace)){workspace=nextWorkspace;tabs=new JSONArray();}
        pane=target;
        LinearLayout bar=box(true);pad(bar,6,6);
        bar.addView(button("‹ Tabs",GREEN,BG,this::home));
        LinearLayout heading=box(false);terminalTitle=clip(label(title,16,TEXT,true));heading.addView(terminalTitle);
        state=clip(label("Connecting…",12,DIM,false));heading.addView(state);
        bar.addView(heading,flex());
        bar.addView(button("Switch",GREEN,BG,this::switchTab));
        bar.addView(button("•••",TEXT,CARD,this::paneMenu));page.addView(bar);
        HorizontalScrollView hs=new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);LinearLayout strip=box(true);pad(strip,6,5);
        String[] names={"Enter","↑","↓","←","→","Esc","Tab","⌫","Space","Ctrl+C","Ctrl+D","PgUp","PgDn","Home","End","Del","Shift+Tab","t","d","P","b","f","n","N","s","m","a","u","r","q","y"};
        String[] keys={"enter","up","down","left","right","escape","tab","backspace","space","ctrl-c","ctrl-d","pageup","pagedown","home","end","delete","shift-tab","t","d","P","b","f","n","N","s","m","a","u","r","q","y"};
        for(int i=0;i<keys.length;i++){
            final String key=keys[i];
            TextView b=button(names[i],i==0?GREEN:TEXT,CARD,()->{
                if(key.startsWith("ctrl-"))confirm("Send "+key+"?",terminalName,"Send",()->sendKey(key));
                else sendKey(key);
            });
            b.setMinWidth(dp(46));strip.addView(b);gap(strip,5);
        }
        hs.addView(strip);reader=new SessionReader(this,hs);
        if(saved!=null)reader.restore(saved.optString("view","auto"),saved.optInt("scroll",-1));
        LinearLayout compose=box(true);pad(compose,8,7);
        composer=field("Message or input","");
        composer.setSingleLine(false);composer.setMaxLines(5);composer.setHorizontallyScrolling(false);
        composer.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pad(composer,12,11);
        // A newly launched tab initially has only a terminal ID. Wait for its occupant.
        composer.setEnabled(pane.has("id"));
        if(pane.has("id"))bindDraft(pane);
        observe(composer,text->draftChanged=true);
        LinearLayout tools=box(true);pad(tools,8,1);
        voice=new Dictation(this,tools);
        controls=new AgentControls(this,tools);
        page.addView(tools);
        typing=new LiveTyping(this,tools,compose);
        compose.addView(composer,flex());gap(compose,6);
        sendButton=button("Send",BG,GREEN,()->send(false));
        compose.addView(sendButton);page.addView(compose);
        controls.refresh(pane,null);
        saveLocation();read();
    }
    JSONObject terminalRequest(String op,Object... kv){
        JSONObject req=obj(kv);
        try{
            req.put("op",op).put("pane",pane.optString("id",pane.optString("pane")))
                .put("terminal",pane.optString("terminal")).put("agent",pane.optString("agent"))
                .put("session",pane.optString("session"));
        }catch(JSONException e){throw new IllegalArgumentException(e);}
        return req;
    }
    void read(){
        String mode=reader.requested;
        poll(terminalRequest("read","view",mode,"version",reader.version,"history",mode.equals("history")),r->{
            if(!mode.equals(reader.requested)){read();return;}
            pane=r.optJSONObject("pane");
            bindDraft(pane);composer.setEnabled(!voice.recording());
            controls.refresh(pane,r.optJSONObject("queue"));
            if(!r.optString("name").isEmpty()){
                terminalName=r.optString("name");terminalTitle.setText(terminalName);
            }
            reader.display(r,mode);
            saveLocation();
            String st=status(pane);
            state.setText("●  "+st+"   "+pane.optString("id"));
            state.setTextColor(tint(st));
        });
    }
    void sendKey(String key){
        if(!pane.has("id"))return;
        if(typing!=null && typing.enabled){typing.key(key);return;}
        call(terminalRequest("key","key",key),r->afterInput());
    }
    void afterInput(){
        reader.jump();
        int token=screen;
        handler.postDelayed(()->{if(active && token==screen && !busy)read();},320);
    }
    void send(boolean paste){
        if(!pane.has("id")||value(composer).isEmpty())return;
        if(!paste && "blocked".equals(pane.optString("status")) && !pane.optString("agent").isEmpty()){
            toast("Answer the prompt in Live or queue this message for later.");
            reader.select("live");return;
        }
        String text=composer.getText().toString(),id=draftId;
        JSONObject q=terminalRequest("send","text",text,"paste",paste);
        exchange(q,r->{
            if(paste)reader.select("live");
            afterInput();
        },false,()->acknowledgeDraft(id,text));
    }
    void switchTab(){
        call(obj("op","tabs"),data->{
            tabs=data.optJSONArray("tabs");
            ArrayList<String> names=new ArrayList<>(),titles=new ArrayList<>();
            ArrayList<JSONObject> items=new ArrayList<>();
            for(int i=0;i<tabs.length();i++){
                JSONObject tab=tabs.optJSONObject(i);JSONArray ps=tab.optJSONArray("panes");
                for(int j=0;j<ps.length();j++){
                    JSONObject p=ps.optJSONObject(j);items.add(p);titles.add(tabTitle(tab,p));
                    names.add((p.optString("terminal").equals(pane.optString("terminal"))?"✓  ":"")+
                        tabTitle(tab,p)+"   ·   "+status(p)+(ps.length()>1?"   "+p.optString("id"):""));
                }
            }
            options("Switch tab or pane",names.toArray(new String[0]),i->terminal(items.get(i),titles.get(i)));
        });
    }
    void paneMenu(){
        options(terminalName,new String[]{"Show live screen","Jump to latest",
                "Rename tab","Split into two panes","Show on desktop","Close this pane"},i->{
            if(i==0)reader.select("live");
            if(i==1)reader.jump();
            if(i==2)ask("Rename tab","Label",terminalName,name->call(terminalRequest("rename","label",name),r->terminal(pane,name)));
            if(i==3)call(terminalRequest("split"),p->terminal(p,terminalName));
            if(i==4)call(terminalRequest("focus"),r->toast("Focused on desktop"));
            if(i==5)confirm("Close "+terminalName+"?","This ends the selected terminal on the computer too. Unfinished work can be lost.","Close pane",
                    ()->call(terminalRequest("close","confirm",pane.optString("id")),r->home()));
        });
    }

    boolean ancestors;
    void tree(){tree(-1);}
    void tree(int position){
        clear("tree");restoreScroll=position;top("Sessions","Refresh",this::loadTree);
        LinearLayout filter=box(true);pad(filter,14,2);
        EditText search=field("Search tab, chat, path or ID",query);
        filter.addView(search,flex());gap(filter,8);filter.addView(secondary("Folder",this::folderDialog));
        page.addView(filter);
        caption=path(folder.isEmpty()?"All projects":folder);pad(caption,18,10);page.addView(caption);
        list=box(false);pad(list,12,0);viewport=scroll(list);page.addView(viewport,fill());nav();
        observe(search,s->{query=s;drawTree();});
        if(rows.length()>0)drawTree();
        if(!busy)loadTree();
        saveLocation();
    }
    void folderDialog(){
        directories(data->folderDialog(data.optJSONArray("paths")));
    }
    void folderDialog(JSONArray paths){
        LinearLayout form=box(false);pad(form,20,10);
        DirectoryField dir=new DirectoryField(this,"Blank for all projects",folder,paths);
        CheckBox parent=new CheckBox(this);parent.setText("Include parent sessions that visited this checkout");
        parent.setChecked(ancestors);
        form.addView(dir);form.addView(parent);
        dialog("Project directory").setView(form).setNegativeButton("Cancel",null)
            .setPositiveButton("Load",(d,i)->{
                folder=value(dir.input);ancestors=parent.isChecked();
                saveLocation();loadTree();
            }).show();
    }
    void loadTree(){
        caption.setText("Reading session history…");
        call(obj("op","tree","cwd",folder,"ancestors",ancestors),data->{
            rows=data.optJSONArray("rows");drawTree();
        });
    }
    final Map<String,TextView> sessionBadges=new HashMap<>();
    void updateBadges(){
        if(rows.length()>0)poll(obj("op","tabs","sessions",true),this::refreshSessionTabs);
    }
    void refreshSessionTabs(JSONObject data){
        JSONObject live=data.optJSONObject("live");
        if(live==null){
            // Earlier SSH helpers return the ordinary workspace tab list.
            live=new JSONObject();
            JSONArray fresh=data.optJSONArray("tabs");
            for(int i=0;fresh!=null && i<fresh.length();i++){
                JSONObject tab=fresh.optJSONObject(i);
                JSONArray ps=tab.optJSONArray("panes");
                for(int j=0;j<ps.length();j++){
                    JSONObject p=ps.optJSONObject(j);
                    try{live.put(p.optString("agent")+":"+p.optString("session"),
                        obj("tabName",tab.optString("name"),"status",status(p)));}
                    catch(JSONException invalid){return;}
                }
            }
        }
        boolean renamed=false;
        for(int i=0;i<rows.length();i++){
            JSONObject r=rows.optJSONObject(i);
            String key=r.optString("agent")+":"+r.optString("id");
            JSONObject tab=live.optJSONObject(key);
            String name=tab==null?"":tab.optString("tabName");
            String st=tab==null?"closed":status(tab);
            renamed|=!name.equals(r.optString("tabName"));
            try{r.put("tabName",name).put("status",st);}
            catch(JSONException invalid){return;}
            TextView t=sessionBadges.get(key);
            if(t!=null){t.setText("● "+st);t.setTextColor(tint(st));}
        }
        if(renamed){
            restoreScroll=viewport.getScrollY();
            drawTree();
        }
    }
    void gitBadge(LinearLayout item,String text,int color){
        TextView badge=label(text,13,BG,true);
        badge.setBackground(bg(color,7,0));pad(badge,9,5);
        item.addView(badge,size(-2,-2));gap(item,7);
    }
    void drawTree(){
        list.removeAllViews();sessionBadges.clear();
        int count=0;
        String filter=query.toLowerCase(Locale.ROOT);
        for(int i=0;i<rows.length();i++){
            JSONObject r=rows.optJSONObject(i);
            String id=r.optString("id"),name=sessionTitle(r),kind=r.optString("kind"),cwd=r.optString("cwd");
            JSONObject integration=r.optJSONObject("integration");
            String mergeState=integration==null?"":integration.optString("state");
            String target=integration==null?"":integration.optString("target");
            String hash=integration==null?r.optString("merged"):integration.optString("commit");
            boolean included=mergeState.equals("merged")||mergeState.equals("original");
            boolean newer=mergeState.equals("new"),dirty=r.optBoolean("dirty");
            int committed=r.optInt("committed"),inferred=r.optInt("inferred");
            boolean direct=committed>0 && integration==null;
            int yellow=0xffffd66b;
            String badgeText=included?(mergeState.equals("original")?"✓ IN "+target:"✓ MERGED"):
                newer?"+ NEW COMMITS":hash.isEmpty()?"":"LAST MERGED";
            if(direct)badgeText=(inferred>0?"≈ COMMITTED":"✓ COMMITTED")+" ("+committed+")";
            if(!(name+" "+r.optString("name")+" "+r.optString("chat")+" "+id+" "+kind+" "+cwd+" "+badgeText+" "+target+" "+hash+(dirty?" dirty":""))
                    .toLowerCase(Locale.ROOT).contains(filter))continue;
            count++;
            int depth=Math.min(4,r.optInt("depth"));
            LinearLayout item=box(false);item.setPadding(dp(12+depth*13),dp(13),dp(10),dp(13));
            if(kind.equals("main"))item.setBackground(bg(CARD,12,0));
            if(dirty||newer)item.setBackground(bg(0xff2c2516,12,0xff5d4c22));
            else if(direct && inferred>0)item.setBackground(bg(0xff13263d,12,0xff294566));
            else if(included || direct)item.setBackground(bg(0xff102924,12,0xff255247));
            LinearLayout first=box(true);
            int ink=direct && inferred>0?BLUE:included||direct?GREEN:TEXT;
            TextView t=label((depth>0?"↳  ":"")+name,17,dirty||newer?yellow:ink,true);
            t.setMaxLines(2);t.setEllipsize(android.text.TextUtils.TruncateAt.END);first.addView(t,flex());
            String st=r.optString("status").toLowerCase(Locale.ROOT);
            TextView live=label("● "+st,12,tint(st),true);
            sessionBadges.put(r.optString("agent")+":"+id,live);gap(first,5);first.addView(live);
            item.addView(first);subtitle(item,name,r);gap(item,6);
            if(!badgeText.isEmpty()){
                int color=direct?ink:included?GREEN:newer?yellow:DIM;
                String shortHash=hash.substring(0,Math.min(hash.length(),8));
                gitBadge(item,badgeText+(newer||direct?"":"  ·  "+shortHash),color);
            }
            if(dirty)gitBadge(item,"! DIRTY",yellow);
            String meta=r.optString("agent")+"  ·  "+kind+"  ·  "+r.optString("short");
            item.addView(label(meta,12,r.optString("agent").equals("codex")?BLUE:AMBER,true));
            gap(item,5);item.addView(path(cwd));click(item,()->details(r));list.addView(item);
            View line=new View(this);line.setBackgroundColor(LINE);list.addView(line,size(-1,dp(1)));
        }
        caption.setText(count+(count==1?" session":" sessions")+"   ·   "+(folder.isEmpty()?"All projects":folder));
        if(count==0)list.addView(label("No matches. Try another directory or clear your search.",15,DIM,false));
        restoreListPosition();
    }
    void details(JSONObject row){
        call(obj("op","details","id",row.optString("id")),data->{
            LinearLayout form=box(false);pad(form,18,12);
            String title=sessionTitle(row);
            AlertDialog d=dialog(title).setView(scroll(form)).setNegativeButton("Back",null).create();
            subtitle(form,title,row);
            if(form.getChildCount()>0)gap(form,12);
            form.addView(button(row.optBoolean("pending")?"Start session":"Open session  →",BG,GREEN,()->{d.dismiss();launch(row,"resume",row.optString("agent"));}));
            if(!row.optBoolean("pending")){
                gap(form,9);
                form.addView(secondary("New child session",()->{
                    d.dismiss();
                    chooseChild(row);
                }));
                if(!row.optString("kind").matches("main|session")){
                    gap(form,9);LinearLayout actions=box(true);
                    actions.addView(secondary("Merge…",()->{d.dismiss();launch(row,"merge",row.optString("agent"));}),flex());
                    gap(actions,8);
                    actions.addView(secondary("Reparent…",()->{d.dismiss();reparent(row);}),flex());form.addView(actions);
                }
            }
            JSONArray fields=data.optJSONArray("fields");
            for(int i=1;i<fields.length();i++){
                JSONArray f=fields.optJSONArray(i);gap(form,13);form.addView(small(f.optString(0).toUpperCase(Locale.ROOT)));
                gap(form,4);TextView t=label(f.optString(1),14,TEXT,false);t.setTextIsSelectable(true);form.addView(t);
            }
            String last=data.optString("last");
            if(!last.isEmpty()){gap(form,14);form.addView(small("LAST PROMPT"));gap(form,5);form.addView(label(last,14,DIM,false));}
            d.show();
        });
    }
    void chooseChild(JSONObject row){
        String[] kinds={"branch","independent","independent+ids","fork","subtree"};
        options("Child type",new String[]{"Branch · own worktree","Independent · no parent info",
                "Independent · with parent IDs","Fork · shared files","Subtree · tracked directory"},
            i->options("Choose the child agent",new String[]{"Claude","Codex"},a->launch(row,kinds[i],a==0?"claude":"codex")));
    }
    void launch(JSONObject row,String action,String agent){
        call(obj("op","launch","id",row.optString("id"),"action",action,"child",agent),
             result->terminal(result,(action.equals("resume")?"":action+" · ")+sessionTitle(row)));
    }
    void reparent(JSONObject child){
        String id=child.optString("id");
        int idx=0;
        while(idx<rows.length()&&!rows.optJSONObject(idx).optString("id").equals(id))idx++;
        if(idx==rows.length())return;
        int root=idx,old=idx-1,end=idx+1,depth=child.optInt("depth");
        while(root>0 && rows.optJSONObject(root).optInt("depth")>0)root--;
        while(old>=0 && rows.optJSONObject(old).optInt("depth")>=depth)old--;
        while(end<rows.length() && rows.optJSONObject(end).optInt("depth")>depth)end++;
        ArrayList<String> ids=new ArrayList<>(),names=new ArrayList<>();
        for(int i=root;i<rows.length();i++){
            JSONObject r=rows.optJSONObject(i);
            if(i>root && r.optInt("depth")==0)break;
            if(i==old||i>=idx&&i<end||r.optBoolean("pending"))continue;
            names.add((i==root?"main  ·  ":"")+sessionTitle(r)+"  ·  "+r.optString("short"));
            ids.add(r.optString("id"));
        }
        if(ids.isEmpty()){toast("No other parent in this tree");return;}
        options("Choose a parent",names.toArray(new String[0]),i->
            call(obj("op","reparent","id",id,"parent",ids.get(i)),result->
                confirm("Move under "+result.optString("name")+"?",result.optString("target")+"\n"+result.optString("repo")+
                    "\n\nFiles and existing conversations stay in place.","Reparent",()->
                    call(obj("op","confirm","id",id,"token",result.optString("token")),ok->loadTree()))));
    }
}
