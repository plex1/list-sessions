package dev.plex1.sessions;

import android.graphics.Typeface;
import android.text.*;
import android.text.style.*;
import android.view.*;
import android.widget.*;
import java.util.regex.*;
import static dev.plex1.sessions.Ui.*;

/** Selectable native text. Never evaluate session output as HTML or terminal commands. */
final class RichText {
    private static final Pattern INLINE=Pattern.compile("`([^`\\n]+)`|\\*\\*([^*\\n]+)\\*\\*|\\[([^\\]\\n]+)\\]\\(([^)\\n]+)\\)");
    private static final Pattern HEADING=Pattern.compile("^(#{1,4})\\s+(.+)$");
    private static final Pattern BULLET=Pattern.compile("^(\\s*)([-*+]|\\d+[.)])\\s+(.+)$");
    private static final Pattern TABLE_RULE=Pattern.compile("\\s*\\|?\\s*:?-{3,}:?\\s*\\|[| :\\-]+");
    private static final int FLAGS=Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;

    private static void span(SpannableStringBuilder out, Object style, int start) {
        if(start<out.length()) out.setSpan(style,start,out.length(),FLAGS);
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
                out.append(m.group(2));
                span(out,new StyleSpan(Typeface.BOLD),from);
            } else {
                out.append(m.group(3)).append(" (").append(m.group(4)).append(")");
                span(out,new ForegroundColorSpan(BLUE),from);
            }
            cursor=m.end();
        }
        out.append(line,cursor,line.length());
    }
    static void message(Ui ui,LinearLayout box,String text) {
        String[] lines=text.replace("\r\n","\n").split("\n");
        SpannableStringBuilder body=new SpannableStringBuilder();
        int panels=0;
        for(int i=0;i<lines.length;i++){
            String line=lines[i], trim=line.trim();
            boolean table=i+1<lines.length && line.contains("|") && TABLE_RULE.matcher(lines[i+1]).matches();
            if((trim.startsWith("```") || trim.startsWith("~~~") || table) && panels++<24){
                prose(ui,box,body);
                body=new SpannableStringBuilder();
                String fence=table?"":trim.substring(0,3);
                String language=table?"table":trim.substring(3).trim();
                StringBuilder code=new StringBuilder();
                if(table)i--;
                while(++i<lines.length){
                    if(table && !lines[i].contains("|")){i--;break;}
                    if(!table && lines[i].trim().startsWith(fence))break;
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
        v.setText(body);
        box.addView(v,ui.size(-1,-2));
    }
    private static void code(Ui ui,LinearLayout box,String language,String text) {
        ui.gap(box,10);
        LinearLayout panel=ui.box(false);
        panel.setBackground(ui.bg(DARK,12,LINE));
        LinearLayout bar=ui.box(true);
        ui.pad(bar,12,1);
        bar.addView(ui.clip(ui.small(language.isEmpty()?"CODE":language.toUpperCase(java.util.Locale.ROOT))),ui.flex());
        bar.addView(ui.button("Copy",GREEN,DARK,()->ui.copy(text)));
        panel.addView(bar);
        TextView v=ui.label("",14,TEXT,false);
        v.setTypeface(Typeface.MONOSPACE);v.setTextIsSelectable(true);v.setLineSpacing(ui.dp(2),1);
        v.setPadding(ui.dp(12),0,ui.dp(12),ui.dp(14));
        SpannableStringBuilder src=new SpannableStringBuilder(text);
        if(language.equals("diff") || language.equals("patch")){
            Matcher m=Pattern.compile("(?m)^[+\\-@].+$").matcher(text);
            while(m.find())src.setSpan(new ForegroundColorSpan(text.charAt(m.start())=='+'?GREEN:
                text.charAt(m.start())=='-'?RED:BLUE),m.start(),m.end(),FLAGS);
        }
        v.setText(src);
        HorizontalScrollView pan=new HorizontalScrollView(ui);
        pan.setHorizontalFadingEdgeEnabled(true);
        pan.setFadingEdgeLength(ui.dp(18));
        pan.setScrollbarFadingEnabled(false);
        pan.addView(v);panel.addView(pan);box.addView(panel,ui.size(-1,-2));ui.gap(box,10);
    }
}
