package dev.plex1.sessions;

import android.view.*;
import android.widget.*;
import android.content.*;
import android.text.*;
import android.text.style.URLSpan;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,manifest=Config.NONE)
public class SessionUiTest {
    MainActivity ui;
    JSONObject pane;
    @Before public void open(){
        ui=Robolectric.buildActivity(MainActivity.class).create().get();
        ui.address="user@machine";
        ui.workspace="w1";
        pane=ui.obj("id","p1","workspace","w1","terminal","term1","agent","codex","session","abc");
    }
    @After public void close(){ui.files.close();ui.io.shutdownNow();ui.images.shutdownNow();}

    public static class TypingActivity extends MainActivity {
        final java.util.List<JSONObject> sent=new java.util.ArrayList<>();
        java.util.function.Consumer<JSONObject> reply;
        @Override void poll(JSONObject req,java.util.function.Consumer<JSONObject> done){}
        @Override void call(JSONObject req,java.util.function.Consumer<JSONObject> done){
            assertNull(reply);
            sent.add(req);reply=done;
        }
        void ack(){
            java.util.function.Consumer<JSONObject> callback=reply;
            reply=null;
            callback.accept(obj("text","Model menu"));
        }
    }
    TypingActivity openTyping(){
        close();
        TypingActivity phone=Robolectric.buildActivity(TypingActivity.class).create().get();
        ui=phone;
        ui.address="user@machine";ui.workspace="w1";ui.connection=new Connection();
        ui.terminal(pane,"Test");
        ui.composer.setText("My draft");
        ui.typing.start();
        return phone;
    }
    void flushKeys(){
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(25,java.util.concurrent.TimeUnit.MILLISECONDS);
    }
    private void pickOption(int index,String expected){
        android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        ListView choices=dialog.getListView();
        assertEquals(expected,choices.getItemAtPosition(index));
        choices.performItemClick(choices.getAdapter().getView(index,null,choices),index,index);
    }
    @Test public void independentActionsKeepTheChosenContextAndAgent() throws Exception {
        close();
        TypingActivity phone=Robolectric.buildActivity(TypingActivity.class).create().get();
        ui=phone;
        for(int i=0;i<2;i++){
            phone.chooseChild(pane);
            pickOption(i+1,i==0?"Independent · no parent info":"Independent · with parent IDs");
            pickOption(i,i==0?"Claude":"Codex");
            JSONObject req=phone.sent.get(i);
            assertEquals("launch",req.getString("op"));
            assertEquals(i==0?"independent":"independent+ids",req.getString("action"));
            assertEquals(i==0?"claude":"codex",req.getString("child"));
            phone.reply=null;
        }
    }
    @Test public void terminalTypingOrdersImeAndToolbarEventsWithoutSubmittingDraft() throws Exception {
        TypingActivity phone=openTyping();
        assertEquals("live",ui.reader.requested);
        android.view.inputmethod.InputConnection ime=ui.typing.keyboard.onCreateInputConnection(
            new android.view.inputmethod.EditorInfo());
        ime.commitText("/",1);
        ime.setComposingText("m",1);
        ime.setComposingText("mod",1);
        ime.commitText("model",1);
        flushKeys();
        assertEquals(1,phone.sent.size());
        JSONObject first=phone.sent.get(0);
        assertEquals("type",first.getString("op"));
        assertEquals("p1",first.getString("pane"));
        assertEquals("abc",first.getString("session"));
        assertEquals(new JSONArray("[\"/\",\"m\",\"o\",\"d\",\"e\",\"l\"]").toString(),first.getJSONArray("keys").toString());
        ime.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_NONE);
        ui.sendKey("down");
        ime.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_UP));
        ui.sendKey("escape");
        ui.typing.done();
        assertFalse(ime.commitText("x",1));
        assertEquals(1,phone.sent.size());
        phone.ack();
        assertEquals("[\"enter\"]",phone.sent.get(1).getJSONArray("keys").toString());
        phone.ack();
        assertEquals("[\"down\",\"up\",\"escape\"]",phone.sent.get(2).getJSONArray("keys").toString());
        phone.ack();
        assertFalse(ui.typing.enabled);
        assertEquals("auto",ui.reader.requested);
        assertEquals("My draft",ui.composer.getText().toString());
    }
    @Test public void terminalTypingDropsPendingAndStaleKeysWhenSessionChanges() throws Exception {
        TypingActivity phone=openTyping();
        android.view.inputmethod.InputConnection ime=ui.typing.keyboard.onCreateInputConnection(
            new android.view.inputmethod.EditorInfo());
        assertFalse(ime.commitText("a\nb",1));
        ime.setComposingText("a😀",1);
        ime.deleteSurroundingText(2,0);
        ime.commitText("ab",1);
        flushKeys();
        assertEquals("[\"a\",\"😀\",\"backspace\",\"b\"]",phone.sent.get(0).getJSONArray("keys").toString());
        ui.sendKey("enter");
        ui.bindDraft(new JSONObject(pane.toString()).put("session","other"));
        assertFalse(ui.typing.enabled);
        assertFalse(ime.commitText("x",1));
        phone.ack();
        flushKeys();
        assertEquals(1,phone.sent.size());
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void fileActionsAreSeparateFromBrowserLinksAndCode(){
        ui.terminal(pane,"Proofstream");
        LinearLayout box=ui.box(false);
        RichText.message(ui,box,"[Illustrated brief](proofstream/phase2/Proofstream-II.pdf)\n"
            +"[Paper](<paper notes.md> \"title\")\n[Web](https://example.org/data.zip) `[code](f.zip)`");
        TextView view=(TextView)box.getChildAt(0);
        Spanned text=(Spanned)view.getText();
        FileLink[] files=text.getSpans(0,text.length(),FileLink.class);
        assertEquals(2,files.length);
        assertEquals("paper notes.md",files[1].path);
        assertEquals(1,links(view).length);
        assertNull(FileLink.parse("//external.site/file.zip"));
        assertNull(FileLink.parse("file:///sdcard/a.md"));
        assertNull(FileLink.parse("content://other.app/a"));
        assertNull(FileLink.parse("#heading"));
        view.measure(View.MeasureSpec.makeMeasureSpec(420,View.MeasureSpec.EXACTLY),
                     View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        view.layout(0,0,view.getMeasuredWidth(),view.getMeasuredHeight());
        MotionEvent touch=MotionEvent.obtain(0,10,MotionEvent.ACTION_DOWN,8,8,0);
        assertSame(files[0],FileLink.hit(view,touch));
        touch.recycle();
        android.app.AlertDialog host=ui.dialog("Results").setView(box).show();
        long now=android.os.SystemClock.uptimeMillis();
        MotionEvent down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,8,8,0);
        view.dispatchTouchEvent(down);
        down.recycle();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(1,java.util.concurrent.TimeUnit.SECONDS);
        android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(host,dialog);
        assertEquals(4,dialog.getListView().getCount());
        assertEquals("Download",dialog.getListView().getItemAtPosition(0));
        assertEquals("Copy path",dialog.getListView().getItemAtPosition(3));
        dialog.dismiss();
        host.dismiss();
    }

    @Test public void downloadPublishesOnlyAfterCopy() throws Exception {
        android.net.Uri folder=android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        android.net.Uri destination=android.content.ContentUris.withAppendedId(folder,127);
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
        byte[] zip={1,2,3,4};
        boolean[] published={false};
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("media",new ContentProvider(){
            public boolean onCreate(){return true;}
            public String getType(android.net.Uri uri){return null;}
            public android.database.Cursor query(android.net.Uri uri,String[] a,String b,String[] c,String d){return null;}
            public int delete(android.net.Uri u,String s,String[] a){fail("Unexpected delete");return 0;}
            public android.net.Uri insert(android.net.Uri uri,ContentValues values){
                assertEquals(folder,uri);
                assertEquals("Proofstream-II.zip",values.getAsString("_display_name"));
                assertEquals("application/zip",values.getAsString("mime_type"));
                assertEquals(1,values.getAsInteger("is_pending").intValue());
                return destination;
            }
            public int update(android.net.Uri uri,ContentValues values,String s,String[] a){
                assertEquals(destination,uri);
                assertArrayEquals(zip,bytes.toByteArray());
                assertEquals(0,values.getAsInteger("is_pending").intValue());
                published[0]=true;
                return 1;
            }
        });
        Shadows.shadowOf(ui.getContentResolver()).registerOutputStream(destination,bytes);
        java.io.File file=SharedFile.create(ui,"Proofstream-II.zip");
        java.nio.file.Files.write(file.toPath(),zip);
        ui.files.publish(file,null);
        assertTrue(published[0]);
        assertFalse(file.exists());
    }

    @Test public void verifiedFilesGetReadOnlyGrantsAndIncompleteDownloadsAreRemoved() throws Exception {
        byte[] data=new byte[170000];
        new java.util.Random(1).nextBytes(data);
        java.io.ByteArrayOutputStream stream=new java.io.ByteArrayOutputStream();
        stream.write((ui.obj("size",data.length,"name","Proofstream-II.zip").toString()+"\n").getBytes("UTF-8"));
        stream.write(data);
        stream.write(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        long[] progress={0};
        byte[] packet=stream.toByteArray();
        java.io.File file=new FileTransfer().receive(ui,new java.io.ByteArrayInputStream(packet),
            (done,size)->{assertEquals(data.length,size);progress[0]=done;});
        assertEquals(data.length,progress[0]);
        assertArrayEquals(data,java.nio.file.Files.readAllBytes(file.toPath()));
        assertEquals(file,SharedFile.resolve(ui,SharedFile.uri(file)));
        Intent share=FileActions.external(file,true);
        assertEquals(Intent.ACTION_SEND,share.getAction());
        assertEquals("application/zip",share.getType());
        assertEquals(SharedFile.uri(file),share.getClipData().getItemAt(0).getUri());
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,share.getFlags());
        Intent view=FileActions.external(file,false);
        assertEquals(Intent.ACTION_VIEW,view.getAction());
        assertEquals("content",view.getScheme());
        assertEquals("text/html",SharedFile.mime("Explorer.html"));
        assertEquals("application/pdf",SharedFile.mime("brief.PDF"));
        assertEquals("text/markdown",SharedFile.mime("README.md"));
        java.io.File root=file.getParentFile().getParentFile();
        SharedFile.discard(file);
        int before=root.list().length;
        assertThrows(java.io.IOException.class,()->SharedFile.create(ui,"../outside"));
        assertThrows(java.io.EOFException.class,()->new FileTransfer().receive(ui,
            new java.io.ByteArrayInputStream(packet,0,packet.length-1),(a,b)->{}));
        packet[packet.length-1]^=1;
        assertThrows(java.io.IOException.class,()->new FileTransfer().receive(ui,
            new java.io.ByteArrayInputStream(packet),(a,b)->{}));
        FileTransfer job=new FileTransfer();
        assertThrows(java.io.InterruptedIOException.class,()->job.receive(ui,
            new java.io.ByteArrayInputStream(packet),(a,b)->{if(a>0)job.cancel();}));
        assertEquals(before,root.list().length);
    }

    @Test public void mathMarkersStayOutsideCodePricesAndLinks(){
        LinearLayout box=ui.box(false);
        String line="Use $x^2$ then \\(\\alpha_i\\), **$y$**. Pay $5 or $12. \\$literal\\$ "
            +"`$ignore$` [site](https://example.net) and $$x+y$$";
        RichText.message(ui,box,line);
        TextView body=(TextView)box.getChildAt(0);
        Spanned text=(Spanned)body.getText();
        Typesetter.Mark[] marks=text.getSpans(0,text.length(),Typesetter.Mark.class);
        assertEquals(4,marks.length);
        assertEquals("x^2",marks[0].tex);
        assertEquals("\\alpha_i",marks[1].tex);
        assertEquals("y",marks[2].tex);
        assertEquals("x+y",marks[3].tex);
        assertEquals(1,links(body).length);
        assertTrue(text.toString().contains("$ignore$"));
    }
    @Test public void mathBlocksLeaveIncompleteOutputAndCodeAlone(){
        for(String raw:new String[]{"$$x+y$$","\\[\nx+y\n\\]","$$\nx+y\n$$"}){
            StringBuilder tex=new StringBuilder();
            String[] lines=raw.split("\n");
            assertEquals(lines.length-1,RichText.displayMath(lines,0,tex));
            assertEquals("x+y",tex.toString().trim());
        }
        assertEquals(-1,RichText.displayMath(new String[]{"\\[","x+y","```","\\]"},0,new StringBuilder()));
        String env="\\begin{align*}\na &= 1\n\\end{align*}";
        StringBuilder tex=new StringBuilder();
        assertEquals(2,RichText.displayMath(env.split("\n"),0,tex));
        assertEquals(env,tex.toString());
        LinearLayout box=ui.box(false);
        RichText.message(ui,box,"```python\n$x$\n```");
        LinearLayout panel=(LinearLayout)box.getChildAt(1);
        TextView code=(TextView)((HorizontalScrollView)panel.getChildAt(1)).getChildAt(0);
        assertEquals("$x$",code.getText().toString());
        Spanned src=(Spanned)code.getText();
        assertEquals(0,src.getSpans(0,src.length(),Typesetter.Mark.class).length);
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void localChartShowsInlineAndOpensZoom() throws Exception {
        ui.terminal(pane,"results");
        LinearLayout box=ui.box(false);
        RichText.message(ui,box,"Verified.\n\n![Decoder performance](./proofstream/results/decode.png)\nAfter",ui.reader);
        assertEquals(3,box.getChildCount());
        assertEquals("Verified.",((TextView)box.getChildAt(0)).getText().toString());
        ChatImage chart=(ChatImage)box.getChildAt(1);
        assertEquals("Decoder performance",chart.title);
        assertEquals("./proofstream/results/decode.png",chart.source);
        assertEquals("After",((TextView)box.getChildAt(2)).getText().toString());
        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(1440,612,android.graphics.Bitmap.Config.ARGB_8888);
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,bytes);
        android.graphics.BitmapFactory.Options opts=new android.graphics.BitmapFactory.Options();
        chart.showPreview(ChatImage.decode(bytes.toByteArray(),false,opts),opts.inSampleSize>1);
        assertEquals(View.VISIBLE,chart.picture.getVisibility());
        assertEquals(1440,chart.picture.getDrawable().getIntrinsicWidth());
        assertEquals(612,chart.picture.getDrawable().getIntrinsicHeight());
        ui.active=true;
        chart.performClick();
        android.app.Dialog viewer=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(viewer.isShowing());
        assertTrue((viewer.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0);
        viewer.dismiss();
        chart.preview(false);
        assertNull(chart.picture.getDrawable());
    }

    @Test public void codeAndWebLinksDoNotFetchSessionImages(){
        ui.terminal(pane,"results");
        LinearLayout box=ui.box(false);
        RichText.message(ui,box,"`![example](file.png)`\n![remote](https://example.org/image.jpg)\n"
            +"```\n![code](file.png)\n```",ui.reader);
        for(int i=0;i<box.getChildCount();i++)assertFalse(box.getChildAt(i) instanceof ChatImage);
        assertEquals("https://example.org/image.jpg",links((TextView)box.getChildAt(0))[0].getURL());
        box.removeAllViews();
        RichText.message(ui,box,"See ![a](fig (1).png) and ![](fig%202.png) here",ui.reader);
        assertEquals(5,box.getChildCount());
        assertEquals("fig (1).png",((ChatImage)box.getChildAt(1)).source);
        assertEquals("fig%202.png",((ChatImage)box.getChildAt(3)).source);
    }

    @Test public void workingAgentHasSeparateStopSendAndQueueControls() throws Exception {
        pane.put("status","working");
        ui.terminal(pane,"coding");
        ui.controls.refresh(pane,ui.obj("count",2));
        assertEquals("Send now",ui.sendButton.getText().toString());
        assertEquals(View.VISIBLE,ui.controls.stop.getVisibility());
        assertEquals(View.VISIBLE,ui.controls.enqueue.getVisibility());
        assertEquals("2",ui.controls.pending.getText().toString());
        ui.composer.setText("keep this draft");
        ui.controls.stop.performClick();
        android.app.AlertDialog confirm=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(confirm.isShowing());
        confirm.dismiss();
        assertEquals("keep this draft",ui.value(ui.composer));
        pane.put("status","blocked");
        ui.controls.refresh(pane,ui.obj("count",1,"error","paused"));
        assertEquals(View.GONE,ui.controls.stop.getVisibility());
        assertEquals("! 1",ui.controls.pending.getText().toString());
        ui.send(false);
        assertEquals("live",ui.reader.requested);
        assertEquals("keep this draft",ui.value(ui.composer));
        ui.controls.refresh(pane.put("agent","").put("session",""),null);
        assertEquals(View.GONE,ui.controls.enqueue.getVisibility());
        assertEquals(View.GONE,ui.controls.pending.getVisibility());
    }

    @Test public void dictationInsertsAtCursorAndKeepsEditsMadeDuringTranscription(){
        ui.terminal(pane,"coding");
        ui.composer.setText("Merge now");
        Dictation.insert(ui.composer,"Merge now",5," opwidth ");
        assertEquals("Merge opwidth now",ui.value(ui.composer));
        ui.composer.append(" and");
        Dictation.insert(ui.composer,"Merge opwidth now",5,"run tests");
        assertEquals("Merge opwidth now and run tests",ui.value(ui.composer));
        assertFalse(ui.voice.recording());
        assertFalse(ui.busy);
    }

    @Test public void recentDirectoriesAreMostRecentFirstAndPerHost(){
        ui.prefs.edit().putString("dir/"+ui.address,"/legacy").apply();
        assertEquals("/legacy",ui.directoryHistory().optString(0));
        ui.rememberDirectory("/new folder",ui.directoryHistory());
        ui.rememberDirectory("/legacy",ui.directoryHistory());
        assertEquals(2,ui.directoryHistory().length());
        assertEquals("/legacy",ui.directoryHistory().optString(0));
        assertEquals("/new folder",ui.directoryHistory().optString(1));
        ui.address="someone@another";
        assertEquals(0,ui.directoryHistory().length());
    }
    @Test public void newSessionDropdownSelectsFullPathAndAllowsCustomInput() throws Exception {
        JSONArray paths=new JSONArray().put("/first/spire-hdl").put("/second folder/spire-hdl").put("/repo/tool");
        DirectoryField dir=new DirectoryField(ui,"Working directory","~",paths);
        assertEquals(2,dir.paths.matches("SPIRE").size());
        assertEquals("/second folder/spire-hdl",dir.paths.matches("folder/spire").get(0));
        assertEquals(3,dir.paths.matches("").size());
        android.app.AlertDialog dialog=ui.dialog("Codex").setView(dir).show();
        try{
            dir.getChildAt(1).performClick();
            for(int i=0;i<50 && !dir.input.isPopupShowing();i++){
                Thread.sleep(10);
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            assertTrue(dir.input.isPopupShowing());
            ListPopupWindow popup=org.robolectric.shadows.ShadowListPopupWindow.getLatestListPopupWindow();
            assertTrue(popup.performItemClick(1));
            assertEquals("/second folder/spire-hdl",ui.value(dir.input));
            dir.input.setText("/different path",false);
            assertEquals("/different path",ui.value(dir.input));
        }finally{dialog.dismiss();}
    }

    private URLSpan[] links(TextView view){
        Spanned text=(Spanned)view.getText();
        return text.getSpans(0,text.length(),URLSpan.class);
    }
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void tapMarkdownLabelOpensWebAddress(){
        LinearLayout box=ui.box(false);
        String url="https://example.org/wiki/Test_(page)?a=1&b=2#section";
        RichText.message(ui,box,"**[Read this]("+url+")**");
        TextView view=(TextView)box.getChildAt(0);
        assertEquals(1,links(view).length);
        assertEquals(url,links(view)[0].getURL());
        assertTrue(view.isTextSelectable());
        view.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                     View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        view.layout(0,0,320,view.getMeasuredHeight());
        for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
            MotionEvent touch=MotionEvent.obtain(0,10,action,5,6,0);
            view.onTouchEvent(touch);
            touch.recycle();
        }
        Intent opened=Shadows.shadowOf(ui).getNextStartedActivity();
        assertNotNull(opened);
        assertEquals(Intent.ACTION_VIEW,opened.getAction());
        assertEquals(url,opened.getDataString());
    }
    @Test public void linksInTablesAndTerminalPreserveVisibleText(){
        LinearLayout box=ui.box(false);
        RichText.message(ui,box,"Name | Site\n---|---\nDemo | [Visit](https://example.org/docs)");
        LinearLayout panel=(LinearLayout)box.getChildAt(1);
        TableLayout grid=(TableLayout)((HorizontalScrollView)panel.getChildAt(1)).getChildAt(0);
        TextView cell=(TextView)((TableRow)grid.getChildAt(1)).getChildAt(1);
        assertEquals("https://example.org/docs",links(cell)[0].getURL());
        TextView raw=new TextView(ui);
        RichText.show(raw,TerminalText.render("See (http://aime04:8123/\033[31mtest\033[0m)."));
        assertEquals("See (http://aime04:8123/test).",raw.getText().toString());
        assertEquals("http://aime04:8123/test",links(raw)[0].getURL());
        box.removeAllViews();
        RichText.message(ui,box,"[run](intent://example.org) [read](file:///local) https://example.org/test. www.example.org");
        URLSpan[] found=links((TextView)box.getChildAt(0));
        assertEquals(2,found.length);
        assertEquals("https://example.org/test",found[0].getURL());
        assertEquals("https://www.example.org",found[1].getURL());
    }
    @Test public void draftsSurviveAppSwitchRecreationAndReconnect() throws Exception {
        SharedPreferences storage=ui.getSharedPreferences("drafts",Context.MODE_PRIVATE);
        SecretKey key=KeyGenerator.getInstance("AES").generateKey();
        ui.drafts=new DraftStore(storage,key);
        ui.terminal(pane,"before");
        String text="unfinished message\nwith another line";
        ui.composer.setText(text);
        ui.onPause();
        assertEquals(1,storage.getAll().size());
        assertFalse(storage.getAll().toString().contains("unfinished message"));
        ui.connectionLost("offline");
        ui.cancelLogin();
        ui.terminal(pane,"after reconnect");
        assertEquals(text,ui.composer.getText().toString());
        MainActivity reopened=Robolectric.buildActivity(MainActivity.class).create().get();
        reopened.drafts=new DraftStore(storage,key);
        reopened.address=ui.address;
        reopened.workspace=ui.workspace;
        reopened.terminal(pane,"after restart");
        assertEquals(text,reopened.composer.getText().toString());
        reopened.acknowledgeDraft(reopened.draftId,text);
        assertEquals("",reopened.composer.getText().toString());
        assertTrue(storage.getAll().isEmpty());
        reopened.io.shutdownNow();
    }
    @Test public void draftsFollowTheOccupantAndKeepEditsDuringSend() throws Exception {
        ui.drafts=new DraftStore(ui.getSharedPreferences("drafts",Context.MODE_PRIVATE),
            KeyGenerator.getInstance("AES").generateKey());
        ui.terminal(pane,"original");
        ui.composer.setText("first draft");
        String id=ui.draftId;
        JSONObject replacement=new JSONObject(pane.toString()).put("session","someone-else");
        ui.bindDraft(replacement);
        assertEquals("",ui.composer.getText().toString());
        ui.bindDraft(pane);
        assertEquals("first draft",ui.composer.getText().toString());
        ui.composer.setText("newer text");
        ui.acknowledgeDraft(id,"first draft");
        assertEquals("newer text",ui.composer.getText().toString());
        ui.home();
        ui.address="different@host";
        ui.terminal(pane,"other host");
        assertEquals("",ui.composer.getText().toString());
        ui.signOut();
        assertEquals("",ui.drafts.load(id));
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void formattedTableWrapsAndKeepsAlignedColumns(){
        LinearLayout box=ui.box(false);
        RichText.message(ui,box,"Before\n| Name | Cost | Details |\n|:---|---:|:---:|\n"
            +"| **Test** | 2 | `a|b` |\n| x\\|y | 11 | This cell contains enough words to wrap on a phone in portrait mode. |\nAfter");
        box.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(300),View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        box.layout(0,0,box.getMeasuredWidth(),box.getMeasuredHeight());
        LinearLayout panel=(LinearLayout)box.getChildAt(2);
        HorizontalScrollView pan=(HorizontalScrollView)panel.getChildAt(1);
        TableLayout grid=(TableLayout)pan.getChildAt(0);
        assertEquals(3,grid.getChildCount());
        TableRow header=(TableRow)grid.getChildAt(0),first=(TableRow)grid.getChildAt(1),second=(TableRow)grid.getChildAt(2);
        assertEquals("Test",((TextView)first.getChildAt(0)).getText().toString());
        assertEquals("a|b",((TextView)first.getChildAt(2)).getText().toString());
        assertEquals("x|y",((TextView)second.getChildAt(0)).getText().toString());
        assertEquals(header.getChildAt(2).getLeft(),first.getChildAt(2).getLeft());
        assertTrue(((TextView)second.getChildAt(2)).getLineCount()>1);
        assertTrue(grid.getWidth()>pan.getWidth());
        assertEquals("After",((TextView)box.getChildAt(4)).getText().toString());
    }
    @Test public void codeFencesStayLiteralAndOuterPipesAreOptional(){
        String table="Name | Value\n--- | ---\nfirst | 123";
        assertEquals(2,MarkdownTable.parse(table.split("\n"),0).rows.size());
        assertNull(MarkdownTable.parse(new String[]{"A | B","--- | word"},0));
        LinearLayout box=ui.box(false);
        RichText.message(ui,box,"```text\n"+table+"\n```");
        LinearLayout panel=(LinearLayout)box.getChildAt(1);
        TextView literal=(TextView)((HorizontalScrollView)panel.getChildAt(1)).getChildAt(0);
        assertEquals(table,literal.getText().toString());
    }
    private TextView findLabel(View view,String text){
        if(view instanceof TextView && text.contentEquals(((TextView)view).getText()))return (TextView)view;
        if(view instanceof ViewGroup){
            ViewGroup box=(ViewGroup)view;
            for(int i=0;i<box.getChildCount();i++){
                TextView match=findLabel(box.getChildAt(i),text);
                if(match!=null)return match;
            }
        }
        return null;
    }
    @Test public void tabAndSessionCardsUseTheSameTitleAndSmallerSubtitle() throws Exception {
        pane.put("name","Decoder design").put("chat","Decoder design");
        JSONObject tab=ui.obj("name","MLIR","label","MLIR","panes",new JSONArray().put(pane));
        ui.tabs=new JSONArray().put(tab);
        ui.home();
        float primary=findLabel(ui.list,"MLIR").getTextSize();
        float secondary=findLabel(ui.list,"Decoder design").getTextSize();
        assertTrue(primary>secondary);
        JSONObject row=ui.obj("agent","codex","id","abc","tabName","MLIR","name","Decoder design",
            "chat","Decoder design","status","Idle","short","001","kind","main");
        ui.rows=new JSONArray().put(row);
        ui.tree();
        assertEquals(primary,findLabel(ui.list,"MLIR").getTextSize(),0f);
        assertEquals(secondary,findLabel(ui.list,"Decoder design").getTextSize(),0f);
        ui.query="decoder";ui.drawTree();
        assertNotNull(findLabel(ui.list,"MLIR"));
        ui.query="review";ui.drawTree();
        assertNull(findLabel(ui.list,"MLIR"));
        ui.refreshSessionTabs(ui.obj("live",ui.obj("codex:abc",ui.obj("tabName","Review","status","working"),
            "claude:abc",ui.obj("tabName","Wrong tab","status","idle"))));
        assertNotNull(findLabel(ui.list,"Review"));
        assertNotNull(findLabel(ui.list,"● working"));
        ui.query="";
        ui.refreshSessionTabs(ui.obj("live",new JSONObject()));
        assertEquals(primary,findLabel(ui.list,"Decoder design").getTextSize(),0f);
        assertNull(findLabel(ui.list,"Review"));
        assertNotNull(findLabel(ui.list,"● closed"));
    }
    @Test public void emptyAndRepeatedNamesDoNotTakeExtraSpace() throws Exception {
        JSONObject tab=ui.obj("label","","name","Tab 3");
        assertEquals("Tab 3",MainActivity.tabTitle(tab,pane));
        pane.put("name","Compiler").put("chat","compiler");
        assertEquals("Compiler",MainActivity.tabTitle(tab,pane));
        LinearLayout item=ui.box(false);
        ui.subtitle(item,"Compiler",pane);
        assertEquals(0,item.getChildCount());
        pane.put("name","opwidth").put("chat","Operand widths");
        ui.subtitle(item,"MLIR",pane);
        assertNotNull(findLabel(item,"opwidth  ·  Operand widths"));
    }
    @Test public void restoreReaderOnlyForSameOccupant() throws Exception {
        ui.tree();
        ui.terminal(pane,"old");
        ui.reader.select("history");
        ui.composer.setText("private draft");
        ui.saveLocation();
        JSONObject saved=new JSONObject(ui.prefs.getString("location/"+ui.address,""));
        assertFalse(saved.toString().contains("private draft"));
        ui.login("",false);
        JSONArray fresh=new JSONArray().put(ui.obj("name","new","panes",new JSONArray().put(pane)));
        ui.restorePane(saved,fresh);
        assertEquals("terminal",ui.current);
        assertEquals("new",ui.terminalName);
        assertEquals("history",ui.reader.requested);
        assertEquals("tree",ui.lastPage);
        for(String field:new String[]{"id","terminal","agent","session","workspace"}){
            String old=pane.getString(field);
            pane.put(field,"replacement");
            ui.restorePane(saved,fresh);
            assertEquals("tabs",ui.current);
            pane.put(field,old);
        }
        ui.restorePane(saved,new JSONArray());
        assertEquals("tabs",ui.current);
    }
    @Test public void treeFiltersSurviveLogin(){
        ui.query="hier";ui.ancestors=true;ui.folder="/project";ui.tree();
        ui.login("",false);
        ui.query="";ui.ancestors=false;ui.folder="";
        ui.restoreLocation();
        assertEquals("tree",ui.current);
        assertEquals("hier",ui.query);
        assertTrue(ui.ancestors);
        assertEquals("/project",ui.folder);
    }
    @Test public void savedScrollAppliesAfterContentIsMeasured(){
        ui.terminal(pane,"reader");
        SessionReader reader=ui.reader;
        reader.restore("history",75);
        reader.display(ui.obj("text",String.join("\n",java.util.Collections.nCopies(100,"line"))),"history");
        ScrollView sc=reader.scroll;
        sc.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                   View.MeasureSpec.makeMeasureSpec(200,View.MeasureSpec.EXACTLY));
        sc.layout(0,0,320,200);
        sc.getViewTreeObserver().dispatchOnPreDraw();
        assertEquals(75,sc.getScrollY());
    }
    @Test public void reconnectRequiresSuccessfulDeviceLoginAndHostPin(){
        ui.prefs.edit().putString("address",ui.address).putString("autoAddress",ui.address).apply();
        assertFalse(ui.canReconnect(ui.address));
        ui.prefs.edit().putString("key/"+ui.address,"pin").apply();
        assertTrue(ui.canReconnect(ui.address));
        assertFalse(ui.canReconnect("someone@machine"));
        MainActivity reopened=Robolectric.buildActivity(MainActivity.class).create().get();
        assertNotNull(reopened.reconnect);
        reopened.io.shutdownNow();
        ui.connectionLost("offline");
        assertNotNull(ui.reconnect);
        ui.signOut();
        assertNull(ui.reconnect);
        assertFalse(ui.canReconnect(ui.address));
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void statsChartSelectionAndEmptyFiltersAtPhoneWidth(){
        ui.showStats(-1);
        StatsPage stats=ui.stats;
        JSONArray days=new JSONArray();
        java.time.LocalDate end=java.time.LocalDate.parse("2026-12-26");
        for(int i=89;i>=0;i--)
            days.put(ui.obj("date",end.minusDays(i).toString(),"messages",i==0?6:0));
        stats.report=ui.obj("days",days,"start","2026-12-20","end",end.toString(),"totals",ui.obj("messages",6),
            "previous",ui.obj(),"branches",new JSONArray(),"projects",new JSONArray(),
            "hours",ui.obj("claude",new JSONArray(),"codex",new JSONArray()),
            "agents",ui.obj("claude",ui.obj(),"codex",ui.obj()));
        stats.draw();
        LinearLayout cards=(LinearLayout)stats.body.getChildAt(1);
        cards.getChildAt(2).performClick();
        assertEquals(1,stats.metric);
        for(int i=0;i<4;i++){
            stats.period=i;
            stats.draw();
            ui.page.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(320),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ui.dp(680),View.MeasureSpec.EXACTLY));
            ui.page.layout(0,0,ui.dp(320),ui.dp(680));
            assertEquals(ui.dp(320),ui.viewport.getWidth());
        }
        stats.metric=0;stats.period=1;
        TextView focus=new TextView(ui);
        StatsPage.Chart bars=stats.new Chart(days,false,focus);
        assertEquals(7,bars.count);
        bars.select(6);
        assertTrue(focus.getText().toString().contains("Dec 26"));
        assertTrue(focus.getText().toString().endsWith("6"));
        StatsPage.Chart calendar=stats.new Chart(days,true,focus);
        calendar.other=bars;
        calendar.select(0);
        assertEquals(-1,bars.selected);
        assertEquals(90,calendar.count);
        ui.onBackPressed();
        assertEquals("tabs",ui.current);
    }
}
