package dev.plex1.sessions;

import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import org.json.JSONArray;
import static dev.plex1.sessions.Ui.*;

/** Editable remote path with a searchable dropdown. Paths always come from the SSH host. */
final class DirectoryField extends LinearLayout {
    final AutoCompleteTextView input;
    final Paths paths;

    DirectoryField(Ui ui,String hint,String initial,JSONArray choices){
        super(ui);
        setId(View.generateViewId());
        setOrientation(HORIZONTAL);setGravity(Gravity.CENTER_VERTICAL);
        setBackground(ui.bg(DARK,12,LINE));
        input=new AutoCompleteTextView(ui);
        input.setSaveEnabled(false);input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHorizontallyScrolling(false);input.setMinLines(1);input.setMaxLines(4);
        input.setTextColor(TEXT);input.setHintTextColor(MUTED);input.setTextSize(15);
        input.setBackground(null);ui.pad(input,12,14);
        input.setHint(hint);input.setSelectAllOnFocus(true);
        input.setText(initial,false);input.setSelection(input.length());
        input.setContentDescription("Working directory");
        paths=new Paths(ui,choices);
        input.setAdapter(paths);input.setThreshold(1);
        input.setDropDownAnchor(getId());
        input.setDropDownBackgroundDrawable(ui.bg(CARD,12,LINE));
        input.setOnItemClickListener((parent,view,index,id)->input.setSelection(input.length()));
        addView(input,ui.flex());
        TextView expand=ui.button("▾",GREEN,DARKGREEN,this::showAll);
        expand.setTextSize(20);ui.pad(expand,0,0);
        expand.setContentDescription("Show previous directories");
        addView(expand,ui.size(ui.dp(48),ui.dp(48)));
    }

    void showAll(){
        input.requestFocus();
        paths.getFilter().filter("",count->{
            if(count>0 && input.isShown() && input.hasFocus())input.showDropDown();
        });
    }

    static final class Paths extends BaseAdapter implements Filterable {
        final Ui ui;
        final List<String> all=new ArrayList<>();
        List<String> visible;
        Paths(Ui ui,JSONArray choices){
            this.ui=ui;
            for(int i=0;i<choices.length();i++)all.add(choices.optString(i));
            visible=all;
        }
        @Override public int getCount(){return visible.size();}
        @Override public String getItem(int i){return visible.get(i);}
        @Override public long getItemId(int i){return i;}
        @Override public View getView(int i,View recycled,ViewGroup parent){
            LinearLayout row=(LinearLayout)recycled;
            if(row==null){
                row=ui.box(false);ui.pad(row,13,10);
                row.addView(ui.clip(ui.label("",15,GREEN,true)));ui.gap(row,4);
                row.addView(ui.label("",13,DIM,false));
            }
            String path=getItem(i);
            String leaf=new File(path).getName();
            ((TextView)row.getChildAt(0)).setText(leaf.isEmpty()?path:leaf);
            ((TextView)row.getChildAt(2)).setText(path);
            return row;
        }
        List<String> matches(CharSequence constraint){
            String query=constraint==null?"":constraint.toString().trim().toLowerCase(Locale.ROOT);
            if(query.isEmpty())return all;
            List<String> result=new ArrayList<>();
            for(String path:all)if(path.toLowerCase(Locale.ROOT).contains(query))result.add(path);
            return result;
        }
        private final Filter filter=new Filter(){
            @Override protected FilterResults performFiltering(CharSequence query){
                List<String> result=matches(query);
                FilterResults data=new FilterResults();
                data.values=result;data.count=result.size();return data;
            }
            @SuppressWarnings("unchecked")
            @Override protected void publishResults(CharSequence query,FilterResults data){
                visible=(List<String>)data.values;
                notifyDataSetChanged();
            }
        };
        @Override public Filter getFilter(){return filter;}
    }
}
