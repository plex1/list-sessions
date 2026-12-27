package dev.plex1.sessions;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import com.jcraft.jsch.*;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;

/** One SSH session. Each request has a single response. Never replay input on failure. */
final class Connection {
    private static final String HELPER = "exec \"$HOME/.local/bin/list-sessions-mobile\"";
    private volatile Session ssh;
    private BufferedReader input;
    private BufferedWriter output;
    private volatile boolean closed;

    static final class Pin extends Exception {
        final String actual;
        Pin(String actual) { super("Verify the server key"); this.actual = actual; }
    }
    static final class RemoteError extends Exception {
        RemoteError(String message) { super(message); }
    }
    static final class Keys implements HostKeyRepository {
        String actual, wanted;
        Keys(String pin) { wanted = pin; }
        public int check(String host, byte[] key) {
            try {
                actual = "SHA256:" + Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(key),
                        Base64.NO_PADDING | Base64.NO_WRAP);
                return actual.equals(wanted) ? OK : CHANGED;
            } catch (Exception e) { return CHANGED; }
        }
        public void add(HostKey k, UserInfo u) {}
        public void remove(String h, String t) {}
        public void remove(String h, String t, byte[] k) {}
        public String getKnownHostsRepositoryID() { return "Sessions"; }
        public HostKey[] getHostKey() { return new HostKey[0]; }
        public HostKey[] getHostKey(String h, String t) { return getHostKey(); }
    }

    /** JSch Identity adapter. Only the public key goes to the clipboard. */
    static final class DeviceKey implements com.jcraft.jsch.Identity {
        private static final String ALIAS = "sessions-device-v1";
        private final PrivateKey privateKey;
        private final byte[] blob;
        DeviceKey() throws Exception {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (!store.containsAlias(ALIAS)) {
                KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
                gen.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(3072).setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build());
                gen.generateKeyPair();
            }
            privateKey = (PrivateKey) store.getKey(ALIAS, null);
            RSAPublicKey key = (RSAPublicKey) store.getCertificate(ALIAS).getPublicKey();
            blob = pack("ssh-rsa".getBytes(StandardCharsets.US_ASCII),
                    key.getPublicExponent().toByteArray(), key.getModulus().toByteArray());
        }
        private static byte[] pack(byte[]... fields) throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            for (byte[] field: fields) { out.writeInt(field.length); out.write(field); }
            return bytes.toByteArray();
        }
        String publicLine() { return "ssh-rsa " + Base64.encodeToString(blob, Base64.NO_WRAP) + " sessions-android"; }
        public String getName() { return ALIAS; }
        public String getAlgName() { return "ssh-rsa"; }
        public boolean setPassphrase(byte[] data) { return false; }
        public byte[] getPublicKeyBlob() { return blob; }
        public boolean isEncrypted() { return false; }
        public void clear() {}
        public byte[] getSignature(byte[] data) { return null; }
        public byte[] getSignature(byte[] data, String algo) {
            if (!"rsa-sha2-512".equals(algo) && !"rsa-sha2-256".equals(algo)) return null;
            try {
                Signature sig = Signature.getInstance(algo.endsWith("512") ? "SHA512withRSA" : "SHA256withRSA");
                sig.initSign(privateKey);
                sig.update(data);
                return pack(algo.getBytes(StandardCharsets.US_ASCII), sig.sign());
            } catch (Exception e) { return null; }
        }
    }

    void open(String host, int port, String user, String password, String pin) throws Exception {
        JSch client = new JSch();
        Keys keys = new Keys(pin);
        client.setHostKeyRepository(keys);
        boolean device = password.isEmpty();
        if (device) client.addIdentity(new DeviceKey(), null);
        ssh = client.getSession(user, host, port);
        ssh.setConfig("StrictHostKeyChecking", "yes");
        ssh.setConfig("server_host_key", "ecdsa-sha2-nistp256,rsa-sha2-512,rsa-sha2-256");
        ssh.setConfig("kex", "ecdh-sha2-nistp256,diffie-hellman-group14-sha256");
        ssh.setConfig("PreferredAuthentications", device ? "publickey" : "password");
        ssh.setConfig("PubkeyAcceptedAlgorithms", "rsa-sha2-512,rsa-sha2-256");
        if (!device) ssh.setPassword(password);
        try {
            if (closed) throw new IOException("Disconnected");
            ssh.connect(15000);
        } catch (Exception ex) {
            if (keys.actual != null && !keys.actual.equals(pin)) {
                if (pin.isEmpty()) throw new Pin(keys.actual);
                throw new IOException("SSH host key changed. Verify it on the computer before clearing the saved key.");
            }
            throw ex;
        }
        if (closed) { ssh.disconnect(); throw new IOException("Disconnected"); }
        ssh.setServerAliveInterval(15000);
        ssh.setServerAliveCountMax(3);
        ChannelExec channel = (ChannelExec) ssh.openChannel("exec");
        channel.setCommand(HELPER);
        input = new BufferedReader(new InputStreamReader(channel.getInputStream(), StandardCharsets.UTF_8));
        output = new BufferedWriter(new OutputStreamWriter(channel.getOutputStream(), StandardCharsets.UTF_8));
        channel.connect(12000);
    }

    JSONObject request(JSONObject q) throws Exception {
        output.write(q.toString());
        output.newLine();
        output.flush();
        return response(input);
    }

    ChannelExec fileChannel() throws JSchException {
        ChannelExec channel=(ChannelExec)ssh.openChannel("exec");
        channel.setCommand(HELPER+" --download");
        return channel;
    }

    // Keep image and audio transfers off the control channel and its polling deadline.
    JSONObject independentRequest(JSONObject q) throws Exception {
        ChannelExec channel = (ChannelExec) ssh.openChannel("exec");
        try {
            channel.setCommand(HELPER);
            BufferedReader reply = new BufferedReader(new InputStreamReader(channel.getInputStream(), StandardCharsets.UTF_8));
            OutputStream upload = channel.getOutputStream();
            channel.connect(12000);
            upload.write(q.toString().getBytes(StandardCharsets.UTF_8));
            upload.write('\n');
            upload.flush();
            return response(reply);
        } finally {
            channel.disconnect();
        }
    }

    private static JSONObject response(BufferedReader input) throws Exception {
        String line = input.readLine();
        if (line == null) throw new IOException("Helper disconnected. Check ~/.local/bin/list-sessions-mobile and Herdr.");
        JSONObject reply = new JSONObject(line);
        if (reply.has("error")) throw new RemoteError(reply.getString("error"));
        return reply.getJSONObject("result");
    }

    void close() {
        closed = true;
        if (ssh != null) ssh.disconnect();
    }
}
