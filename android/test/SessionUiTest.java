package dev.plex1.sessions;

import android.view.*;
import android.widget.*;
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
    @After public void close(){ui.io.shutdownNow();}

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
}
