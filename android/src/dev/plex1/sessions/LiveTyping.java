package dev.plex1.sessions;

import android.graphics.Typeface;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;
import org.json.JSONArray;
import static dev.plex1.sessions.Ui.*;

/** A temporary keyboard for the foreground program. Never uses the draft as a key buffer. */
final class LiveTyping {
    private final MainActivity ui;
    private final LinearLayout tools,compose,row;
    private final TextView ctrl;
    final Keyboard keyboard;
    private final ArrayDeque<String> pending=new ArrayDeque<>();
    private final Runnable flush=this::pump;
    private String previous;
    private int generation;
    private boolean armed,writing,finishing;
    boolean enabled;

    LiveTyping(MainActivity ui,LinearLayout tools,LinearLayout compose){
        this.ui=ui;this.tools=tools;this.compose=compose;
        TextView type=ui.button("Type",AMBER,CARD,this::start);
        type.setContentDescription("Type live in this terminal");
        compose.addView(type);ui.gap(compose,5);
        row=ui.box(true);ui.pad(row,8,5);
        keyboard=new Keyboard();
        row.addView(keyboard,ui.flex());ui.gap(row,5);
        row.addView(ui.button("/",TEXT,CARD,()->key("/")));ui.gap(row,5);
        ctrl=ui.button("Ctrl",BLUE,CARD,()->setCtrl(!armed));
        row.addView(ctrl);ui.gap(row,5);
        row.addView(ui.button("Done",BG,AMBER,this::done));
        row.setVisibility(View.GONE);ui.page.addView(row);
    }

    void start(){
        if(enabled || !ui.pane.has("id") || ui.draftId==null || ui.voice.recording())return;
        if(ui.busy){ui.toast("Wait for the current action to finish.");return;}
        ui.saveDraft();
        previous=ui.reader.requested;
        enabled=true;
        tools.setVisibility(View.GONE);compose.setVisibility(View.GONE);
        row.setVisibility(View.VISIBLE);
        keyboard.setText("●  Live typing");
        ui.reader.select("live");ui.reader.jump();
        keyboard.requestFocus();
        keyboard.post(this::showKeyboard);
        ui.handler.removeCallbacks(ui.tick);
        if(ui.active)ui.handler.postDelayed(ui.tick,350);
    }

    private void showKeyboard(){
        if(!enabled || finishing)return;
        keyboard.requestFocus();
        ((InputMethodManager)ui.getSystemService(MainActivity.INPUT_METHOD_SERVICE))
            .showSoftInput(keyboard,InputMethodManager.SHOW_IMPLICIT);
    }

    void cancel(){
        if(!enabled)return;
        generation++;enabled=false;finishing=false;writing=false;setCtrl(false);
        pending.clear();ui.handler.removeCallbacks(flush);
        keyboard.reset();
        ui.hideKeyboard();keyboard.clearFocus();
        row.setVisibility(View.GONE);
        tools.setVisibility(View.VISIBLE);compose.setVisibility(View.VISIBLE);
    }

    void done(){
        if(!enabled)return;
        finishing=true;
        if(writing || !pending.isEmpty()){
            keyboard.setText("Finishing…");pump();return;
        }
        cancel();
        ui.reader.select(previous);
    }

    private void setCtrl(boolean value){
        armed=value;
        ctrl.setTextColor(armed?BG:BLUE);
        ctrl.setBackground(ui.bg(armed?BLUE:CARD,12,0));
        ctrl.setSelected(armed);
    }

    void key(String name){
        if(!enabled || finishing)return;
        keyboard.reset();
        enqueue(name);
    }

    private void enqueue(String name){
        if(!enabled || finishing)return;
        if(armed){
            setCtrl(false);
            if(!name.matches("[A-Za-z]")){ui.toast("Ctrl needs a letter");return;}
            name="ctrl-"+name.toLowerCase(Locale.ROOT);
        }
        if(pending.size()>=1024){
            cancel();ui.toast("Typing stopped. Check the terminal before continuing.");return;
        }
        pending.add(name);
        // Coalesce events produced together by one keyboard action.
        if(!writing && pending.size()==1)ui.handler.postDelayed(flush,12);
    }

    private void pump(){
        ui.handler.removeCallbacks(flush);
        if(!enabled || writing || pending.isEmpty())return;
        if(ui.connection==null){cancel();return;}
        // Keep keys cancellable until the SSH channel is free and any read
        // that could report a changed occupant has been handled.
        if(ui.busy || ui.polling){ui.handler.postDelayed(flush,25);return;}
        JSONArray batch=new JSONArray();
        while(!pending.isEmpty() && batch.length()<96){
            String key=pending.removeFirst();
            batch.put(key);
            if(key.equals("enter"))break; // Recheck the occupant after submission.
        }
        int token=generation;
        writing=true;
        ui.call(ui.terminalRequest("type","keys",batch),result->{
            if(!enabled || token!=generation)return;
            writing=false;
            ui.reader.display(result,"live");ui.reader.jump();
            if(finishing && pending.isEmpty())done();
            else pump();
        });
    }

    /** No local echo. The IME can revise its current composing word, even on soft keyboards. */
    final class Keyboard extends TextView {
        private Keys input;
        Keyboard(){
            super(ui);
            setTextColor(AMBER);setTextSize(14);setTypeface(Typeface.DEFAULT_BOLD);
            setBackground(ui.bg(0xff352a21,12,0));setGravity(Gravity.CENTER);
            setMinHeight(ui.dp(44));setFocusableInTouchMode(true);setSaveEnabled(false);
            setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            setOnClickListener(v->showKeyboard());
        }
        void reset(){if(input!=null)input.word="";}
        @Override public boolean onCheckIsTextEditor(){return true;}
        @Override public InputConnection onCreateInputConnection(EditorInfo info){
            if(!enabled)return null;
            info.inputType=InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD|
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            info.imeOptions=EditorInfo.IME_ACTION_NONE|EditorInfo.IME_FLAG_NO_EXTRACT_UI|
                EditorInfo.IME_FLAG_NO_FULLSCREEN|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
            info.initialSelStart=info.initialSelEnd=0;
            input=new Keys(this);
            return input;
        }
        @Override public boolean onKeyDown(int code,KeyEvent event){
            if(!enabled)return false;
            String special=keyName(code,event.isShiftPressed());
            if(special!=null){key(special);return true;}
            if(event.isCtrlPressed() && code>=KeyEvent.KEYCODE_A && code<=KeyEvent.KEYCODE_Z){
                key("ctrl-"+(char)('a'+code-KeyEvent.KEYCODE_A));return true;
            }
            int cp=event.getUnicodeChar(event.getMetaState() & ~KeyEvent.META_ALT_MASK);
            if(cp>0 && Character.isValidCodePoint(cp) && !Character.isISOControl(cp)){
                if(event.isAltPressed())key("escape");
                key(new String(Character.toChars(cp)));return true;
            }
            return false;
        }
        @Override public boolean onKeyUp(int code,KeyEvent event){
            return enabled && (keyName(code,event.isShiftPressed())!=null || event.isPrintingKey());
        }

        final class Keys extends BaseInputConnection {
            String word="";
            private final int token=generation;
            Keys(View target){super(target,false);}
            boolean current(){return enabled && !finishing && input==this && token==generation;}
            private boolean replace(CharSequence value,boolean composing){
                if(!current())return false;
                String next=value.toString();
                if(!composing && (next.equals("\n") || next.equals("\r"))){key("enter");return true;}
                if(next.length()>1024 || next.codePoints().anyMatch(Character::isISOControl)){
                    ui.toast("Use Paste in the message box for multiline or long input.");
                    return false;
                }
                int common=0;
                while(common<word.length() && common<next.length() &&
                      word.codePointAt(common)==next.codePointAt(common))
                    common+=Character.charCount(word.codePointAt(common));
                for(int i=word.codePointCount(common,word.length());i>0;i--)enqueue("backspace");
                next.substring(common).codePoints().forEach(cp->enqueue(new String(Character.toChars(cp))));
                word=composing && current()?next:"";
                return true;
            }
            @Override public boolean setComposingText(CharSequence text,int cursor){return replace(text,true);}
            @Override public boolean commitText(CharSequence text,int cursor){return replace(text,false);}
            @Override public boolean finishComposingText(){word="";return true;}
            @Override public boolean deleteSurroundingText(int before,int after){
                if(before<0 || before>256)return false;
                // Android counts UTF-16 units here. Send one backspace per code point.
                int start=Math.max(0,word.length()-before);
                int count=word.codePointCount(start,word.length())+Math.max(0,before-word.length());
                return deleteSurroundingTextInCodePoints(count,after);
            }
            @Override public boolean deleteSurroundingTextInCodePoints(int before,int after){
                if(!current() || before<0 || after<0 || before>256 || after>256)return false;
                int removed=Math.min(before,word.codePointCount(0,word.length()));
                word=word.substring(0,word.offsetByCodePoints(word.length(),-removed));
                for(int i=0;i<before;i++)enqueue("backspace");
                for(int i=0;i<after;i++)enqueue("delete");
                return true;
            }
            @Override public boolean performEditorAction(int action){
                if(!current())return false;
                key("enter");return true;
            }
            @Override public boolean sendKeyEvent(KeyEvent event){
                return current() && (event.getAction()==KeyEvent.ACTION_UP ||
                    (event.getAction()==KeyEvent.ACTION_DOWN && onKeyDown(event.getKeyCode(),event)));
            }
        }
    }

    static String keyName(int code,boolean shift){
        switch(code){
            case KeyEvent.KEYCODE_ENTER:case KeyEvent.KEYCODE_NUMPAD_ENTER:return "enter";
            case KeyEvent.KEYCODE_ESCAPE:return "escape";
            case KeyEvent.KEYCODE_DEL:return "backspace";
            case KeyEvent.KEYCODE_FORWARD_DEL:return "delete";
            case KeyEvent.KEYCODE_TAB:return shift?"shift-tab":"tab";
            case KeyEvent.KEYCODE_DPAD_UP:return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN:return "down";
            case KeyEvent.KEYCODE_DPAD_LEFT:return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT:return "right";
            case KeyEvent.KEYCODE_MOVE_HOME:return "home";
            case KeyEvent.KEYCODE_MOVE_END:return "end";
            case KeyEvent.KEYCODE_PAGE_UP:return "pageup";
            case KeyEvent.KEYCODE_PAGE_DOWN:return "pagedown";
            case KeyEvent.KEYCODE_INSERT:return "insert";
            default:return code>=KeyEvent.KEYCODE_F1 && code<=KeyEvent.KEYCODE_F12?
                "f"+(code-KeyEvent.KEYCODE_F1+1):null;
        }
    }
}
