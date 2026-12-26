package com.goreecloud.ai.preview;

import com.goreecloud.ai.preview.AccountSync.*;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** The app's part that keeps an account the same, against the real server program. Two made-up phones. */
public final class SyncWithServer {
    static final class Kept implements Memory {
        long after; String epoch = ""; final Map<String, Known> known = new HashMap<>();
        public long after() { return after; } public String epoch() { return epoch; } public Map<String, Known> known() { return known; }
        public void learn(Map<String, Known> changed) { known.putAll(changed); }
        public void read(long after, String epoch) { this.after = after; this.epoch = epoch; }
        public void forget() { known.clear(); after = 0; epoch = ""; }
    }
    static final class Device implements Phone {
        final Map<String, String> things = new TreeMap<>(); final Map<String, byte[]> files = new HashMap<>();
        void set(String key, String text, String sha) { Map<String, Object> value = new LinkedHashMap<>(); value.put("text", text); if (sha != null) value.put("sha", sha); things.put(key, Json.write(value)); }
        public Snapshot now() { Snapshot all = new Snapshot(); things.forEach((key, value) -> all.add(new Thing(key.split("/")[0], key.split("/")[1], value))); return all; }
        public Thing put(String kind, String id, Map<String, Object> value) { things.put(kind + "/" + id, Json.write(value)); return new Thing(kind, id, Json.write(value)); }
        public void remove(String kind, String id) { things.remove(kind + "/" + id); }
        public Map<String, Object> join(String kind, String id, Map<String, Object> here, Map<String, Object> there) { Map<String, Object> both = new LinkedHashMap<>(there); both.put("text", there.get("text") + " + " + here.get("text")); return both; }
        public List<String> files(String kind, Map<String, Object> value) { Object sha = value.get("sha"); return sha == null ? Collections.emptyList() : Collections.singletonList((String) sha); }
        public boolean has(String sha) { return files.containsKey(sha); } public byte[] read(String sha) { return files.get(sha); } public void keep(String sha, byte[] content) { files.put(sha, content); }
    }
    static Server at(String address, String token) {
        return (method, path, body) -> {
            HttpURLConnection line = (HttpURLConnection) URI.create(address + "/v1/account" + path).toURL().openConnection();
            line.setRequestMethod(method); line.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                line.setDoOutput(true); line.setRequestProperty("Content-Type", method.equals("PUT") ? "application/octet-stream" : "application/json");
                line.setFixedLengthStreamingMode(body.length); line.getOutputStream().write(body);
            }
            int code = line.getResponseCode();
            try (InputStream in = code < 400 ? line.getInputStream() : line.getErrorStream()) {
                byte[] all = in.readAllBytes();
                if (code >= 400) throw new Refused(code, Json.text(Json.object(Json.object(new String(all, StandardCharsets.UTF_8)).get("error")), "type"));
                return all;
            }
        };
    }
    static void same(Object want, Object got) { if (!want.equals(got)) throw new AssertionError(want + " but got " + got); }

    public static void main(String[] args) throws IOException {
        Device one = new Device(), two = new Device(), other = new Device();
        AccountSync first = new AccountSync(one, at(args[0], "mine"), new Kept()), second = new AccountSync(two, at(args[0], "mine"), new Kept()), stranger = new AccountSync(other, at(args[0], "theirs"), new Kept());
        byte[] photo = new byte[3_000_000]; new Random(7).nextBytes(photo); String sha = AccountSync.hex(photo); one.files.put(sha, photo);
        for (int i = 0; i < 700; i++) one.set("message/m" + i, "No. " + i + " größer 😀 \" \\ \n\t end " + "x".repeat(i * 20), null);
        one.set("file/photo", "Photo", sha);
        same(Result.DONE, first.run(false)); same(Result.DONE, second.run(false)); same(one.things, two.things); same(true, Arrays.equals(photo, two.files.get(sha)));
        one.set("message/m1", "A", null); two.set("message/m1", "B", null); two.things.remove("message/m2");
        same(Result.DONE, first.run(false)); same(Result.DONE, second.run(false)); same(Result.DONE, first.run(false)); same(one.things, two.things);
        same("A + B", Json.text(Json.object(one.things.get("message/m1")), "text")); same(false, one.things.containsKey("message/m2"));
        for (int i = 0; i < 6; i++) one.set("document/d" + i, "y".repeat(900_000) + i, null);
        same(Result.DONE, first.run(false)); same(Result.DONE, second.run(false)); same(one.things, two.things);
        same(Result.DONE, stranger.run(false)); same(0, other.things.size());
        same(Result.SIGN_IN, new AccountSync(one, at(args[0], "wrong"), new Kept()).run(false));
        one.set("message/m3", "Changed", null);
        same(Result.NOT_ALLOWED, new AccountSync(one, at(args[0], "reader"), new Kept()).run(false));
        System.out.println("SYNC_OK");
    }
}
