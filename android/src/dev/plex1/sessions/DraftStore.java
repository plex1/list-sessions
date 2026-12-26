package dev.plex1.sessions;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Drafts are local to one SSH host, workspace, pane and occupant. */
final class DraftStore {
    private static final String ALIAS="sessions-drafts-v1";
    private final SharedPreferences prefs;
    private final Map<String,String> memory=new HashMap<>();
    private SecretKey key;

    DraftStore(SharedPreferences prefs,SecretKey key){
        this.prefs=prefs;
        this.key=key;
    }
    private SecretKey deviceKey() throws Exception {
        if(key!=null)return key;
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if(store.containsAlias(ALIAS)){
            key=(SecretKey)store.getKey(ALIAS,null);
        }else{
            KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            key=generator.generateKey();
        }
        return key;
    }
    String load(String id){
        if(memory.containsKey(id))return memory.get(id);
        String saved=prefs.getString(id,null);
        if(saved==null)return "";
        try{
            String[] parts=saved.split(":",2);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,deviceKey(),new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));
            cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
            String text=new String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
            memory.put(id,text);
            return text;
        }catch(Exception unavailable){
            return "";
        }
    }
    boolean save(String id,String text){
        if(text.isEmpty()){
            memory.remove(id);
            prefs.edit().remove(id).apply();
            return true;
        }
        if(text.equals(memory.get(id)) && prefs.contains(id))return true;
        memory.put(id,text);
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,deviceKey());
            cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted=cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
            String saved=Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(encrypted,Base64.NO_WRAP);
            prefs.edit().putString(id,saved).apply();
            return true;
        }catch(Exception unavailable){
            // The live app can still restore the text across a network reconnect.
            prefs.edit().remove(id).apply();
            return false;
        }
    }
    void clear(){
        memory.clear();
        prefs.edit().clear().apply();
    }
}
