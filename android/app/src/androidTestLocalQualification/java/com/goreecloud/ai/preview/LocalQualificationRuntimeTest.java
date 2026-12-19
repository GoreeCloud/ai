package com.goreecloud.ai.preview;

import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.security.NetworkSecurityPolicy;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.function.Predicate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual Android screen and HTTP/SSE transport with a synthetic numeric-loopback fixture. */
public final class LocalQualificationRuntimeTest {
    private static final String TOKEN = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String PROMPT = "Disposable fixture prompt";
    private static final String FOLLOWUP = "Disposable follow-up prompt";
    private static final String SSE =
            "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Fixture \"},\"finish_reason\":null}]}\n\n"
            + "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"reply\"},\"finish_reason\":null}]}\n\n"
            + "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
            + "data: [DONE]\n\n";

    @Test public void executesAuthorizedLoopbackTurnWithoutStorage() throws Exception {
        var inst = InstrumentationRegistry.getInstrumentation();
        var context = inst.getTargetContext();
        assertEquals("com.goreecloud.ai.preview.qualification", context.getPackageName());
        assertEquals("fresh-hosted-loopback",
                InstrumentationRegistry.getArguments().getString("gcLocalQualification"));
        var policy = NetworkSecurityPolicy.getInstance();
        assertTrue(policy.isCleartextTrafficPermitted("127.0.0.1"));
        assertFalse(policy.isCleartextTrafficPermitted("example.invalid"));
        assertEquals(0, context.databaseList().length);

        ExecutorService server = Executors.newSingleThreadExecutor();
        ExecutorService reader = Executors.newSingleThreadExecutor();
        ExecutorService stopper = Executors.newSingleThreadExecutor();
        var allowFinish = new CountDownLatch(1);
        var accepted = new CountDownLatch(1);
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(20_000);
            Future<Void> result = server.submit(() -> {
                try (Socket socket = listener.accept()) {
                    accepted.countDown();
                    socket.setSoTimeout(4_000);
                    expectFixtureRequest(socket);
                    var out = startFixtureReply(socket);
                    assertTrue("Android did not display the partial reply",
                            allowFinish.await(18, TimeUnit.SECONDS));
                    out.write(SSE.substring(firstEventEnd()).getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
                return null;
            });
            var launch = new Intent().setComponent(new ComponentName(context.getPackageName(),
                    LocalQualificationActivity.class.getName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            var activity = (LocalQualificationActivity) inst.startActivitySync(launch);
            try {
                awaitNode("unbound qualifier", node -> hasText(node, "Local qualification is not connected"));
                inst.runOnMainSync(() -> activity.bindLoopback(listener.getLocalPort(), TOKEN, reader, stopper, true));
                fillPrompt("é".repeat(257));
                awaitNode("gateway byte limit", node -> hasText(node, "Shorten the prompt to 512 UTF-8 bytes."));
                assertEquals("Oversized draft opened a connection", 1, accepted.getCount());
                fillPrompt(PROMPT);
                assertEquals("Fixture was contacted before explicit Send", 1, accepted.getCount());
                sendPrompt();
                awaitNode("first reply fragment", node -> hasText(node, "Fixture ") || hasText(node, "Fixture"));
                awaitNode("still generating", node -> hasText(node, "Generating a reply…"));
                allowFinish.countDown();
                result.get(7, TimeUnit.SECONDS);
                awaitNode("completed reply", node -> hasText(node, "Fixture reply"));
                awaitNode("completed state", node -> hasText(node, "Reply complete"));
                // Regenerating resends the last completed prompt, never the unsent draft.
                fillPrompt("Disposable draft before regeneration");
                var finishRegeneration = new CountDownLatch(1);
                var regenerated = server.submit(() -> {
                    try (Socket socket = listener.accept()) {
                        socket.setSoTimeout(4_000);
                        expectFixtureRequest(socket);
                        var out = startFixtureReply(socket);
                        assertTrue("Regeneration did not reach a fresh visible running state",
                                finishRegeneration.await(18, TimeUnit.SECONDS));
                        out.write(SSE.substring(firstEventEnd()).getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                    }
                    return null;
                });
                try {
                    clickAction("Regenerate without history");
                    awaitNode("fresh regeneration started",
                            node -> hasText(node, "Generating a reply…"));
                    awaitNode("previous reply is labelled during regeneration",
                            node -> hasText(node, "Previous reply while regenerating"));
                    awaitNode("previous completed reply stays visible",
                            node -> hasText(node, "Fixture reply"));
                    fillPrompt(FOLLOWUP);
                    awaitNode("only Stop remains available during regeneration",
                            node -> hasText(node, "Stop reply"));
                } finally {
                    finishRegeneration.countDown();
                }
                regenerated.get(7, TimeUnit.SECONDS);
                awaitNode("regeneration completed and kept the draft",
                        node -> node.isEditable() && hasText(node, FOLLOWUP));
                awaitNode("regenerated reply complete", node -> hasText(node, "Reply complete"));
                // Explicitly selected context reaches only this next request.
                var followup = server.submit(() -> {
                    try (Socket socket = listener.accept()) {
                        socket.setSoTimeout(4_000);
                        expectFixtureRequest(socket, true);
                        var out = startFixtureReply(socket);
                        out.write(SSE.substring(firstEventEnd()).getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                    }
                    return null;
                });
                // Regeneration must already have left this exact draft in the editor.
                clickAction("Review previous exchange");
                awaitNode("history review dialog", node -> hasText(node, "Include this exchange?"));
                awaitNode("exact earlier prompt in review", node -> hasText(node, PROMPT));
                awaitNode("exact earlier reply in review", node -> hasText(node, "Fixture reply"));
                clickAction("Cancel review");
                clickAction("Review previous exchange");
                clickAction("Include exchange");
                awaitNode("explicit selection", node -> hasText(node, "Previous exchange selected for the next send."));
                clickAction("Remove previous exchange");
                clickAction("Review previous exchange");
                clickAction("Include exchange");
                sendPrompt();
                followup.get(7, TimeUnit.SECONDS);
                awaitNode("follow-up completed with selected context", node -> hasText(node, "Reply complete"));

                // Attempt a late fixture event after the user stops. The socket may already
                // be disconnected; neither result says anything about a real model worker.
                var lateAllowed = new CountDownLatch(1);
                var stoppedStream = server.submit(() -> {
                    try (Socket socket = listener.accept()) {
                        socket.setSoTimeout(4_000);
                        expectFixtureRequest(socket);
                        var out = startFixtureReply(socket);
                        assertTrue(lateAllowed.await(18, TimeUnit.SECONDS));
                        try {
                            out.write(SSE.substring(firstEventEnd()).getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        } catch (SocketException disconnected) {
                            // A disconnected client is also a valid outcome.
                        }
                    }
                    return null;
                });
                try {
                    fillPrompt(PROMPT);
                    sendPrompt();
                    awaitNode("partial reply before Stop", node -> hasText(node, "Fixture ") || hasText(node, "Fixture"));
                    clickAction("Stop reply");
                    awaitNode("local Stop acknowledgement", node -> hasText(node,
                            "Reply updates stopped. This doesn’t confirm the model stopped."));
                } finally {
                    lateAllowed.countDown();
                }
                stoppedStream.get(7, TimeUnit.SECONDS);
                reader.submit(() -> {}).get(7, TimeUnit.SECONDS);
                awaitNode("partial reply kept without late completion", node -> hasText(node, "Fixture ") || hasText(node, "Fixture"));
                awaitNode("local Stop remains explicit", node -> hasText(node,
                        "Reply updates stopped. This doesn’t confirm the model stopped."));
                var rejected = server.submit(() -> {
                    try (Socket socket = listener.accept()) {
                        socket.setSoTimeout(4_000);
                        expectFixtureRequest(socket);
                        String response = "HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                        socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                    }
                    return null;
                });
                fillPrompt(PROMPT);
                sendPrompt();
                rejected.get(7, TimeUnit.SECONDS);
                awaitNode("rejected request guidance", node -> hasText(node,
                        "The local gateway rejected this request. Review the draft before trying again."));
                awaitNode("rejected prompt stays editable",
                        node -> node.isEditable() && hasText(node, PROMPT));
                var generationFailed = server.submit(() -> {
                    try (Socket socket = listener.accept()) {
                        socket.setSoTimeout(4_000);
                        expectFixtureRequest(socket);
                        String response = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                        socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                    }
                    return null;
                });
                sendPrompt();
                generationFailed.get(7, TimeUnit.SECONDS);
                awaitNode("local model failure guidance", node -> hasText(node,
                        "The local model did not return a reply. Review the draft before trying again."));
                awaitNode("failed generation retains submitted prompt",
                        node -> node.isEditable() && hasText(node, PROMPT));
                var exhausted = server.submit(() -> {
                    try (Socket socket = listener.accept()) {
                        socket.setSoTimeout(4_000);
                        expectFixtureRequest(socket);
                        String response = "HTTP/1.1 429 Too Many Requests\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                        socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                    }
                    return null;
                });
                fillPrompt(PROMPT);
                sendPrompt();
                exhausted.get(7, TimeUnit.SECONDS);
                awaitNode("session request limit guidance", node -> hasText(node,
                        "This local session reached its request limit. Start a new session before sending again."));
                awaitNode("submitted prompt restored to editable draft", node ->
                        node.isEditable() && hasText(node, PROMPT));
                fillPrompt(FOLLOWUP);
                awaitNode("send disabled for closed session despite valid draft", node -> {
                    if (!hasText(node, "Send to local assistant")) return false;
                    var action = node;
                    while (action != null && !action.isClickable()) action = action.getParent();
                    return action == null ? !node.isEnabled() : !action.isEnabled();
                });
                var clipboard = activity.getSystemService(ClipboardManager.class);
                assertNotNull(clipboard);
                inst.runOnMainSync(() -> {
                    var info = clipboard.getPrimaryClipDescription();
                    assertTrue("Draft was copied before tapping Copy", info == null
                            || !"Local assistant draft".contentEquals(info.getLabel()));
                });
                try {
                    clickAction("Copy draft to clipboard");
                    awaitNode("explicit copy feedback", node -> hasText(node, "Draft copied to the device clipboard."));
                    inst.runOnMainSync(() -> {
                        var clip = clipboard.getPrimaryClip();
                        assertNotNull(clip);
                        assertEquals(1, clip.getItemCount());
                        assertEquals(FOLLOWUP, clip.getItemAt(0).getText().toString());
                        assertTrue(clip.getDescription().getExtras().getBoolean(ClipDescription.EXTRA_IS_SENSITIVE));
                    });
                } finally {
                    if (android.os.Build.VERSION.SDK_INT >= 28) inst.runOnMainSync(() -> {
                        var clip = clipboard.getPrimaryClip();
                        if (clip != null && "Local assistant draft".contentEquals(clip.getDescription().getLabel())
                                && clip.getItemCount() == 1 && FOLLOWUP.contentEquals(clip.getItemAt(0).getText())) {
                            clipboard.clearPrimaryClip();
                        }
                    });
                }
                awaitNode("private lifecycle explanation", node -> hasText(node,
                        "Local test only. Leaving this screen closes this Android session."));
                assertEquals(0, context.databaseList().length);
                inst.runOnMainSync(() -> assertTrue(activity.moveTaskToBack(true)));
                var finished = new AtomicBoolean();
                long finishDeadline = SystemClock.uptimeMillis() + 6_000;
                do {
                    inst.runOnMainSync(() -> finished.set(activity.isFinishing() || activity.isDestroyed()));
                    if (!finished.get()) SystemClock.sleep(100);
                } while (!finished.get() && SystemClock.uptimeMillis() < finishDeadline);
                assertTrue("The qualification activity remained available after leaving it", finished.get());
            } finally {
                allowFinish.countDown();
                inst.runOnMainSync(activity::finish);
            }
        } finally {
            server.shutdownNow();
            reader.shutdownNow();
            stopper.shutdownNow();
        }
    }

    private static int firstEventEnd() {
        return SSE.indexOf("\n\n") + 2;
    }

    private static java.io.OutputStream startFixtureReply(Socket socket) throws Exception {
        String headers = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: "
                + SSE.length() + "\r\nConnection: close\r\n\r\n";
        var out = socket.getOutputStream();
        out.write((headers + SSE.substring(0, firstEventEnd())).getBytes(StandardCharsets.US_ASCII));
        out.flush();
        return out;
    }

    private static void expectFixtureRequest(Socket socket) throws Exception {
        expectFixtureRequest(socket, false);
    }

    private static void expectFixtureRequest(Socket socket, boolean withPrevious) throws Exception {
        assertTrue(socket.getInetAddress().isLoopbackAddress());
        var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        assertEquals("POST /v1/chat/completions HTTP/1.1", in.readLine());
        boolean bearer = false;
        int bytes = -1;
        boolean ended = false;
        for (int i = 0; i < 40; i++) {
            String header = in.readLine();
            assertNotNull(header);
            if (header.isEmpty()) { ended = true; break; }
            String lower = header.toLowerCase(Locale.ROOT);
            if (lower.startsWith("authorization:")) bearer = ("Bearer " + TOKEN).equals(header.substring(14).trim());
            if (lower.startsWith("content-length:")) bytes = Integer.parseInt(header.substring(15).trim());
        }
        assertTrue(ended && bearer && bytes > 0 && bytes < 1024);
        var body = new StringBuilder();
        for (int i = 0; i < bytes; i++) {
            int c = in.read();
            assertTrue(c >= 0 && c < 128);
            body.append((char)c);
        }
        var messages = new JSONObject(body.toString()).getJSONArray("messages");
        assertEquals(withPrevious ? 3 : 1, messages.length());
        if (withPrevious) {
            assertEquals("user", messages.getJSONObject(0).getString("role"));
            assertEquals(PROMPT, messages.getJSONObject(0).getString("content"));
            assertEquals("assistant", messages.getJSONObject(1).getString("role"));
            assertEquals("Fixture reply", messages.getJSONObject(1).getString("content"));
        }
        var current = messages.getJSONObject(messages.length() - 1);
        assertEquals("user", current.getString("role"));
        assertEquals(withPrevious ? FOLLOWUP : PROMPT, current.getString("content"));
    }

    private static void fillPrompt(String prompt) {
        var input = awaitNode("fixture prompt field", AccessibilityNodeInfo::isEditable);
        var edit = new Bundle();
        edit.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, prompt);
        assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, edit));
        awaitNode("entered fixture prompt", node -> node.isEditable() && hasText(node, prompt));
    }

    private static void sendPrompt() {
        clickAction("Send to local assistant");
    }

    private static void clickAction(String name) {
        // Compose may replace the semantics node just after the completed-turn layout changes.
        // Retry only a rejected accessibility action, never an accepted click.
        for (int attempt = 0; attempt < 3; attempt++) {
            var action = awaitNode(name, node -> {
                if (!hasText(node, name)) return false;
                var clickable = clickableAncestor(node);
                return clickable != null && clickable.isEnabled();
            });
            var clickable = clickableAncestor(action);
            if (clickable != null && clickable.isEnabled()
                    && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
            SystemClock.sleep(100);
        }
        fail("Accessibility click rejected for " + name);
    }

    private static AccessibilityNodeInfo clickableAncestor(AccessibilityNodeInfo node) {
        while (node != null && !node.isClickable()) node = node.getParent();
        return node;
    }

    private static boolean hasText(AccessibilityNodeInfo node, String value) {
        return node.getText() != null && value.contentEquals(node.getText());
    }

    private static AccessibilityNodeInfo awaitNode(String label, Predicate<AccessibilityNodeInfo> select) {
        var inst = InstrumentationRegistry.getInstrumentation();
        String own = inst.getTargetContext().getPackageName();
        long end = SystemClock.uptimeMillis() + 12_000;
        while (SystemClock.uptimeMillis() < end) {
            var root = inst.getUiAutomation().getRootInActiveWindow();
            if (root != null && own.equals(String.valueOf(root.getPackageName()))) {
                var pending = new ArrayDeque<AccessibilityNodeInfo>();
                pending.add(root);
                for (int i = 0; i < 256 && !pending.isEmpty(); i++) {
                    var node = pending.removeFirst();
                    if (node.isVisibleToUser() && own.equals(String.valueOf(node.getPackageName())) && select.test(node))
                        return node;
                    for (int child = 0; child < node.getChildCount(); child++) {
                        var next = node.getChild(child);
                        if (next != null) pending.addLast(next);
                    }
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Missing synthetic qualification control: " + label);
    }

}
