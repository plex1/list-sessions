package dev.plex1.sessions;

import android.graphics.Typeface;
import android.net.Uri;
import android.text.*;
import android.text.method.LinkMovementMethod;
import android.text.style.*;
import android.view.*;
import android.widget.*;
import java.util.regex.*;
import static dev.plex1.sessions.Ui.*;

/** Selectable native text. Never evaluate session output as HTML or terminal commands. */
final class RichText {
    private static final Pattern INLINE=Pattern.compile("`([^`\\n]+)`|\\*\\*([^*\\n]+)\\*\\*|\\[([^\\]\\n]+)\\]\\(((?:[^()\\n]++|\\([^()\\n]*\\))++)\\)"
        +"|(?<!\\\\)(?:\\\\\\((.+?)\\\\\\)|\\\\\\[(.+?)\\\\\\]|\\$\\$(.+?)\\$\\$"
        +"|(?<!\\$)\\$(?![\\s$])([^$\\n]+?)(?<![\\s\\\\])\\$(?![\\d$]))");
    private static final Pattern ENVIRONMENT=Pattern.compile("^\\\\begin\\{((?:align|aligned|equation|gather|multline|[bpvV]?matrix|cases)\\*?)\\}");
    private static final Pattern WEB=Pattern.compile("(?i)\\b(?:https?://|www\\.)[^\\s<>\\\"`]+");
    private static final Pattern HEADING=Pattern.compile("^(#{1,4})\\s+(.+)$");
    private static final Pattern BULLET=Pattern.compile("^(\\s*)([-*+]|\\d+[.)])\\s+(.+)$");
    // Skip inline code and leave web URLs to the normal, user-initiated link handler.
    private static final Pattern IMAGE=Pattern.compile("\\x60[^\\x60]*\\x60|(?<!\\\\)!\\[([^\\]]*)\\]\\("
        +"(?!\\s*<?(?:[a-zA-Z][a-zA-Z0-9+.-]*:|//))((?:[^()\\n]++|\\([^()\\n]*\\))++)\\)");
    private static final int FLAGS=Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;

    private static void span(SpannableStringBuilder out, Object style, int start) {
        if(start<out.length()) out.setSpan(style,start,out.length(),FLAGS);
    }
    private static void link(SpannableStringBuilder text,int start,int end,String address){
        if(!WEB.matcher(address).matches())return;
        if(address.regionMatches(true,0,"www.",0,4))address="https://"+address;
        Uri uri=Uri.parse(address);
        if(TextUtils.isEmpty(uri.getHost()) || uri.getUserInfo()!=null || address.contains("\\"))return;
        text.setSpan(new URLSpan(uri.normalizeScheme().toString()),start,end,FLAGS);
    }
    static void show(TextView view,SpannableStringBuilder text){
        // Match after removing terminal escape sequences so styles can change within a URL.
        Matcher urls=WEB.matcher(text);
        while(urls.find()){
            int start=urls.start(),end=urls.end();
            if(text.getSpans(start,end,ClickableSpan.class).length!=0)continue;
            int balance=0;
            for(int i=start;i<end;i++){
                char ch=text.charAt(i);
                if(ch=='(')balance++;
                if(ch==')' && --balance<0){end=i;break;}
            }
            while(end>start && ".,;:!?]}".indexOf(text.charAt(end-1))>=0)end--;
            link(text,start,end,TextUtils.substring(text,start,end));
        }
        view.setLinkTextColor(BLUE);
        Typesetter.Mark[] marks=text.getSpans(0,text.length(),Typesetter.Mark.class);
        if(marks.length==0)view.setText(text);
        else view.setText(text,TextView.BufferType.SPANNABLE);
        if(text.getSpans(0,text.length(),ClickableSpan.class).length>0)
            view.setMovementMethod(LinkMovementMethod.getInstance());
        if(text.getSpans(0,text.length(),FileLink.class).length>0)FileLink.gestures(view);
        if(marks.length>0 && view.getContext() instanceof MainActivity){
            SessionReader reader=((MainActivity)view.getContext()).reader;
            if(reader!=null)for(Typesetter.Mark mark:marks)reader.typesetter.inline(view,mark);
        }
    }
    private static void inline(SpannableStringBuilder out,String line) {
        Matcher m=INLINE.matcher(line);
        int cursor=0;
        while(m.find()) {
            out.append(line,cursor,m.start());
            int from=out.length();
            if(m.group(1)!=null){
                out.append(m.group(1));
                span(out,new TypefaceSpan("monospace"),from);
                span(out,new RelativeSizeSpan(.93f),from);
                span(out,new ForegroundColorSpan(GREEN),from);
                span(out,new BackgroundColorSpan(DARKGREEN),from);
            } else if(m.group(2)!=null) {
                inline(out,m.group(2)); // Bold content may itself be a Markdown link.
                span(out,new StyleSpan(Typeface.BOLD),from);
            } else if(m.group(3)!=null){
                out.append(m.group(3)).append(" (").append(m.group(4)).append(")");
                FileLink file=WEB.matcher(m.group(4)).matches()?null:FileLink.parse(m.group(4));
                if(file!=null)span(out,file,from);
                else link(out,from,out.length(),m.group(4));
            } else {
                out.append(m.group());
                for(int i=5;i<=8;i++)if(m.group(i)!=null)
                    span(out,new Typesetter.Mark(m.group(i)),from);
            }
            cursor=m.end();
        }
        out.append(line,cursor,line.length());
    }
    // Return the closing line, leaving unfinished streamed math untouched.
    static int displayMath(String[] lines,int index,StringBuilder tex){
        String first=lines[index].trim();
        Matcher env=ENVIRONMENT.matcher(first);
        boolean environment=env.find();
        String end=environment?"\\end{"+env.group(1)+"}":
            first.startsWith("\\[")?"\\]":first.startsWith("$$")?"$$":null;
        if(end==null)return -1;
        for(int i=index;i<lines.length && tex.length()<12000;i++){
            String part=i==index && !environment?first.substring(2):lines[i].trim();
            if(part.startsWith("```") || part.startsWith("~~~"))return -1;
            int close=part.indexOf(end);
            if(close>=0){
                if(!part.substring(close+end.length()).trim().isEmpty())return -1;
                tex.append(part,0,environment?close+end.length():close);
                return i;
            }
            tex.append(part).append('\n');
        }
        return -1;
    }
    static void message(Ui ui,LinearLayout box,String text) {
        message(ui,box,text,null);
    }
    static void message(Ui ui,LinearLayout box,String text,SessionReader reader) {
        String[] lines=text.replace("\r\n","\n").split("\n");
        SpannableStringBuilder body=new SpannableStringBuilder();
        int panels=0, cellsLeft=512;
        for(int i=0;i<lines.length;i++){
            String line=lines[i], trim=line.trim();
            boolean fenced=trim.startsWith("```") || trim.startsWith("~~~");
            if(!fenced && panels<24 && (trim.startsWith("\\") || trim.startsWith("$$"))){
                StringBuilder tex=new StringBuilder();
                int end=displayMath(lines,i,tex);
                if(end>=i && !tex.toString().trim().isEmpty()){
                    prose(ui,box,body);
                    body=new SpannableStringBuilder();
                    code(ui,box,"math",tex.toString().trim());
                    panels++;i=end;continue;
                }
            }
            MarkdownTable table=fenced || panels>=24?null:MarkdownTable.parse(lines,i);
            if((fenced || table!=null) && panels++<24){
                prose(ui,box,body);
                body=new SpannableStringBuilder();
                if(table!=null){
                    String raw=TextUtils.join("\n",java.util.Arrays.copyOfRange(lines,i,table.end));
                    // Bound native view counts for large, machine-generated reports.
                    if(table.rows.size()<=cellsLeft/table.rules.size()){
                        cellsLeft-=table.rows.size()*table.rules.size();
                        table(ui,box,table,raw);
                    }else code(ui,box,"table",raw);
                    i=table.end-1;
                    continue;
                }
                String fence=trim.substring(0,3);
                String language=trim.substring(3).trim();
                StringBuilder code=new StringBuilder();
                while(++i<lines.length){
                    if(lines[i].trim().startsWith(fence))break;
                    if(code.length()>0)code.append('\n');
                    code.append(lines[i]);
                }
                code(ui,box,language,code.toString());
                continue;
            }
            if(trim.isEmpty()){
                if(body.length()>0 && body.charAt(body.length()-1)!='\n')body.append('\n');
                continue;
            }
            if(reader!=null && line.contains("![")){
                Matcher image=IMAGE.matcher(line);
                int cursor=0;
                while(panels<24 && image.find()){
                    if(image.group(1)==null)continue;
                    String before=line.substring(cursor,image.start()).trim();
                    if(!before.isEmpty()){
                        if(body.length()>0)body.append('\n');
                        inline(body,before);
                    }
                    prose(ui,box,body);
                    body=new SpannableStringBuilder();
                    box.addView(new ChatImage(reader,image.group(1),image.group(2)),ui.size(-1,-2));
                    cursor=image.end();
                    panels++;
                }
                if(cursor>0){
                    line=line.substring(cursor).trim();
                    if(line.isEmpty())continue;
                }
            }
            Matcher title=HEADING.matcher(line),bullet=BULLET.matcher(line);
            boolean heading=title.matches(),list=bullet.matches(),quote=line.startsWith("> ");
            // Transcript newlines are intentional. There are no desktop soft wraps here.
            if(body.length()>0)body.append('\n');
            int from=body.length();
            if(heading){
                inline(body,title.group(2));
                span(body,new StyleSpan(Typeface.BOLD),from);
                span(body,new RelativeSizeSpan(title.group(1).length()<3?1.19f:1.07f),from);
            } else if(list){
                String mark=bullet.group(2);
                body.append(mark.length()==1?"•  ":mark+"  ");
                span(body,new ForegroundColorSpan(GREEN),from);
                inline(body,bullet.group(3));
                int indent=ui.dp(Math.min(32,bullet.group(1).length()*6));
                span(body,new LeadingMarginSpan.Standard(indent,indent+ui.dp(18)),from);
            } else if(quote) {
                inline(body,line.substring(2));
                span(body,new ForegroundColorSpan(DIM),from);
                span(body,new QuoteSpan(BLUE,ui.dp(2),ui.dp(10)),from);
            } else inline(body,line);
        }
        prose(ui,box,body);
    }
    private static void prose(Ui ui,LinearLayout box,SpannableStringBuilder body) {
        if(body.length()==0)return;
        if(body.charAt(body.length()-1)=='\n')body.delete(body.length()-1,body.length());
        TextView v=ui.label("",16,TEXT,false);
        v.setTextIsSelectable(true);
        v.setLineSpacing(ui.dp(4),1);
        v.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        show(v,body);
        box.addView(v,ui.size(-1,-2));
    }
    private static LinearLayout panel(Ui ui,LinearLayout box,String language,String text) {
        ui.gap(box,10);
        LinearLayout panel=ui.box(false);
        panel.setBackground(ui.bg(DARK,12,LINE));
        LinearLayout bar=ui.box(true);
        ui.pad(bar,12,1);
        bar.addView(ui.clip(ui.small(language.isEmpty()?"CODE":language.toUpperCase(java.util.Locale.ROOT))),ui.flex());
        bar.addView(ui.button("Copy",GREEN,DARK,()->ui.copy(text)));
        panel.addView(bar);
        box.addView(panel,ui.size(-1,-2));ui.gap(box,10);
        return panel;
    }
    private static void table(Ui ui,LinearLayout box,MarkdownTable table,String raw){
        LinearLayout panel=panel(ui,box,"Table",raw);
        HorizontalScrollView pan=new HorizontalScrollView(ui);
        pan.setFillViewport(true);pan.setScrollbarFadingEnabled(false);
        TableLayout grid=new TableLayout(ui);
        grid.setStretchAllColumns(true);
        grid.setBackgroundColor(LINE);
        for(int r=0;r<table.rows.size();r++){
            TableRow row=new TableRow(ui);
            row.setBackgroundColor(r==0?DARKGREEN:r%2==1?DARK:CARD);
            for(int c=0;c<table.rules.size();c++){
                String rule=table.rules.get(c);
                int align=!rule.endsWith(":")?Gravity.START:rule.startsWith(":")?Gravity.CENTER_HORIZONTAL:Gravity.END;
                TextView cell=ui.label("",14,r==0?GREEN:TEXT,r==0);
                cell.setGravity(Gravity.TOP|align);
                cell.setMaxWidth(ui.dp(224));cell.setMinWidth(ui.dp(48));
                ui.pad(cell,11,10);cell.setLineSpacing(ui.dp(2),1);
                cell.setTextIsSelectable(true);
                if(r==0)cell.setAccessibilityHeading(true);
                SpannableStringBuilder value=new SpannableStringBuilder();
                if(c<table.rows.get(r).size())inline(value,table.rows.get(r).get(c));
                show(cell,value);
                row.addView(cell,new TableRow.LayoutParams(-2,-2));
            }
            TableLayout.LayoutParams params=new TableLayout.LayoutParams(-1,-2);
            params.bottomMargin=ui.dp(1);
            grid.addView(row,params);
        }
        pan.addView(grid);panel.addView(pan,ui.size(-1,-2));
    }
    private static void code(Ui ui,LinearLayout box,String language,String text) {
        LinearLayout panel=panel(ui,box,language,text);
        TextView v=ui.label("",14,TEXT,false);
        v.setTypeface(Typeface.MONOSPACE);v.setTextIsSelectable(true);v.setLineSpacing(ui.dp(2),1);
        v.setPadding(ui.dp(12),0,ui.dp(12),ui.dp(14));
        SpannableStringBuilder src=new SpannableStringBuilder(text);
        if(language.equals("diff") || language.equals("patch")){
            Matcher m=Pattern.compile("(?m)^[+\\-@].+$").matcher(text);
            while(m.find())src.setSpan(new ForegroundColorSpan(text.charAt(m.start())=='+'?GREEN:
                text.charAt(m.start())=='-'?RED:BLUE),m.start(),m.end(),FLAGS);
        }
        show(v,src);
        HorizontalScrollView pan=new HorizontalScrollView(ui);
        pan.setHorizontalFadingEdgeEnabled(true);
        pan.setFadingEdgeLength(ui.dp(18));
        pan.setScrollbarFadingEnabled(false);
        pan.addView(v);panel.addView(pan);
        String kind=language.toLowerCase(java.util.Locale.ROOT);
        if((kind.equals("mermaid") || kind.equals("math") || kind.equals("tex") || kind.equals("latex"))
                && ui instanceof MainActivity){
            SessionReader reader=((MainActivity)ui).reader;
            if(reader!=null)reader.typesetter.block(panel,pan,kind,text);
        }
    }
}
