package tw.colin.shengjing;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Talks to the Discord app on this PC through the named pipe it opens for games and players. No account, token or SDK. One
 * question, one answer: a Windows pipe opened this way can't be read and written at the same time.
 */
final class DiscordPipe {
    private RandomAccessFile pipe;
    private int nonce;

    boolean open() {
        return pipe != null;
    }

    /** False when Discord isn't running or doesn't answer. */
    boolean connect(String appId) {
        close();
        for (int i = 0; i < 10; i++) {
            try {
                pipe = new RandomAccessFile("\\\\?\\pipe\\discord-ipc-" + i, "rw");
                send(0, new JSONObject().put("v", 1).put("client_id", appId));
                if ("READY".equals(receive().optString("evt"))) return true;
            } catch (IOException | JSONException ignored) {
            }
            close();
        }
        return false;
    }

    /** activity null: nothing is playing. Returns Discord's answer: null when it took it, or what was wrong. */
    String show(JSONObject activity) throws IOException {
        try {
            String id = "f" + ++nonce;
            JSONObject args = new JSONObject().put("pid", ProcessHandle.current().pid());
            args.put("activity", activity == null ? JSONObject.NULL : activity);
            send(1, new JSONObject().put("cmd", "SET_ACTIVITY").put("nonce", id).put("args", args));
            JSONObject r;
            do r = receive(); while (!id.equals(r.optString("nonce")));
            if (!"ERROR".equals(r.optString("evt"))) return null;
            JSONObject d = r.optJSONObject("data");
            return d == null ? "?" : d.optString("message", "?");
        } catch (JSONException e) {
            throw new IOException("not JSON");
        }
    }

    void close() {
        if (pipe != null) try {
            pipe.close();
        } catch (IOException ignored) {
        }
        pipe = null;
    }

    private void send(int op, JSONObject o) throws IOException {
        pipe.write(frame(op, o.toString()));
    }

    static byte[] frame(int op, String json) {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(8 + b.length).order(ByteOrder.LITTLE_ENDIAN).putInt(op).putInt(b.length).put(b).array();
    }

    private JSONObject receive() throws IOException, JSONException {
        while (true) {
            byte[] h = new byte[8];
            pipe.readFully(h);
            ByteBuffer hb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            int op = hb.getInt(), n = hb.getInt();
            if (n < 0 || n > 1 << 20) throw new IOException("bad length");
            byte[] b = new byte[n];
            pipe.readFully(b);
            String s = new String(b, StandardCharsets.UTF_8);
            if (op == 1) return new JSONObject(s);
            if (op == 3) pipe.write(frame(4, s));                     // ping → pong
            else throw new IOException("closed");
        }
    }
}
