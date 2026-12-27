package dev.plex1.sessions;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.util.*;

/** Read-only per-file grants for preview and share. No access to other app storage. */
public final class SharedFile extends ContentProvider {
    static final String AUTHORITY="dev.plex1.sessions.files";
    private static File root(Context c){return new File(c.getCacheDir(),"session-files");}

    static File create(Context c,String name) throws IOException {
        if(name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/")
                || name.contains("\\") || name.matches("(?s).*\\p{Cntrl}.*"))
            throw new IOException("Invalid file name.");
        File directory=new File(root(c),UUID.randomUUID().toString());
        if(!directory.mkdirs())throw new IOException("Cannot create temporary folder.");
        return new File(directory,name);
    }
    static void discard(File file){
        if(file==null)return;
        file.delete();
        file.getParentFile().delete();
    }
    static void clean(Context c){
        File[] dirs=root(c).listFiles();
        if(dirs==null)return;
        long cutoff=System.currentTimeMillis()-86400000L;
        for(File dir:dirs){
            if(dir.lastModified()>=cutoff)continue;
            File[] files=dir.listFiles();
            if(files!=null)for(File file:files)file.delete();
            dir.delete();
        }
    }
    static Uri uri(File file){
        return new Uri.Builder().scheme("content").authority(AUTHORITY)
            .appendPath(file.getParentFile().getName()).appendPath(file.getName()).build();
    }
    static File resolve(Context c,Uri uri){
        List<String> parts=uri.getPathSegments();
        if(!AUTHORITY.equals(uri.getAuthority()) || parts.size()!=2 ||
                !parts.get(0).matches("[0-9a-f-]{36}") || parts.get(1).contains("/"))
            throw new IllegalArgumentException("Invalid file link");
        File file=new File(new File(root(c),parts.get(0)),parts.get(1));
        if(!file.isFile())throw new IllegalArgumentException("File expired");
        return file;
    }
    static String mime(String name){
        String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        switch(ext){
            case "md": case "markdown":return "text/markdown";
            case "html": case "htm":return "text/html";
            case "pdf":return "application/pdf";
            case "zip":return "application/zip";
            default:
                String type=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                return type==null?"application/octet-stream":type;
        }
    }
    public boolean onCreate(){return true;}
    public String getType(Uri uri){return mime(resolve(getContext(),uri).getName());}
    public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
        if(!"r".equals(mode))throw new FileNotFoundException("Read only");
        try{return ParcelFileDescriptor.open(resolve(getContext(),uri),ParcelFileDescriptor.MODE_READ_ONLY);}
        catch(IllegalArgumentException e){throw new FileNotFoundException("File expired");}
    }
    public Cursor query(Uri uri,String[] projection,String selection,String[] args,String order){
        File f=resolve(getContext(),uri);
        String[] columns=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
        MatrixCursor result=new MatrixCursor(columns);
        MatrixCursor.RowBuilder row=result.newRow();
        for(String col:columns){
            if(OpenableColumns.DISPLAY_NAME.equals(col))row.add(f.getName());
            else if(OpenableColumns.SIZE.equals(col))row.add(f.length());
            else row.add(null);
        }
        return result;
    }
    public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
    public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
}
