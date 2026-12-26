package dev.plex1.sessions;

import android.text.*;
import android.text.style.*;
import java.util.regex.*;
import static dev.plex1.sessions.Ui.*;

/** Style a Herdr grid snapshot. The terminal has already applied cursor motion. */
final class TerminalText {
    private static final Pattern ESC=Pattern.compile(
        "\\x1b(?:\\[([0-9;:]*+)([a-zA-Z])|\\][^\\x07\\x1b]*+(?:\\x07|\\x1b\\\\)|\\[[^@-~]*+[@-~]|.)|[\\x00-\\x08\\x0b-\\x1f\\x7f]");
    private static final int[] PALETTE={0xff151922,RED,GREEN,AMBER,BLUE,LILAC,0xff84dfeb,TEXT,
        MUTED,0xffffb1ac,0xffb0ffcb,0xffffd49a,0xffb6d4ff,0xffe0c9ff,0xffbcf7ff,0xffffffff};
    private static int color(int index){
        if(index<0||index>255)return 0;
        if(index<16)return PALETTE[index];
        if(index>=232)return 0xff000000 | ((8+10*(index-232))*0x010101);
        int[] levels={0,95,135,175,215,255};
        int i=index-16;
        return android.graphics.Color.rgb(levels[i/36],levels[i/6%6],levels[i%6]);
    }
    private int fg,bg;
    private boolean bold,dim,inverse,underline,italic;
    private void style(String codes) {
        if(codes.length()>128)return;
        String[] parts=codes.split("[;:]",-1);
        try{
            for(int i=0;i<parts.length;i++){
                int n=parts[i].isEmpty()?0:Integer.parseInt(parts[i]);
                switch(n){
                    case 0:fg=bg=0;bold=dim=inverse=underline=italic=false;break;
                    case 1:bold=true;break;
                    case 2:dim=true;break;
                    case 3:italic=true;break;
                    case 4:underline=true;break;
                    case 7:inverse=true;break;
                    case 22:bold=dim=false;break;
                    case 23:italic=false;break;
                    case 24:underline=false;break;
                    case 27:inverse=false;break;
                    case 39:fg=0;break;
                    case 49:bg=0;break;
                    case 38:case 48:
                        if(++i>=parts.length)return;
                        int value;
                        if(parts[i].equals("5") && i+1<parts.length)value=color(Integer.parseInt(parts[++i]));
                        else if(parts[i].equals("2") && i+3<parts.length){
                            value=0xff000000;
                            for(int j=0;j<3;j++)value|=(Integer.parseInt(parts[++i])&255)<<((2-j)*8);
                        }else return;
                        if(n==38)fg=value;else bg=value;
                        break;
                    default:
                        if(n>=30&&n<=37)fg=color(n-30);
                        if(n>=40&&n<=47)bg=color(n-40);
                        if(n>=90&&n<=97)fg=color(n-82);
                        if(n>=100&&n<=107)bg=color(n-92);
                }
            }
        }catch(NumberFormatException ignored){}
    }
    private void add(SpannableStringBuilder out,String text,int a,int b) {
        if(a>=b)return;
        int start=out.length(),end=start+b-a,flags=Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        out.append(text,a,b);
        int ink=fg!=0?fg:dim?DIM:TEXT,paper=bg!=0?bg:DARK;
        if(inverse){int temp=ink;ink=paper;paper=temp;}
        if(ink!=TEXT)out.setSpan(new ForegroundColorSpan(ink),start,end,flags);
        if(paper!=DARK)out.setSpan(new BackgroundColorSpan(paper),start,end,flags);
        if(bold||italic)out.setSpan(new StyleSpan((bold?1:0)|(italic?2:0)),start,end,flags);
        if(underline)out.setSpan(new UnderlineSpan(),start,end,flags);
    }
    static SpannableStringBuilder render(String text) {
        TerminalText paint=new TerminalText();
        Matcher m=ESC.matcher(text);
        SpannableStringBuilder out=new SpannableStringBuilder();
        int pos=0;
        while(m.find()){
            paint.add(out,text,pos,m.start());
            if("m".equals(m.group(2)))paint.style(m.group(1));
            pos=m.end();
        }
        paint.add(out,text,pos,text.length());
        return out;
    }
}
