package dev.plex1.sessions;

import java.util.*;
import java.util.regex.Pattern;

/** A pipe table in a conversation. The end index points at the next prose line. */
final class MarkdownTable {
    private static final Pattern RULE=Pattern.compile(":?-+:?");
    final List<String> rules;
    final List<List<String>> rows=new ArrayList<>();
    final int end;

    private MarkdownTable(String[] lines,int start,List<String> header,List<String> rules){
        this.rules=rules;
        rows.add(header);
        int i=start+2;
        while(i<lines.length && lines[i].contains("|")){
            List<String> row=split(lines[i]);
            if(row.isEmpty() || row.size()>rules.size())break;
            rows.add(row);
            i++;
        }
        end=i;
    }
    static MarkdownTable parse(String[] lines,int start){
        if(start+1>=lines.length || !lines[start].contains("|") || !lines[start+1].contains("|"))return null;
        List<String> rules=split(lines[start+1]);
        if(rules.isEmpty())return null;
        for(String rule:rules)if(!RULE.matcher(rule).matches())return null;
        List<String> header=split(lines[start]);
        return header.size()==rules.size()?new MarkdownTable(lines,start,header,rules):null;
    }
    private static List<String> split(String line){
        line=line.trim();
        List<String> cells=new ArrayList<>();
        StringBuilder cell=new StringBuilder();
        boolean border=line.startsWith("|");
        for(int i=border?1:0;i<line.length();i++){
            char c=line.charAt(i);
            if(c=='\\' && i+1<line.length() && line.charAt(i+1)=='|'){
                cell.append('|'); i++;
            }else if(c=='`'){
                int close=line.indexOf('`',i+1);
                if(close<0)cell.append(c);
                else{
                    cell.append(line.substring(i,close+1).replace("\\|","|"));
                    i=close;
                }
            }else if(c=='|'){
                cells.add(cell.toString().trim());
                cell.setLength(0);
            }else cell.append(c);
        }
        if(cell.length()>0)cells.add(cell.toString().trim());
        return cells;
    }
}
