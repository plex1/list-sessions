package dev.plex1.sessions;

import android.content.Context;
import com.jcraft.jsch.ChannelExec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.JSONObject;

/** Each transfer owns one channel. Never buffer an entire archive or replay a request. */
final class FileTransfer {
    interface Progress {void update(long done,long total);}
    volatile boolean cancelled;
    private volatile ChannelExec channel;

    void cancel(){
        cancelled=true;
        ChannelExec current=channel;
        if(current!=null)new Thread(current::disconnect,"Cancel download").start();
    }
    void check() throws InterruptedIOException {
        if(cancelled || Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    File fetch(Context context,Connection connection,JSONObject request,Progress progress) throws Exception {
        check();
        ChannelExec ch=connection.fileChannel();
        channel=ch;
        try{
            InputStream input=ch.getInputStream();
            OutputStream send=ch.getOutputStream();
            check();
            ch.connect(12000);
            check();
            send.write(request.toString().getBytes(StandardCharsets.UTF_8));
            send.write('\n');
            send.flush();
            return receive(context,input,progress);
        }finally{
            channel=null;
            ch.disconnect();
        }
    }

    File receive(Context context,InputStream input,Progress progress) throws Exception {
        DataInputStream stream=new DataInputStream(new BufferedInputStream(input,65536));
        ByteArrayOutputStream header=new ByteArrayOutputStream();
        for(int ch;(ch=stream.read())!='\n';){
            if(ch<0 || header.size()>8192)throw new IOException("Incomplete file header. Update the host helper.");
            header.write(ch);
        }
        JSONObject info=new JSONObject(header.toString("UTF-8"));
        if(info.has("error"))throw new Connection.RemoteError(info.getString("error"));
        long size=info.getLong("size");
        if(size<0 || size>context.getCacheDir().getUsableSpace())throw new IOException("Not enough space on the phone.");
        String name=info.getString("name");
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        File file=SharedFile.create(context,name);
        boolean verified=false;
        try{
            try(OutputStream out=new FileOutputStream(file)){
                byte[] buf=new byte[65536];
                long done=0;
                progress.update(0,size);
                while(done<size){
                    check();
                    int count=stream.read(buf,0,(int)Math.min(size-done,buf.length));
                    if(count<0)throw new EOFException("Transfer interrupted.");
                    sha.update(buf,0,count);
                    out.write(buf,0,count);
                    done+=count;
                    progress.update(done,size);
                }
            }
            check();
            byte[] expected=new byte[32];
            stream.readFully(expected);
            if(!MessageDigest.isEqual(expected,sha.digest()))throw new IOException("File changed during transfer. Try again.");
            verified=true;
            return file;
        }finally{
            if(!verified)SharedFile.discard(file);
        }
    }
}
